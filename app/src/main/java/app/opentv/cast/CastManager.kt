/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.content.Context
import app.opentv.BuildConfig
import app.opentv.core.SubtitleLook
import app.opentv.player.Restarts
import app.opentv.player.ServedStream
import app.opentv.player.StreamSpec
import app.opentv.player.StreamsInUse
import app.opentv.recording.HlsPlaylist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.coroutines.ContinuationInterceptor
import kotlin.math.abs

/** Something to put on the television. */
data class CastRequest(
    /** The stream as stored: an address, possibly with `|headers` after it (see [StreamSpec]). */
    val rawUrl: String,
    val title: String,
    val defaultUserAgent: String,
    val live: Boolean,
    val startMillis: Long = 0L,
    /** How long the film is, as far as the phone knows; 0 if it doesn't. */
    val lengthMillis: Long = 0L,
    /** Where to ask for the address, for a stream that has none until it is asked for. */
    val served: ServedStream? = null,
    /** The subtitle files there are for a film, and which of them is on. */
    val subtitles: CastSubtitles = CastSubtitles(),
    /** What the one that is on is called, if it is one of those that come with the stream (see [ServedStream.Opened]). */
    val subtitleOfItsOwn: CastSubtitle? = null,
    /** Called with the position when a film stops casting, so it can be resumed on the phone. */
    val onStopped: (suspend (positionMillis: Long, durationMillis: Long) -> Unit)? = null,
)

sealed interface CastState {
    data object Idle : CastState
    data class Connecting(val device: CastDevice, val title: String) : CastState
    data class Casting(
        val device: CastDevice,
        val title: String,
        val live: Boolean,
        val status: CastStatus,
    ) : CastState
    data class Failed(
        val device: CastDevice,
        val title: String,
        val reason: Reason,
        /** What the server said about it, in words fit to show. */
        val message: String? = null,
    ) : CastState

    enum class Reason {
        /** The television could not be reached. */
        UNREACHABLE,
        /** The provider would not hand over the stream. */
        PROVIDER,
        /** The television could not play this stream. */
        NOT_PLAYABLE,
        /** Protected streams can only play on this device. */
        PROTECTED,
        /** The connection to the television dropped. */
        LOST,
        /** Something else started playing on the television. */
        TAKEN_OVER,
        /** Somebody stopped it on the television itself. */
        STOPPED_THERE,
    }
}

/**
 * Casting, for the screens: one cast at a time, started with [cast] and ended with [stop].
 *
 * Underneath it joins the two halves: a [CastLink] talks to the television, by Google Cast or by
 * DLNA, and [CastRelay] makes the stream something the television can fetch.
 *
 * Everything goes through the phone, which has to stay on the Wi-Fi for as long as it plays. Most
 * films a television could fetch from the provider by itself, but it tells everything on the network
 * that asks which address it is playing, and the viewer's login is part of that.
 */
class CastManager(
    private val context: Context,
    private val http: OkHttpClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val newClient: (CastDevice) -> CastLink = { if (it.dlna != null) DlnaClient(it, http) else CastClient(it) },
    /** How long a television may go on loading a channel that is coming in. It wants ten seconds of it before it starts. */
    private val stuckMillis: Long = 25_000L,
    /** A television that plays may still tell the same position twice or three times. */
    private val stillMillis: Long = 7_000L,
    /** What is shown for this long has started. */
    private val confirmMillis: Long = 2_500L,
    /** A channel that has come in for so long wasn't what stopped the television. */
    private val steadyMillis: Long = 15_000L,
    /** How the viewer wants subtitles to look. */
    private val look: StateFlow<SubtitleLook> = MutableStateFlow(SubtitleLook()),
    /** Presses of a button that come closer together than this count as one. */
    private val pressesMillis: Long = 500L,
    val discovery: TvDiscovery = TvDiscovery(context, http, scope),
) {
    private val _state = MutableStateFlow<CastState>(CastState.Idle)
    val state: StateFlow<CastState> = _state.asStateFlow()

    private val _subtitles = MutableStateFlow(CastSubtitles())
    /** The subtitle files there are for the film on the television. What it has found in the stream itself is among [CastStatus.tracks]. */
    val subtitles: StateFlow<CastSubtitles> = _subtitles.asStateFlow()

    private val _goingTo = MutableStateFlow<Double?>(null)
    /** Where in the film the television has been told to go, for as long as it doesn't say that it is there. */
    val goingTo: StateFlow<Double?> = _goingTo.asStateFlow()

    init {
        // Not at every step on the way to the size that it is to have.
        scope.launch { look.drop(1).collectLatest { delay(pressesMillis); if (_state.value is CastState.Casting) client?.drawText(it) } }
    }

    private var job: Job? = null
    private var client: CastLink? = null
    private var relay: CastRelay? = null
    private var request: CastRequest? = null

    /** Where what is on the television comes from; null while nothing is. */
    var address: String? = null
        private set(value) {
            field = value
            StreamsInUse.set(this, value)
        }

    /** The device in use, so the next thing opened can go to the same television. */
    val activeDevice: CastDevice? get() = when (val s = _state.value) {
        is CastState.Connecting -> s.device
        is CastState.Casting -> s.device
        else -> null
    }

    /** The stream it was last asked to show, before the television has been reached too. */
    private var wanted: String? = null

    /** Whether [rawUrl] is what is on the television, or on its way there. */
    fun isShowing(rawUrl: String): Boolean = activeDevice != null && wanted == rawUrl

    // Each cast and each stop is a new generation. A cast that has been replaced or stopped may
    // still be winding down, and must not write its ending over what came after it.
    private var generation = 0

    private fun publish(mine: Int, state: CastState) {
        if (mine != generation) return
        _state.value = state
        if (state is CastState.Idle || state is CastState.Failed) {
            address = null
            _goingTo.value = null
        }
    }

    fun cast(device: CastDevice, request: CastRequest) = cast(device, request, CastTexts.of(context, http))

    private fun cast(device: CastDevice, request: CastRequest, texts: CastTexts) {
        app.opentv.player.VideoStarting.announce()
        val mine = ++generation
        val previous = listOfNotNull(job, changing)
        wanted = request.rawUrl
        turnedAt = null
        _goingTo.value = null
        _subtitles.value = request.subtitles
        this.texts = texts
        there = emptyList()
        own = null
        dropOpening()
        // Straight away, not when the coroutine gets going: callers look at the state next.
        _state.value = CastState.Connecting(device, request.title)
        job = scope.launch {
            previous.forEach { it.cancelAndJoin() }
            // Changing channel on the same television: keep the line to it open, which saves
            // several seconds of reconnecting and restarting its player.
            val keep = client?.takeIf { it.device == device && it.status.value.let { s -> s.connected && s.ready && s.ended == null } }
            teardown(stopPlayer = false, report = true, keep = keep)
            run(mine, device, request, keep)
        }
    }

    /** Gives what is still to be done after that: the television has to be told, which takes a moment. */
    fun stop(): Job {
        ++generation
        val previous = listOfNotNull(job, changing)
        dropOpening()
        _state.value = CastState.Idle
        address = null
        _goingTo.value = null
        return scope.launch {
            previous.forEach { it.cancelAndJoin() }
            teardown(stopPlayer = true, report = true)
        }.also { job = it }
    }

    /** Nobody wants the stream any more that a provider has been asked for and hasn't given yet. */
    private fun dropOpening() {
        relay?.takeIf { !it.isUp }?.stop()
    }

    /** Clears a failure message once it has been read. */
    fun dismissFailure() {
        if (_state.value is CastState.Failed) _state.value = CastState.Idle
    }

    fun togglePause() = withClient { c ->
        if (c.status.value.playerState == CastPlayerState.PAUSED) c.play() else c.pause()
    }

    fun seekTo(seconds: Double) = goTo(seconds, 0)

    /**
     * Back in the film, or forward, by so many [seconds]. Several presses in a row make one jump of them,
     * for the television has to look for the place every time, and some have to be given the film anew.
     */
    fun skip(seconds: Double) {
        val on = _state.value as? CastState.Casting ?: return
        val length = on.status.durationSeconds?.takeIf { !on.live } ?: return
        val from = _goingTo.value ?: on.status.positionSeconds
        // Not to the very end: that is the end of it all, and the button may have been pressed once too often.
        goTo((from + seconds).coerceAtMost(maxOf(from, length - BEFORE_END_SECONDS)).coerceAtLeast(0.0), pressesMillis)
    }

    private var going: Job? = null
    private var goAt = 0L

    private fun goTo(seconds: Double, waitMillis: Long) {
        _goingTo.value = seconds
        goAt = System.nanoTime() + waitMillis * 1_000_000
        // It is on its way already, and hears of the new place on the way.
        if (going?.isActive != true) going = scope.launch { go() }
    }

    private suspend fun go() {
        while (true) {
            val to = _goingTo.value ?: return
            val wait = (goAt - System.nanoTime()) / 1_000_000
            if (wait > 0 || rearranging) {
                delay(wait.coerceIn(20, 1_000))
                continue
            }
            // One that gets a film as a single stream can't move about in it: it is given the film from there instead.
            if (startsAnew) return beginAt(to)
            client?.seek(to)
            // It only says every now and then where it is, and would seem to have gone back until it does.
            withTimeoutOrNull(THERE_MILLIS) {
                combine(_state, _goingTo) { state, now ->
                    now != to || (state as? CastState.Casting)?.let { abs(it.status.positionSeconds - to) < THERE_SECONDS } != false
                }.first { it }
            }
            _goingTo.compareAndSet(to, null)
        }
    }

    /** Gives the television the same film again, from [seconds] on. */
    private fun beginAt(seconds: Double) {
        val film = request ?: return
        val now = _subtitles.value
        cast(
            activeDevice ?: return,
            film.copy(
                startMillis = (seconds * 1000).toLong(),
                // Those that come with the stream will do so again.
                subtitles = now.copy(files = now.files - there.toSet(), on = now.on.takeIf { it !in there }),
                subtitleOfItsOwn = now.on.takeIf { it in there },
            ),
            texts,
        )
    }

    // ---- Subtitles --------------------------------------------------------------------------

    private var texts = CastTexts.of(context, http)

    /** Those of the files that came with the stream, and have other addresses once it is opened anew. */
    private var there = emptyList<CastSubtitle>()

    /** Which of the subtitles in the stream itself the viewer has asked for, or none. Null until they have. */
    private class Own(val track: CastTrack?)
    private var own: Own? = null

    /** What the television has been given. */
    private class Given(val request: CastRequest, val stream: Stream, val media: CastMedia, val delayMillis: Int)
    private var given: Given? = null

    private var changing: Job? = null
    private var changeAt = 0L

    /** It is being given the same film again, and has a right to be confused for a moment. */
    private var rearranging = false
    private val rearranged = MutableStateFlow(0)

    /** Has the television show the subtitles in [file], or none. */
    fun showSubtitle(file: CastSubtitle?) {
        own = Own(null)
        _subtitles.update { it.copy(files = if (file == null || file in it.files) it.files else listOf(file) + it.files, on = file, unreadable = null) }
        change(0)
    }

    /** Has it show [track], one of those that it has found in the stream. */
    fun showSubtitle(track: CastTrack) {
        own = Own(track)
        _subtitles.update { it.copy(on = null, unreadable = null) }
        change(0)
    }

    /** Moves the subtitles in the files to [millis] later than it says in them. */
    fun delaySubtitles(millis: Int) {
        if (_subtitles.value.delayMillis == millis) return
        _subtitles.update { it.copy(delayMillis = millis) }
        // Pressed until it fits, and each time the television would have to begin anew.
        if (_subtitles.value.on != null) change(2 * pressesMillis)
    }

    private fun change(waitMillis: Long) {
        changeAt = System.nanoTime() + waitMillis * 1_000_000
        if (changing?.isActive == true) return
        changing = scope.launch {
            while (true) {
                val wait = (changeAt - System.nanoTime()) / 1_000_000
                if (wait > 0) {
                    delay(wait)
                    continue
                }
                val at = changeAt
                put()
                if (at == changeAt) return@launch
            }
        }
    }

    /** Sees to it that the television shows the subtitles that are to be on now. */
    private suspend fun put() {
        readable()
        // What hasn't begun yet begins with them.
        val casting = _state.value as? CastState.Casting ?: return
        val now = given ?: return
        val c = client ?: return
        val file = _subtitles.value.on
        val number = file?.let(texts::numberOf)
        val asGiven = number == now.media.textOn && (number == null || _subtitles.value.delayMillis == now.delayMillis)
        if (casting.device.dlna != null) {
            if (asGiven) return
        } else {
            // It may have them already, and only has to be told.
            val has = number == null || _subtitles.value.delayMillis == now.delayMillis && now.media.texts.any { it.number == number }
            if (has && c.showText(number ?: own?.track?.number)) return
        }
        val place = _goingTo.value ?: c.status.value.positionSeconds
        if (startsAnew) return beginAt(place)
        val paused = c.status.value.playerState == CastPlayerState.PAUSED
        rearranging = true
        try {
            _state.value = casting.copy(status = casting.status.copy(playerState = CastPlayerState.BUFFERING))
            give(c, now.request, now.stream, place, paused)
        } finally {
            rearranging = false
            rearranged.value++
        }
    }

    /** A file that can't be read is better known now than by a television that shows nothing. */
    private suspend fun readable() {
        val on = _subtitles.value.on ?: return
        val from = texts
        val isReadable = withTimeoutOrNull(READ_MILLIS) {
            runInterruptible(Dispatchers.IO) { runCatching { from.lines(from.numberOf(on)) }.isSuccess }
        }
        // One that takes its time may still come.
        if (isReadable == false) _subtitles.update { if (it.on == on) it.copy(on = null, unreadable = on) else it }
    }

    /** Takes in the [files] that come with a stream, which has just been opened. */
    private fun found(files: List<CastSubtitle>, wanted: CastSubtitle?) {
        val before = there
        there = files
        fun CastSubtitle.again() = files.firstOrNull { it.label == label && it.language == language }
        _subtitles.update { now ->
            val on = when (now.on) {
                null -> wanted?.takeIf { own == null && before.isEmpty() }?.again()
                in before -> now.on.again()
                else -> now.on
            }
            now.copy(files = now.files - before.toSet() + files, on = on)
        }
    }

    /** A channel had to be put back on the television: with the same of its own subtitles as before, or none. */
    private suspend fun ownAgain(c: CastLink) {
        val wanted = own ?: return
        val track = wanted.track?.let { was -> c.status.value.tracks.firstOrNull { it.isText && it.label == was.label && it.language == was.language } ?: return }
        c.showText(track?.number)
    }

    /** What is on can only be watched from where it was begun. */
    private var startsAnew = false

    /** Where the volume keys have got to, and when. The television itself only tells a moment later. */
    @Volatile private var turnedTo = 0.0
    private var turnedAt: Long? = null
    private var turning: Job? = null

    /**
     * A press of one of the phone's volume keys: a little louder or quieter on the television. Gives
     * how loud that is, from 0 to 1, or null if there is nothing to turn: the key is the phone's own then.
     */
    fun turnVolume(louder: Boolean): Double? {
        val on = _state.value as? CastState.Casting ?: return null
        val told = on.status.volume?.takeIf { !on.status.volumeFixed } ?: return null
        val now = System.nanoTime()
        val from = if (turnedAt?.let { now - it < TOLD_BY_NOW_NANOS } == true) turnedTo else told
        // A television with DLNA counts to a hundred, and few are ever watched at more than thirty.
        val step = if (on.device.dlna != null) 0.02 else 0.05
        turnedTo = (from + if (louder) step else -step).coerceIn(0.0, 1.0)
        turnedAt = now
        // A key held down presses faster than a television answers. Only the last one has to arrive.
        if (turning?.isActive != true) turning = scope.launch {
            do {
                val to = turnedTo
                client?.setVolume(to)
                delay(BETWEEN_TURNS_MILLIS)
            } while (to != turnedTo)
        }
        return turnedTo
    }

    private fun withClient(body: suspend (CastLink) -> Unit) {
        val c = client ?: return
        scope.launch { body(c) }
    }

    private suspend fun run(mine: Int, wanted: CastDevice, request: CastRequest, reuse: CastLink? = null) {
        var device = wanted
        this.request = request
        if (StreamSpec.parse(request.rawUrl).licenseType != null) return fail(mine, device, request, CastState.Reason.PROTECTED)

        CastService.start(context)
        val override = debugAdvertise()
        val self = override?.first ?: withContext(Dispatchers.IO) { localAddressFacing(device.host) }
            ?: return fail(mine, device, request, CastState.Reason.UNREACHABLE)
        val port = override?.second ?: 0
        // The provider is opened while the television is being reached, not after: the two
        // waits overlap, and a live channel has its first seconds ready by the time it is asked for.
        val opening = CoroutineScope(currentCoroutineContext()).async { runCatching { open(device, request, converted = false, self, port) } }

        var c = reuse ?: reach(device)
        if (c == null && device.dlna == null) {
            // Nothing there has Google Cast. An address may have been typed that belongs to a television with DLNA.
            discovery.dlnaAt(device.host)?.let { found ->
                device = found
                publish(mine, CastState.Connecting(found, request.title))
                c = reach(found)
            }
        }
        val link = c
        if (link == null) {
            opening.cancel()
            return fail(mine, device, request, CastState.Reason.UNREACHABLE)
        }
        val opened = opening.await().let { if (device == wanted) it else runCatching { open(device, request, converted = false, self, port) } }
        var stream = opened.getOrElse {
            val reason = if (it is HlsPlaylist.Unsupported) CastState.Reason.NOT_PLAYABLE else CastState.Reason.PROVIDER
            return fail(mine, device, request, reason, (it as? Refused)?.message)
        }
        follow(mine, device, request, link, stream, self, port)
    }

    /** Puts [first] on the television, and follows that until the cast ends, one way or another. */
    private suspend fun follow(mine: Int, device: CastDevice, request: CastRequest, c: CastLink, first: Stream, self: String, port: Int) {
        var stream = first
        var shown = show(c, request, stream)
        var converted = false
        if (!shown && request.served?.converts == true && c.status.value.ended == null && !stream.relay.upstreamFailed) {
            // A television plays fewer kinds of video than a phone. The server may turn this into one of them.
            converted = true
            shown = runCatching { open(device, request, converted = true, self, port) }.getOrNull()?.let { stream = it; show(c, request, it) } == true
        }
        if (!shown) {
            return fail(
                mine, device, request,
                when (c.status.value.ended) {
                    CastStatus.EndReason.TAKEN_OVER -> CastState.Reason.TAKEN_OVER
                    null -> whoFailed(relay)
                    else -> CastState.Reason.LOST
                },
            )
        }

        val endless = request.live && stream.started.endless
        val restarts = Restarts()
        val pace = Pace(stillMillis)
        var loading: Long? = null
        var playing: Long? = null
        var played = 0L
        // The television only says something when something changes, and standing still is no change.
        val looks = if (endless) flow { while (true) { emit(Unit); delay(stillMillis / 3) } } else flowOf(Unit)
        combine(c.status, looks, rearranged) { _, _, _ -> }.collect {
            // What it says meanwhile is about something that it doesn't have any more.
            if (rearranging) return@collect
            val now = System.nanoTime() / 1_000_000
            // One with DLNA may not know where it is in a channel. What it takes of it tells as much.
            val place = if (device.dlna != null) relay?.bytesServed?.toDouble() ?: 0.0 else c.status.value.positionSeconds
            val status = c.status.value.let { if (endless && pace.standsStill(it, place, now)) it.copy(playerState = CastPlayerState.BUFFERING) else it }
            loading = if (status.playerState == CastPlayerState.BUFFERING) loading ?: pace.movedAt else null
            if (status.playerState == CastPlayerState.PLAYING) playing = playing ?: now
            else playing?.let { played += now - it; playing = null }
            val finished = status.playerState == CastPlayerState.IDLE && status.idleReason == "FINISHED"
            // By somebody with the television's own remote control, if there was nothing wrong with the channel.
            val stoppedThere = status.playerState == CastPlayerState.IDLE && status.idleReason == "CANCELLED" && relay?.comingMillis.let { it == null || it >= steadyMillis }
            // Not while it has reason to: what doesn't come in is for the relay to wait for.
            val leftBehind = relay?.leftBehind == true && status.playerState != CastPlayerState.PAUSED
            val stuck = loading.let { it != null && now - it >= stuckMillis } && relay?.comingMillis.let { it == null || it >= stuckMillis }
            when {
                status.ended == CastStatus.EndReason.TAKEN_OVER -> return@collect endWith(mine, device, request, CastState.Reason.TAKEN_OVER)
                status.ended != null -> return@collect endWith(mine, device, request, CastState.Reason.LOST)
                relay?.upstreamFailed == true -> return@collect endWith(mine, device, request, CastState.Reason.PROVIDER)
                stoppedThere -> return@collect endWith(mine, device, request, CastState.Reason.STOPPED_THERE)
                endless && (stuck || finished || status.loadFailed || leftBehind || status.idleReason == "CANCELLED") -> {
                    val waiting = status.copy(playerState = CastPlayerState.BUFFERING, idleReason = null, loadFailed = false)
                    publish(mine, CastState.Casting(device, request.title, request.live, waiting))
                    revive(device, c, request, converted, self, port, restarts, played)?.let {
                        return@collect endWith(mine, device, request, it.reason, it.message)
                    }
                    pace.begin()
                    loading = null
                    playing = null
                    played = 0
                }
                finished -> return@collect endWith(mine, device, request, null)
                status.loadFailed -> return@collect endWith(mine, device, request, whoFailed(relay))
                else -> publish(mine, CastState.Casting(device, request.title, request.live, status))
            }
        }
    }

    /**
     * A television that hasn't been used for a while may sleep through the first knock on the door.
     * One that opens and then says nothing is awake, and isn't asked to do so all over again.
     */
    private suspend fun reach(device: CastDevice): CastLink? {
        repeat(KNOCKS) { time ->
            if (time > 0) delay(KNOCK_AGAIN_MILLIS)
            val c = newClient(device)
            client = c
            try {
                c.connect()
                return c
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                if (c.answered) return null
            }
        }
        return null
    }

    /**
     * Whether the picture on a television moves. It can't be asked: once it has begun to play, a
     * Chromecast goes on saying that it does while it waits for more. Its position is what gives it away.
     */
    private class Pace(private val stillMillis: Long) {
        private var position = Double.NaN
        private var moved = false

        /** When it last moved, or began to be watched. */
        var movedAt = System.nanoTime() / 1_000_000
            private set

        /** The channel has been given to the television again. */
        fun begin() {
            position = Double.NaN
            moved = false
            movedAt = System.nanoTime() / 1_000_000
        }

        fun standsStill(status: CastStatus, place: Double, now: Long): Boolean {
            if (status.playerState == CastPlayerState.PAUSED || place != position) {
                moved = !position.isNaN()
                movedAt = now
                position = place
            }
            return status.playerState == CastPlayerState.PLAYING && (!moved || now - movedAt >= stillMillis)
        }
    }

    /** Why a channel couldn't be brought back to the television. */
    private class GivenUp(val reason: CastState.Reason, val message: String? = null)

    /**
     * A channel has stopped on the television, which gives up long before the player on the phone would.
     * Opens it again and puts it back, and is as patient about it as that one. Null once it is back; also
     * if the television itself has gone, which is for the caller to look at next.
     */
    private suspend fun revive(
        device: CastDevice, c: CastLink, request: CastRequest, converted: Boolean, self: String, port: Int, restarts: Restarts, playedMillis: Long,
    ): GivenUp? {
        var refusals = 0
        var wait = restarts.waitMillis(playedMillis, patient = true)
        var why = GivenUp(CastState.Reason.PROVIDER)
        while (wait != null) {
            withTimeoutOrNull(wait) { c.status.first { it.ended != null } }
            if (c.status.value.ended != null) return null
            why = try {
                val stream = open(device, request, converted, self, port, afresh = true)
                if (show(c, request, stream)) {
                    ownAgain(c)
                    return null
                }
                if (c.status.value.ended != null) return null
                GivenUp(whoFailed(stream.relay))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                GivenUp(CastState.Reason.PROVIDER, (e as? Refused)?.message)
            }
            // The channel is there, and the television doesn't want it.
            if (why.reason == CastState.Reason.NOT_PLAYABLE && ++refusals == MOST_REFUSALS) return why
            wait = restarts.waitMillis(playedMillis = 0, patient = true)
        }
        return why
    }

    /** Why the television shows nothing of what [relay] has for it: there was nothing, or it can't. */
    private fun whoFailed(relay: CastRelay?): CastState.Reason =
        if (relay?.upstreamFailed == true || relay?.comingMillis == 0L) CastState.Reason.PROVIDER else CastState.Reason.NOT_PLAYABLE

    /** A server that was asked for a stream said no, and why. */
    private class Refused(message: String?) : Exception(message)

    /** A stream that is open at its source, the relay the television can fetch it from, and the subtitle files that came with it. */
    private class Stream(val relay: CastRelay, val started: CastRelay.Started, val texts: List<CastSubtitle>)

    private suspend fun open(device: CastDevice, request: CastRequest, converted: Boolean, self: String, port: Int, afresh: Boolean = false): Stream {
        relay?.stop()
        relay = null
        // Lets go of what was on before asking for this: they may have to share one tuner.
        address = null
        val opened = if (request.served == null) ServedStream.Opened(request.rawUrl) else try {
            // A television gives up long before it is clear that a server is gone.
            request.served.open(converted, afresh || request.served.elsewhere)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw Refused(e.message)
        } ?: throw Refused(null)
        address = opened.url
        val spec = StreamSpec.parse(opened.url)
        val r = CastRelay(
            http = http,
            upstreamUrl = spec.url,
            upstreamHeaders = spec.requestHeaders(request.defaultUserAgent),
            advertisedHost = self,
            port = port,
            renew = request.served?.let { served -> { asking, failed -> runBlocking { renewed(asking, served, converted, failed, request.defaultUserAgent) } } },
            tv = device.dlna,
            startSeconds = if (request.live) 0.0 else request.startMillis / 1000.0,
            texts = texts,
        )
        relay = r
        return Stream(r, withContext(Dispatchers.IO) { r.start() }, opened.subtitles.map(CastSubtitle::of))
    }

    /** Where the channel is to be had now, for the relay whose connection to it has ended. */
    private suspend fun renewed(
        asking: CastRelay, served: ServedStream, converted: Boolean, failed: Boolean, userAgent: String,
    ): CastRelay.Upstream? {
        val here = checkNotNull(scope.coroutineContext[ContinuationInterceptor])
        // What has stopped working is let go of first: the server may have only one tuner.
        withContext(here) { if (relay === asking) address = null }
        val from = served.again(converted, failed)?.url ?: return null
        withContext(here) { if (relay === asking) address = from }
        val spec = StreamSpec.parse(from)
        return CastRelay.Upstream(spec.url, spec.requestHeaders(userAgent))
    }

    /** Puts [stream] on the television. False if it won't play there. */
    private suspend fun show(c: CastLink, request: CastRequest, stream: Stream): Boolean {
        startsAnew = !request.live && stream.started.lengthSeconds != null
        if (!request.live) {
            found(stream.texts, request.subtitleOfItsOwn)
            readable()
        }
        return give(c, request, stream, if (request.live || startsAnew) 0.0 else request.startMillis / 1000.0, paused = false)
    }

    private suspend fun give(c: CastLink, request: CastRequest, stream: Stream, seconds: Double, paused: Boolean): Boolean {
        suspend fun once(): Boolean {
            val media = describe(c.device, request, stream, seconds, paused)
            given = Given(request, stream, media, _subtitles.value.delayMillis)
            return c.load(media) && settles(c)
        }
        if (once()) return true
        val on = _subtitles.value.on
        if (on == null || !c.status.value.loadFailed || c.status.value.ended != null) return false
        // Better without subtitles than nothing at all.
        _subtitles.update { it.copy(on = null, unreadable = on) }
        if (once()) return true
        // It wasn't them.
        _subtitles.update { if (it.on == null && it.unreadable == on) it.copy(on = on, unreadable = null) else it }
        return false
    }

    private fun describe(device: CastDevice, request: CastRequest, stream: Stream, seconds: Double, paused: Boolean): CastMedia {
        val started = stream.started
        val now = _subtitles.value
        val on = now.on?.let(texts::numberOf)
        var url = started.url
        val texts = when {
            request.live -> emptyList()
            // It gets the one that is on, beside the film.
            device.dlna != null -> listOfNotNull(on?.let { number ->
                val (film, text) = stream.relay.together(started.url, number, now.delayMillis)
                url = film
                CastMedia.Text(number, text, now.on.label, now.on.language)
            })
            else -> now.files.map { file ->
                val number = texts.numberOf(file)
                CastMedia.Text(number, stream.relay.textAddress(number, now.delayMillis), file.label, file.language)
            }
        }
        return CastMedia(
            url, started.contentType, request.title, request.live,
            startSeconds = seconds,
            seekable = started.seekable,
            fromSeconds = started.fromSeconds,
            lengthSeconds = started.lengthSeconds ?: (request.lengthMillis / 1000.0).takeIf { it > 0 && !request.live },
            paused = paused,
            texts = texts,
            textOn = on.takeIf { texts.isNotEmpty() },
            look = look.value,
        )
    }

    /** Waits for the television to actually show a picture, or give up. */
    private suspend fun settles(c: CastLink): Boolean {
        val status = withTimeoutOrNull(SETTLE_MILLIS) {
            c.status.first { it.playerState == CastPlayerState.PLAYING || it.playerState == CastPlayerState.PAUSED || it.loadFailed || it.ended != null }
        } ?: return false
        if (status.loadFailed || status.ended != null) return false
        // A stream the television accepts and then chokes on fails within a moment of starting.
        delay(confirmMillis)
        return c.status.value.let { !it.loadFailed && it.ended == null }
    }

    private suspend fun endWith(mine: Int, device: CastDevice, request: CastRequest, reason: CastState.Reason?, message: String? = null) {
        teardown(stopPlayer = reason == null || reason == CastState.Reason.NOT_PLAYABLE || reason == CastState.Reason.PROVIDER, report = true)
        publish(mine, if (reason == null) CastState.Idle else CastState.Failed(device, request.title, reason, message))
        // Leaves collect(): the client is closed, so its flow will not emit again; cancel ourselves.
        throw kotlinx.coroutines.CancellationException("Cast ended")
    }

    private suspend fun fail(mine: Int, device: CastDevice, request: CastRequest, reason: CastState.Reason, message: String? = null) {
        teardown(stopPlayer = true, report = false)
        publish(mine, CastState.Failed(device, request.title, reason, message))
    }

    private suspend fun teardown(stopPlayer: Boolean, report: Boolean, keep: CastLink? = null) {
        val c = client
        val req = request
        // The line that is kept is still the one for the buttons, and the one to hang up in the end.
        val kept = keep != null && keep === c
        if (!kept) client = null
        request = null
        given = null
        if (c != null && req != null && report && !req.live) {
            val s = c.status.value
            val duration = s.durationSeconds
            if (s.positionSeconds > 0 && duration != null) {
                withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { req.onStopped?.invoke((s.positionSeconds * 1000).toLong(), (duration * 1000).toLong()) }
                }
            }
        }
        // Stopped by name first, so the television is not left pulling at a stream that has gone.
        if (kept) withContext(kotlinx.coroutines.NonCancellable) { runCatching { keep.stopMedia() } }
        relay?.stop()
        relay = null
        if (kept) return
        if (c != null) withContext(kotlinx.coroutines.NonCancellable) { runCatching { c.close(stopPlayer) } }
        CastService.stop(context)
    }

    /**
     * For testing on an emulator, whose own address the television cannot reach: a debug build
     * reads `host:port` from the `debug_cast_advertise` preference and tells the television that
     * instead, binding the relay to that port so a forwarder on the host can reach it.
     */
    private fun debugAdvertise(): Pair<String, Int>? {
        if (!BuildConfig.DEBUG) return null
        val value = context.getSharedPreferences("opentv_settings", Context.MODE_PRIVATE).getString("debug_cast_advertise", null) ?: return null
        val port = value.substringAfterLast(':').toIntOrNull() ?: return null
        return value.substringBeforeLast(':') to port
    }

    companion object {
        private const val SETTLE_MILLIS = 45_000L
        private const val MOST_REFUSALS = 3
        private const val KNOCKS = 2
        private const val KNOCK_AGAIN_MILLIS = 1_000L
        private const val BETWEEN_TURNS_MILLIS = 100L

        /** How near the end of a film the button for going forward stops. */
        private const val BEFORE_END_SECONDS = 10.0

        /** A television that is as near as this is there, and one that hasn't got there after so long says something else. */
        private const val THERE_SECONDS = 5.0
        private const val THERE_MILLIS = 6_000L

        private const val READ_MILLIS = 8_000L

        /** After so long a television has told how loud it is after a turn, or somebody turned it over there. */
        private const val TOLD_BY_NOW_NANOS = 3_000_000_000L

        /**
         * This phone's address on the network that reaches [host]. Connecting a datagram socket
         * sends nothing; it only makes the system choose the route, and with it the address.
         */
        fun localAddressFacing(host: String): String? = runCatching {
            DatagramSocket().use { socket ->
                socket.connect(InetAddress.getByName(host), CastDevice.DEFAULT_PORT)
                socket.localAddress?.hostAddress?.takeIf { it != "0.0.0.0" && !it.startsWith("::") }
            }
        }.getOrNull()
    }
}
