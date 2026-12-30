/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import app.opentv.core.SubtitleLook
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A television, speaker or display that accepts casts. */
data class CastDevice(
    /** What its owner called it: "Living Room TV". */
    val name: String,
    val host: String,
    val port: Int = DEFAULT_PORT,
    /** "Chromecast", "Google Nest Hub Max"…; shown under the name when known. */
    val model: String? = null,
    /** Where one that has no Google Cast, but does have DLNA, takes its orders. */
    val dlna: DlnaControls? = null,
) {
    companion object {
        const val DEFAULT_PORT = 8009
    }
}

/** What to play, as the receiver needs it described. */
data class CastMedia(
    val url: String,
    /** `video/mp4`, `application/x-mpegURL`… */
    val contentType: String,
    val title: String,
    val live: Boolean,
    val subtitle: String? = null,
    val imageUrl: String? = null,
    val startSeconds: Double = 0.0,
    /** Any part of it can be asked for. */
    val seekable: Boolean = !live,
    /** How far into the film the stream begins, and how long the film is, where only the phone knows. */
    val fromSeconds: Double = 0.0,
    val lengthSeconds: Double? = null,
    /** Opened, and left standing at its first picture. */
    val paused: Boolean = false,
    /** The subtitle files that go with it, and the number of the one that is on. */
    val texts: List<Text> = emptyList(),
    val textOn: Int? = null,
    val look: SubtitleLook = SubtitleLook(),
) {
    data class Text(val number: Int, val url: String, val label: String?, val language: String?)
}

enum class CastPlayerState { IDLE, BUFFERING, PLAYING, PAUSED }

/** One of the pictures, sounds or subtitles that a device has found in what it plays, or was given with it. */
data class CastTrack(val number: Int, val isText: Boolean, val label: String?, val language: String?)

data class CastStatus(
    val connected: Boolean = false,
    /** Our player app is up on the device and will take a [CastClient.load]. */
    val ready: Boolean = false,
    val playerState: CastPlayerState = CastPlayerState.IDLE,
    /** Why it went idle: `FINISHED`, `ERROR`, `CANCELLED`, `INTERRUPTED`. */
    val idleReason: String? = null,
    val positionSeconds: Double = 0.0,
    val durationSeconds: Double? = null,
    val volume: Double? = null,
    val muted: Boolean = false,
    /** The device leaves volume to the television's own remote; a slider would do nothing. */
    val volumeFixed: Boolean = false,
    /** What there is to choose from in what it plays, and the numbers of what is on. */
    val tracks: List<CastTrack> = emptyList(),
    val tracksOn: Set<Int> = emptySet(),
    /** The receiver refused the last thing we asked it to play. */
    val loadFailed: Boolean = false,
    /** The connection is over, and why: closed here, taken over by another app, or lost. */
    val ended: EndReason? = null,
) {
    /** The subtitles in the stream itself, without the files that it was given beside that. */
    val ownTexts: List<CastTrack> get() = tracks.filter { it.isText && it.number < CastTexts.FIRST }

    enum class EndReason { CLOSED, TAKEN_OVER, LOST }
}

/**
 * A sender's end of one Cast connection: open it, start Google's default media player on the
 * device, hand it something to play, and steer it.
 *
 * Which calls may be made when, see [CastLink].
 */
class CastClient(
    override val device: CastDevice,
    private val openSocket: (CastDevice) -> Socket = CastSockets::open,
    private val heartbeatMillis: Long = 5_000,
    private val silenceTimeoutMillis: Long = 20_000,
    private val pollMillis: Long = 1_500,
) : CastLink {
    private val senderId = "sender-" + java.util.UUID.randomUUID().toString().take(8)
    private val requestIds = AtomicInteger(0)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()
    private val _status = MutableStateFlow(CastStatus())
    override val status: StateFlow<CastStatus> = _status.asStateFlow()

    override val answered: Boolean get() = socket != null

    private val writeLock = Any()
    @Volatile private var socket: Socket? = null
    @Volatile private var transportId: String? = null
    @Volatile private var sessionId: String? = null
    @Volatile private var mediaSessionId: Int? = null
    @Volatile private var lastHeardAt = 0L
    @Volatile private var closed = false
    @Volatile private var closing = false
    private var appSeen = false
    @Volatile private var launched = CompletableDeferred<Unit>()

    override suspend fun connect() = connect(LAUNCH_TIMEOUT_MILLIS)

    /**
     * Connects and starts the media player on the device. Throws [IOException] if the device
     * can't be reached or the player doesn't come up within [launchTimeoutMillis].
     */
    suspend fun connect(launchTimeoutMillis: Long) {
        withContext(Dispatchers.IO) {
            val s = openSocket(device)
            socket = s
            lastHeardAt = System.currentTimeMillis()
            startThread("cast-read") { readLoop(s) }
            startThread("cast-beat") { heartbeatLoop() }
            send(RECEIVER, CastMessage.NS_CONNECTION) { put("type", "CONNECT") }
            _status.update { it.copy(connected = true) }
        }
        // A device that is still closing the last cast refuses to start the player for a moment,
        // so a refusal is asked again before it is believed.
        var failure: Throwable? = null
        for (attempt in 1..LAUNCH_ATTEMPTS) {
            if (closed) break
            launched = CompletableDeferred()
            val waiting = launched
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    request(RECEIVER, CastMessage.NS_RECEIVER) { put("type", "LAUNCH"); put("appId", DEFAULT_MEDIA_RECEIVER) }
                }
                withTimeoutOrNull(launchTimeoutMillis) { waiting.await() } ?: throw IOException("The player did not start on ${device.name}")
            }
            if (outcome.isSuccess) return
            failure = outcome.exceptionOrNull()
            if (failure is kotlinx.coroutines.CancellationException && !closed) throw failure
            if (failure !is LaunchRefused) break
            kotlinx.coroutines.delay(LAUNCH_RETRY_MILLIS)
        }
        end(CastStatus.EndReason.LOST)
        throw IOException(failure?.message ?: "The player did not start on ${device.name}")
    }

    private class LaunchRefused(message: String) : IOException(message)

    override suspend fun load(media: CastMedia): Boolean {
        val transport = transportId ?: return false
        mediaSessionId = null
        _status.update {
            it.copy(
                loadFailed = false, idleReason = null, playerState = CastPlayerState.BUFFERING, positionSeconds = media.startSeconds, durationSeconds = null,
                tracks = emptyList(), tracksOn = setOfNotNull(media.textOn),
            )
        }
        val reply = withContext(Dispatchers.IO) {
            val waiting = runCatching { request(transport, CastMessage.NS_MEDIA) {
                put("type", "LOAD")
                put("autoplay", !media.paused)
                put("currentTime", media.startSeconds)
                // Without a word about it none of ours is on, and of a stream's own whichever that says.
                media.textOn?.let { put("activeTrackIds", numbers(listOf(it))) }
                putJsonObject("media") {
                    put("contentId", media.url)
                    put("contentType", media.contentType)
                    put("streamType", if (media.live) "LIVE" else "BUFFERED")
                    putJsonObject("metadata") {
                        put("metadataType", 0)
                        put("title", media.title)
                        media.subtitle?.let { put("subtitle", it) }
                        media.imageUrl?.let { image ->
                            put("images", JsonArray(listOf(buildJsonObject { put("url", image) })))
                        }
                    }
                    if (media.texts.isNotEmpty()) put("tracks", JsonArray(media.texts.map(::describe)))
                    // For what the stream has of its own, too.
                    textStyle(media.look)?.let { put("textTrackStyle", it) }
                }
            } }.getOrNull() ?: return@withContext null
            withTimeoutOrNull(LOAD_TIMEOUT_MILLIS) { runCatching { waiting.await() }.getOrNull() }
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val ok = reply != null && reply.string("type") == "MEDIA_STATUS"
        if (!ok) _status.update { it.copy(loadFailed = true, playerState = CastPlayerState.IDLE) }
        return ok
    }

    private fun describe(text: CastMedia.Text) = buildJsonObject {
        put("trackId", text.number)
        put("type", "TEXT")
        put("subtype", "SUBTITLES")
        put("trackContentId", text.url)
        put("trackContentType", "text/vtt")
        text.label?.let { put("name", it) }
        // Has to be there for subtitles.
        put("language", text.language ?: "und")
    }

    override suspend fun showText(number: Int?): Boolean {
        val status = _status.value
        // The list says everything that is to be on. What isn't subtitles stays as it is.
        val on = status.tracksOn.filter { other -> status.tracks.any { it.number == other && !it.isText } } + listOfNotNull(number)
        mediaCommand("EDIT_TRACKS_INFO") { put("activeTrackIds", numbers(on)) }
        _status.update { it.copy(tracksOn = on.toSet()) }
        return true
    }

    override suspend fun drawText(look: SubtitleLook) {
        // There is no word for its own way. This is nearly every device's.
        val style = textStyle(look) ?: textStyle(SubtitleLook(custom = true)) ?: return
        mediaCommand("EDIT_TRACKS_INFO") { put("textTrackStyle", style) }
    }

    private fun numbers(tracks: List<Int>) = JsonArray(tracks.map { JsonPrimitive(it) })

    override suspend fun play() = mediaCommand("PLAY")
    override suspend fun pause() = mediaCommand("PAUSE")
    override suspend fun stopMedia() = mediaCommand("STOP")

    /** A film that is paused stays so, as nothing is said about that. */
    override suspend fun seek(seconds: Double) = mediaCommand("SEEK") { put("currentTime", seconds.coerceAtLeast(0.0)) }

    override suspend fun setVolume(level: Double) = receiverCommand {
        put("type", "SET_VOLUME")
        putJsonObject("volume") { put("level", level.coerceIn(0.0, 1.0)) }
    }

    suspend fun setMuted(muted: Boolean) = receiverCommand {
        put("type", "SET_VOLUME")
        putJsonObject("volume") { put("muted", muted) }
    }

    /** Ends the connection. With [stopPlayer] the television also stops playing and goes back to its home screen. */
    override suspend fun close(stopPlayer: Boolean) {
        withContext(Dispatchers.IO) {
            if (stopPlayer) {
                val session = sessionId
                if (session != null) runCatching {
                    val stopping = request(RECEIVER, CastMessage.NS_RECEIVER) { put("type", "STOP"); put("sessionId", session) }
                    // Hanging up before the device has heard the stop leaves the picture on the television.
                    closing = true
                    withTimeoutOrNull(STOP_WAIT_MILLIS) { runCatching { stopping.await() } }
                }
            }
            runCatching { send(RECEIVER, CastMessage.NS_CONNECTION) { put("type", "CLOSE") } }
            end(CastStatus.EndReason.CLOSED)
        }
    }

    private suspend fun mediaCommand(type: String, extra: JsonObjectBuilder.() -> Unit = {}) {
        val transport = transportId ?: return
        val media = mediaSessionId ?: return
        withContext(Dispatchers.IO) {
            runCatching { request(transport, CastMessage.NS_MEDIA) { put("type", type); put("mediaSessionId", media); extra() } }
        }
    }

    private suspend fun receiverCommand(body: JsonObjectBuilder.() -> Unit) {
        withContext(Dispatchers.IO) { runCatching { request(RECEIVER, CastMessage.NS_RECEIVER, body) } }
    }

    private fun send(destination: String, namespace: String, body: JsonObjectBuilder.() -> Unit) {
        val s = socket ?: throw IOException("Not connected")
        val message = CastMessage(senderId, destination, namespace, buildJsonObject(body).toString())
        synchronized(writeLock) { message.writeTo(s.getOutputStream()) }
    }

    private fun request(destination: String, namespace: String, body: JsonObjectBuilder.() -> Unit): CompletableDeferred<JsonObject> {
        val id = requestIds.incrementAndGet()
        val waiting = CompletableDeferred<JsonObject>()
        pending[id] = waiting
        try {
            send(destination, namespace) { body(); put("requestId", id) }
        } catch (e: IOException) {
            pending.remove(id)
            throw e
        }
        return waiting
    }

    private fun readLoop(s: Socket) {
        try {
            val input = s.getInputStream()
            while (!closed) {
                val message = CastMessage.readFrom(input)
                lastHeardAt = System.currentTimeMillis()
                val json = runCatching { Json.parseToJsonElement(message.payload).jsonObject }.getOrNull() ?: continue
                handle(message, json)
            }
        } catch (_: Exception) {
            // Falls through to the end below: the socket closed, here or there.
        }
        end(CastStatus.EndReason.LOST)
    }

    private fun handle(message: CastMessage, json: JsonObject) {
        val type = json.string("type")
        when (message.namespace) {
            CastMessage.NS_HEARTBEAT ->
                if (type == "PING") runCatching { send(message.source, CastMessage.NS_HEARTBEAT) { put("type", "PONG") } }
            CastMessage.NS_CONNECTION ->
                // The player app closing its side means someone else started casting, or it was quit on the television.
                if (type == "CLOSE" && !closing) end(if (message.source == transportId) CastStatus.EndReason.TAKEN_OVER else CastStatus.EndReason.LOST)
            CastMessage.NS_RECEIVER -> when (type) {
                "RECEIVER_STATUS" -> onReceiverStatus(json)
                "LAUNCH_ERROR" -> launched.completeExceptionally(LaunchRefused("The player could not start on ${device.name}"))
            }
            CastMessage.NS_MEDIA -> when (type) {
                "MEDIA_STATUS" -> onMediaStatus(json)
                "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST", "INVALID_PLAYER_STATE" ->
                    if (type.startsWith("LOAD")) _status.update { it.copy(loadFailed = true, playerState = CastPlayerState.IDLE) }
            }
        }
        json["requestId"]?.jsonPrimitive?.intOrNull?.takeIf { it != 0 }?.let { pending.remove(it)?.complete(json) }
    }

    private fun onReceiverStatus(json: JsonObject) {
        val status = json["status"] as? JsonObject ?: return
        (status["volume"] as? JsonObject)?.let { volume ->
            _status.update {
                it.copy(
                    volume = volume["level"]?.jsonPrimitive?.doubleOrNull ?: it.volume,
                    muted = volume["muted"]?.jsonPrimitive?.booleanOrNull ?: it.muted,
                    volumeFixed = volume.string("controlType") == "fixed",
                )
            }
        }
        val apps = (status["applications"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val ours = apps.firstOrNull { it.string("appId") == DEFAULT_MEDIA_RECEIVER }
        if (ours != null) {
            val transport = ours.string("transportId") ?: return
            if (transportId != transport) {
                transportId = transport
                sessionId = ours.string("sessionId")
                runCatching {
                    send(transport, CastMessage.NS_CONNECTION) { put("type", "CONNECT") }
                    request(transport, CastMessage.NS_MEDIA) { put("type", "GET_STATUS") }
                }
            }
            appSeen = true
            _status.update { it.copy(ready = true) }
            launched.complete(Unit)
        } else if (appSeen && !closing) {
            // Our player was there and now is not: another app took the screen.
            end(CastStatus.EndReason.TAKEN_OVER)
        }
    }

    private fun onMediaStatus(json: JsonObject) {
        val entries = (json["status"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val entry = entries.firstOrNull() ?: return
        entry["mediaSessionId"]?.jsonPrimitive?.intOrNull?.let { mediaSessionId = it }
        val state = when (entry.string("playerState")) {
            "PLAYING" -> CastPlayerState.PLAYING
            "PAUSED" -> CastPlayerState.PAUSED
            "BUFFERING" -> CastPlayerState.BUFFERING
            else -> CastPlayerState.IDLE
        }
        val media = entry["media"] as? JsonObject
        val duration = media?.get("duration")?.jsonPrimitive?.doubleOrNull?.takeIf { it > 0 }
        // Only said when it has changed.
        val tracks = (media?.get("tracks") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::track) }
        val tracksOn = (entry["activeTrackIds"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }?.toSet()
        _status.update {
            it.copy(
                playerState = state,
                // Said once. An answer that crossed with it may only say that the device is idle.
                idleReason = if (state == CastPlayerState.IDLE) entry.string("idleReason") ?: it.idleReason else null,
                positionSeconds = entry["currentTime"]?.jsonPrimitive?.doubleOrNull ?: it.positionSeconds,
                durationSeconds = duration ?: it.durationSeconds,
                tracks = tracks ?: it.tracks,
                tracksOn = tracksOn ?: it.tracksOn,
                loadFailed = it.loadFailed || (state == CastPlayerState.IDLE && entry.string("idleReason") == "ERROR"),
            )
        }
    }

    private fun track(json: JsonObject): CastTrack? {
        val number = (json["trackId"] as? JsonPrimitive)?.intOrNull ?: return null
        return CastTrack(number, json.string("type") == "TEXT", json.string("name")?.ifBlank { null }, json.string("language")?.ifBlank { null })
    }

    private fun heartbeatLoop() {
        var lastPoll = 0L
        while (!closed) {
            try {
                Thread.sleep(minOf(heartbeatMillis, pollMillis).coerceAtLeast(50))
            } catch (_: InterruptedException) {
                return
            }
            if (closed) return
            val now = System.currentTimeMillis()
            if (now - lastHeardAt > silenceTimeoutMillis) {
                end(CastStatus.EndReason.LOST)
                return
            }
            runCatching {
                if (now - lastBeatAt >= heartbeatMillis) {
                    lastBeatAt = now
                    send(RECEIVER, CastMessage.NS_HEARTBEAT) { put("type", "PING") }
                }
                // The receiver only reports changes, so the position is asked for while something is on.
                val transport = transportId
                val playing = _status.value.playerState != CastPlayerState.IDLE
                if (transport != null && mediaSessionId != null && playing && now - lastPoll >= pollMillis) {
                    lastPoll = now
                    request(transport, CastMessage.NS_MEDIA) { put("type", "GET_STATUS") }
                }
            }
        }
    }

    @Volatile private var lastBeatAt = 0L

    private fun end(reason: CastStatus.EndReason) {
        synchronized(this) {
            if (closed) return
            closed = true
        }
        runCatching { socket?.close() }
        pending.values.forEach { it.completeExceptionally(IOException("Connection to ${device.name} ended")) }
        pending.clear()
        if (!launched.isCompleted) launched.completeExceptionally(IOException("Connection to ${device.name} ended"))
        _status.update { it.copy(connected = false, ready = false, playerState = CastPlayerState.IDLE, ended = reason) }
    }

    private fun startThread(name: String, body: () -> Unit) {
        Thread(body, name).apply { isDaemon = true }.start()
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    companion object {
        /** Google's Default Media Receiver: the stock player every Cast device has. */
        const val DEFAULT_MEDIA_RECEIVER = "CC1AD845"
        private const val RECEIVER = "receiver-0"
        private const val LAUNCH_TIMEOUT_MILLIS = 25_000L
        private const val LOAD_TIMEOUT_MILLIS = 30_000L
        private const val LAUNCH_ATTEMPTS = 4
        private const val LAUNCH_RETRY_MILLIS = 1_500L
        private const val STOP_WAIT_MILLIS = 3_000L
    }
}
