/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * The line to a television that has DLNA, as nearly every smart TV has had for fifteen years. Each
 * order is a small web request to the television, and it is asked every second how things stand, for
 * it says nothing by itself.
 *
 * Televisions keep to the rules loosely. Some say that they are stopped for a moment after they were
 * told to play, some that they play before they have looked at what it is, and many forget where they
 * were as soon as they stop. So nothing is believed that has only been said once.
 */
class DlnaClient(
    override val device: CastDevice,
    http: OkHttpClient,
    private val pollMillis: Long = 1_000,
    /** One that doesn't answer for this long has gone. */
    private val lostMillis: Long = 20_000,
    /** How long one may take to begin with what it was given. */
    private val startMillis: Long = 12_000,
    /** One that has played for this long and still says that it is at the beginning doesn't count. */
    private val silentMillis: Long = 8_000,
) : CastLink {
    private val controls = requireNotNull(device.dlna) { "Not a DLNA television" }
    private val calls = DlnaCalls(http)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow(CastStatus())
    override val status: StateFlow<CastStatus> = _status.asStateFlow()

    @Volatile override var answered = false
        private set

    /** What it has been given to play, and what has been seen of that. Null while that is nothing. */
    private class Showing(val media: CastMedia) {
        val since = System.nanoTime()

        /** What our address has in it that no other has. */
        val mark = media.url.toHttpUrlOrNull()?.pathSegments?.firstOrNull()?.takeIf { it.length >= SHORTEST_MARK }

        /** Where it is still to be taken to. */
        var startAt = media.startSeconds.takeIf { it >= 1 }
        var seeks = 0

        /** To be left standing once it is there. */
        var halts = media.paused

        var stirred = false
        var playing = 0
        var stopped = 0
        var named = false
        var strange = 0

        /** It has really played, and not only said so. */
        val began get() = playing >= ENOUGH_LOOKS

        /** Whether the television says where it is; null until that is known. */
        private var tells: Boolean? = null

        /** How far it must be by now, and how long it has played without a word about it. */
        private var count = 0.0
        private var unsaid = 0.0
        private var lastPlaying: Long? = null
        private var movedAt: Long? = null

        /**
         * Where it is in what it was given, or null if that can't be told yet. Not every television says
         * so, or not for every kind of film: a Hisense A6 counts for one and stays at nought for the
         * next. Then it is as far as it has played since it was last moved.
         */
        @Synchronized
        fun place(said: Double?, isPlaying: Boolean, silentMillis: Long): Double? {
            val time = System.nanoTime()
            val played = lastPlaying?.takeIf { isPlaying }?.let { (time - it) / 1e9 } ?: 0.0
            lastPlaying = time.takeIf { isPlaying }
            count += played
            unsaid += played
            if (said != null && said > 0) {
                tells = true
                // Just after it was moved it may still say where it was before.
                val isOld = movedAt.let { it != null && time - it < MOVE_NANOS } && abs(said - count) > NEAR_SECONDS
                if (!isOld) count = said
            } else if (tells == null && unsaid * 1000 >= silentMillis) tells = false
            // One that did say so forgets it as it comes to the end, some seconds before it stops.
            return count.takeIf { tells != null }
        }

        @Synchronized
        fun movedTo(seconds: Double) {
            count = seconds
            movedAt = System.nanoTime()
        }
    }

    @Volatile private var showing: Showing? = null

    override suspend fun connect() = withContext(Dispatchers.IO) {
        try {
            transport("GetTransportInfo")
        } catch (_: Soap.Fault) {
            // It is there, and that is all there was to find out.
        }
        answered = true
        _status.update { it.copy(connected = true, ready = true) }
        scope.launch { watch() }
        Unit
    }

    override suspend fun load(media: CastMedia): Boolean = withContext(Dispatchers.IO) {
        showing = null
        _status.update { it.copy(loadFailed = false, idleReason = null, playerState = CastPlayerState.BUFFERING, positionSeconds = media.fromSeconds + media.startSeconds, durationSeconds = media.lengthSeconds) }
        val taken = try {
            hand(media)
            true
        } catch (_: Soap.Fault) {
            false
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            end(CastStatus.EndReason.LOST)
            false
        }
        if (taken) showing = Showing(media)
        else _status.update { it.copy(loadFailed = true, playerState = CastPlayerState.IDLE) }
        taken
    }

    private suspend fun hand(media: CastMedia) {
        // Many take nothing new while something is on.
        if (state() in BUSY) {
            order("Stop")
            withTimeoutOrNull(QUIET_MILLIS) { while (state() in BUSY) delay(LOOK_AGAIN_MILLIS) }
        }
        // Some have no use for a description, and one that they don't understand puts them off.
        val descriptions = listOfNotNull(Didl.describe(media), media.textOn?.let { Didl.describe(media.copy(textOn = null)) }, "")
        for ((attempt, description) in descriptions.withIndex()) try {
            // It may ask its viewers first whether this phone is allowed to, and look at the stream before it answers.
            transport("SetAVTransportURI", "CurrentURI" to media.url, "CurrentURIMetaData" to description, seconds = PATIENT_SECONDS)
            break
        } catch (e: Soap.Fault) {
            if (attempt == descriptions.lastIndex) throw e
        }
        var tries = 0
        while (true) {
            try {
                transport("Play", "Speed" to "1", seconds = PATIENT_SECONDS)
                return
            } catch (e: Soap.Fault) {
                // It is still getting ready, or has begun by itself.
                if (state() in BUSY) return
                if (e.code !in NOT_YET || ++tries == PLAY_TRIES) throw e
            }
            delay(LOOK_AGAIN_MILLIS)
        }
    }

    override suspend fun play() = order("Play", "Speed" to "1")
    override suspend fun pause() = order("Pause")

    override suspend fun stopMedia() {
        showing = null
        order("Stop")
        _status.update { it.copy(playerState = CastPlayerState.IDLE) }
    }

    override suspend fun seek(seconds: Double) = withContext(Dispatchers.IO) {
        try {
            seekTo(seconds)
            showing?.movedTo(seconds.coerceAtLeast(0.0))
            _status.update { it.copy(positionSeconds = seconds.coerceAtLeast(0.0)) }
        } catch (_: Soap.Fault) {
            // It can't in this film, and plays on where it is.
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            // Whether it has gone is for the watch to find out.
        }
    }

    private suspend fun seekTo(seconds: Double) {
        transport("Seek", "Unit" to "REL_TIME", "Target" to Didl.clock(seconds), seconds = PATIENT_SECONDS)
    }

    override suspend fun setVolume(level: Double) = withContext(Dispatchers.IO) {
        val rendering = controls.rendering ?: return@withContext
        val volume = (level.coerceIn(0.0, 1.0) * LOUDEST).roundToInt()
        try {
            calls.order(rendering, "SetVolume", listOf("InstanceID" to "0", "Channel" to "Master", "DesiredVolume" to "$volume"))
            _status.update { it.copy(volume = volume / LOUDEST) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            // As it was, then.
        }
    }

    override suspend fun close(stopPlayer: Boolean) {
        showing = null
        withContext(Dispatchers.IO) {
            if (stopPlayer && _status.value.ended == null) withTimeoutOrNull(STOP_WAIT_MILLIS) { order("Stop") }
            // Here, and not once whoever wants it closed has time again: it is asked how loud it is until then.
            end(CastStatus.EndReason.CLOSED)
        }
    }

    /** An order that it may refuse without anything having to be done about it. */
    private suspend fun order(action: String, vararg arguments: Pair<String, String>) = withContext(Dispatchers.IO) {
        try {
            transport(action, *arguments)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            // Whether it has gone is for the watch to find out.
        }
        Unit
    }

    private suspend fun transport(action: String, vararg arguments: Pair<String, String>, seconds: Long = SHORT_SECONDS): Map<String, String> =
        calls.order(controls.transport, action, listOf("InstanceID" to "0") + arguments, seconds)

    private suspend fun state(): String? = try {
        transport("GetTransportInfo")["CurrentTransportState"]
    } catch (_: Soap.Fault) {
        null
    }

    // ---- How things stand -------------------------------------------------------------------

    private suspend fun watch() {
        var heardAt = System.nanoTime()
        var looks = 0
        while (true) {
            delay(pollMillis)
            try {
                val now = showing
                if (now != null) look(now)
                if (looks++ % VOLUME_LOOKS == 0) lookAtVolume()
                heardAt = System.nanoTime()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Soap.Fault) {
                heardAt = System.nanoTime()
            } catch (_: IOException) {
                if ((System.nanoTime() - heardAt) / 1_000_000 > lostMillis) return end(CastStatus.EndReason.LOST)
            }
        }
    }

    private suspend fun look(now: Showing) {
        val info = transport("GetTransportInfo")
        val place = try {
            transport("GetPositionInfo")
        } catch (_: Soap.Fault) {
            emptyMap()
        }
        // It has been given something else meanwhile.
        if (showing !== now) return
        if (isStrange(now, place["TrackURI"])) return end(CastStatus.EndReason.TAKEN_OVER)

        val wrong = info["CurrentTransportStatus"] == "ERROR_OCCURRED"
        val state = when (info["CurrentTransportState"]) {
            "PLAYING" -> CastPlayerState.PLAYING
            "PAUSED_PLAYBACK" -> CastPlayerState.PAUSED
            "TRANSITIONING" -> CastPlayerState.BUFFERING
            "STOPPED", "NO_MEDIA_PRESENT" -> CastPlayerState.IDLE
            // A word of its own.
            else -> return
        }
        if (state == CastPlayerState.IDLE) return stopped(now, wrong)
        now.stopped = 0
        if (state == CastPlayerState.BUFFERING) now.stirred = true
        val at = now.place(Didl.seconds(place["RelTime"]), state == CastPlayerState.PLAYING, silentMillis)
        val waiting = now.startAt != null
        if (state == CastPlayerState.PLAYING) {
            now.playing++
            val to = now.startAt
            if (to != null) takeTo(now, to) else if (now.halts) {
                now.halts = false
                order("Pause")
            }
        } else if (state == CastPlayerState.PAUSED && now.media.paused) now.playing++
        _status.update {
            it.copy(
                playerState = state,
                idleReason = null,
                positionSeconds = if (waiting) it.positionSeconds else at?.plus(now.media.fromSeconds) ?: it.positionSeconds,
                durationSeconds = now.media.lengthSeconds ?: Didl.seconds(place["TrackDuration"])?.takeIf { length -> length > 0 } ?: it.durationSeconds,
            )
        }
    }

    /** A film goes on where it was left. That can only be asked for once it plays, and some want to be asked twice. */
    private suspend fun takeTo(now: Showing, seconds: Double) {
        try {
            seekTo(seconds)
            now.movedTo(seconds)
            now.startAt = null
        } catch (_: Soap.Fault) {
            if (++now.seeks == MOST_SEEKS) now.startAt = null
        }
    }

    /** Whether it plays what somebody else gave it. */
    private fun isStrange(now: Showing, playing: String?): Boolean {
        val mark = now.mark ?: return false
        if (playing.isNullOrBlank()) return false
        if (mark in playing) {
            now.named = true
            now.strange = 0
        } else if (now.named && playing.startsWith("http", ignoreCase = true)) now.strange++
        return now.strange >= 2
    }

    private fun stopped(now: Showing, wrong: Boolean) {
        now.stopped++
        if (!now.began) {
            val waited = (System.nanoTime() - now.since) / 1_000_000
            if (wrong || waited > startMillis || (now.stirred || now.playing > 0) && now.stopped >= 2) over(now, failed = true, reason = "ERROR")
            return
        }
        if (now.stopped < 2 && !wrong) return
        val at = _status.value
        // It forgets where it was when it stops, so this is where it was last seen.
        val length = at.durationSeconds
        val isEnd = length == null || at.positionSeconds >= length - maxOf(LAST_SECONDS, length * LAST_PART)
        over(now, failed = wrong, reason = if (wrong) "ERROR" else if (isEnd && !now.media.live) "FINISHED" else "CANCELLED")
    }

    private fun over(now: Showing, failed: Boolean, reason: String) {
        if (showing !== now) return
        showing = null
        _status.update { it.copy(playerState = CastPlayerState.IDLE, idleReason = reason, loadFailed = failed) }
    }

    private suspend fun lookAtVolume() {
        val rendering = controls.rendering ?: return
        val volume = calls.order(rendering, "GetVolume", listOf("InstanceID" to "0", "Channel" to "Master"))["CurrentVolume"]?.toIntOrNull() ?: return
        _status.update { it.copy(volume = (volume / LOUDEST).coerceIn(0.0, 1.0)) }
    }

    private fun end(reason: CastStatus.EndReason) {
        showing = null
        _status.update { if (it.ended != null) it else it.copy(connected = false, ready = false, playerState = CastPlayerState.IDLE, ended = reason) }
        scope.cancel()
    }

    private companion object {
        /** What a television says while there is something on. */
        val BUSY = setOf("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK")

        /** Not now (701), it is locked (705), or it has failed without a reason (500, 501). */
        val NOT_YET = setOf(500, 501, 701, 705)
        const val PLAY_TRIES = 12
        const val QUIET_MILLIS = 4_000L
        const val LOOK_AGAIN_MILLIS = 500L
        const val STOP_WAIT_MILLIS = 3_000L
        const val SHORT_SECONDS = 6L
        const val PATIENT_SECONDS = 40L
        const val VOLUME_LOOKS = 5
        const val LOUDEST = 100.0
        const val ENOUGH_LOOKS = 3
        const val MOST_SEEKS = 5
        const val SHORTEST_MARK = 16

        /** For how long a television may say an old place after it was moved, and how far off that is. */
        const val MOVE_NANOS = 5_000_000_000L
        const val NEAR_SECONDS = 10.0

        /** A film that stops this close to its end has come to it. */
        const val LAST_SECONDS = 15.0
        const val LAST_PART = 0.02
    }
}

/** Orders to televisions, one at a time: many have a server that loses count of two. */
internal class DlnaCalls(http: OkHttpClient) {
    private val http = http.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val turn = Mutex()

    /** Throws a [Soap.Fault] if the television refuses, and any other [IOException] if it can't be reached. */
    suspend fun order(service: DlnaControls.Service, action: String, arguments: List<Pair<String, String>>, seconds: Long = 6): Map<String, String> = turn.withLock {
        val request = Request.Builder().url(service.url)
            .header("SOAPACTION", "\"${service.type}#$action\"")
            .header("Connection", "close")
            .post(Soap.order(service.type, action, arguments).toRequestBody(XML))
            .build()
        send(request, seconds).use { response ->
            val text = response.peekBody(MOST_BYTES).string()
            if (response.isSuccessful) Soap.answer(text, action) else throw Soap.refusal(text, response.code)
        }
    }

    /** What the television has written at [url]. */
    suspend fun read(url: String, seconds: Long = 6): String =
        send(Request.Builder().url(url).header("Connection", "close").build(), seconds).use { response ->
            if (!response.isSuccessful) throw IOException("The TV answered ${response.code}")
            response.peekBody(MOST_BYTES).string()
        }

    private suspend fun send(request: Request, seconds: Long): Response = suspendCancellableCoroutine { waiting ->
        val call = http.newCall(request)
        call.timeout().timeout(seconds, TimeUnit.SECONDS)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!waiting.isCancelled) waiting.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                waiting.resume(response) { _, late, _ -> late.close() }
            }
        })
    }

    private companion object {
        val XML = "text/xml; charset=\"utf-8\"".toMediaType()

        /** The longest answer there is, a list of everything a television plays, has some twenty thousand. */
        const val MOST_BYTES = 256 * 1024L
    }
}
