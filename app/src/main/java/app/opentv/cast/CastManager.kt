/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.content.Context
import app.opentv.BuildConfig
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.coroutines.ContinuationInterceptor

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
    val discovery: TvDiscovery = TvDiscovery(context, http, scope),
) {
    private val _state = MutableStateFlow<CastState>(CastState.Idle)
    val state: StateFlow<CastState> = _state.asStateFlow()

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
        if (state is CastState.Idle || state is CastState.Failed) address = null
    }

    fun cast(device: CastDevice, request: CastRequest) {
        app.opentv.player.VideoStarting.announce()
        val mine = ++generation
        val previous = job
        wanted = request.rawUrl
        turnedAt = null
        dropOpening()
        // Straight away, not when the coroutine gets going: callers look at the state next.
        _state.value = CastState.Connecting(device, request.title)
        job = scope.launch {
            previous?.cancelAndJoin()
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
        val previous = job
        dropOpening()
        _state.value = CastState.Idle
        address = null
        return scope.launch {
            previous?.cancelAndJoin()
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

    fun seekTo(seconds: Double) {
        val from = request
        val on = activeDevice
        // One that gets a film as a single stream can't move about in it: it is given the film from there instead.
        if (startsAnew && from != null && on != null) cast(on, from.copy(startMillis = (seconds * 1000).toLong()))
        else withClient { it.seek(seconds) }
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
        combine(c.status, looks) { _, _ -> }.collect {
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
                if (show(c, request, stream) || c.status.value.ended != null) return null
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

    /** A stream that is open at its source, and the relay the television can fetch it from. */
    private class Stream(val relay: CastRelay, val started: CastRelay.Started)

    private suspend fun open(device: CastDevice, request: CastRequest, converted: Boolean, self: String, port: Int, afresh: Boolean = false): Stream {
        relay?.stop()
        relay = null
        // Lets go of what was on before asking for this: they may have to share one tuner.
        address = null
        val from = if (request.served == null) request.rawUrl else try {
            request.served.open(converted, afresh)?.url
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw Refused(e.message)
        } ?: throw Refused(null)
        address = from
        val spec = StreamSpec.parse(from)
        val r = CastRelay(
            http = http,
            upstreamUrl = spec.url,
            upstreamHeaders = spec.requestHeaders(request.defaultUserAgent),
            advertisedHost = self,
            port = port,
            renew = request.served?.let { served -> { asking -> runBlocking { renewed(asking, served, converted, request.defaultUserAgent) } } },
            tv = device.dlna,
            startSeconds = if (request.live) 0.0 else request.startMillis / 1000.0,
        )
        relay = r
        return Stream(r, withContext(Dispatchers.IO) { r.start() })
    }

    /** Where the channel is to be had now, for the relay whose connection to it has ended. */
    private suspend fun renewed(asking: CastRelay, served: ServedStream, converted: Boolean, userAgent: String): CastRelay.Upstream? {
        val here = checkNotNull(scope.coroutineContext[ContinuationInterceptor])
        // What has stopped working is let go of first: the server may have only one tuner.
        withContext(here) { if (relay === asking) address = null }
        val from = served.open(converted, afresh = true)?.url ?: return null
        withContext(here) { if (relay === asking) address = from }
        val spec = StreamSpec.parse(from)
        return CastRelay.Upstream(spec.url, spec.requestHeaders(userAgent))
    }

    /** Puts [stream] on the television. False if it won't play there. */
    private suspend fun show(c: CastLink, request: CastRequest, stream: Stream): Boolean {
        val started = stream.started
        startsAnew = !request.live && started.lengthSeconds != null
        val media = CastMedia(
            started.url, started.contentType, request.title, request.live,
            startSeconds = if (request.live || startsAnew) 0.0 else request.startMillis / 1000.0,
            seekable = started.seekable,
            fromSeconds = started.fromSeconds,
            lengthSeconds = started.lengthSeconds ?: (request.lengthMillis / 1000.0).takeIf { it > 0 && !request.live },
        )
        return c.load(media) && settles(c)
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
