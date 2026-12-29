package app.opentv.cast

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** A stand-in Cast device: speaks the same framing over a plain socket and plays nothing. */
internal class FakeReceiver(
    private val launches: Boolean = true,
    @Volatile var acceptsMedia: Boolean = true,
    private val answersPings: Boolean = true,
) {
    // On this address only. macOS gives one that listens everywhere a port that another pretend server
    // already has on this address, and then the calls go there.
    val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val received = CopyOnWriteArrayList<Pair<CastMessage, JsonObject>>()
    @Volatile var socket: Socket? = null
    @Volatile var sender = ""
    @Volatile var position = 0.0
    @Volatile var playerState = "IDLE"

    /** Subtitles and sounds that it finds in a stream itself, as it lists them. */
    @Volatile var finds = ""
    @Volatile private var given = ""
    @Volatile var active = listOf<Int>()
    @Volatile var length = 120.5

    /** What it won't play, by what it was told about it. */
    @Volatile var refuses: (JsonObject) -> Boolean = { false }

    /** Whether the picture moves while it says that it plays. */
    @Volatile var runs = false
        set(value) { position = current(); since = System.nanoTime(); field = value }
    private var since = System.nanoTime()
    private fun current() = if (runs && playerState == "PLAYING") position + (System.nanoTime() - since) / 1e9 else position
    private val transport = "web-7"

    init {
        Thread {
            try {
                val s = server.accept(); socket = s
                while (true) {
                    val m = CastMessage.readFrom(s.getInputStream())
                    val json = Json.parseToJsonElement(m.payload).jsonObject
                    received += m to json
                    sender = m.source
                    val id = json["requestId"]?.jsonPrimitive?.intOrNull ?: 0
                    when (json["type"]?.jsonPrimitive?.contentOrNull) {
                        "PING" -> if (answersPings) reply("receiver-0", CastMessage.NS_HEARTBEAT, """{"type":"PONG"}""")
                        "LAUNCH" -> if (launches) receiverStatus(id, running = true)
                        "GET_STATUS" -> if (m.namespace == CastMessage.NS_MEDIA) mediaStatus(id)
                        "LOAD" -> if (acceptsMedia && !refuses(json)) {
                            playerState = if (json["autoplay"]?.jsonPrimitive?.booleanOrNull == false) "PAUSED" else "PLAYING"
                            given = json["media"]!!.jsonObject["tracks"]?.jsonArray?.joinToString(",").orEmpty()
                            active = json["activeTrackIds"].numbers() ?: listOf()
                            since = System.nanoTime()
                            position = json["currentTime"]!!.jsonPrimitive.content.toDouble()
                            mediaStatus(id)
                        } else reply(transport, CastMessage.NS_MEDIA, """{"type":"LOAD_FAILED","requestId":$id}""")
                        "PAUSE" -> { playerState = "PAUSED"; mediaStatus(id) }
                        "PLAY" -> { playerState = "PLAYING"; mediaStatus(id) }
                        "EDIT_TRACKS_INFO" -> { json["activeTrackIds"].numbers()?.let { active = it }; mediaStatus(id) }
                        "SEEK" -> { position = json["currentTime"]!!.jsonPrimitive.content.toDouble(); mediaStatus(id) }
                        "SET_VOLUME" -> receiverStatus(id, running = true, level = 0.25)
                        "STOP" -> if (m.namespace == CastMessage.NS_RECEIVER) receiverStatus(id, running = false)
                    }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true }.start()
    }

    private fun JsonElement?.numbers() = this?.jsonArray?.map { it.jsonPrimitive.int }

    fun reply(source: String, namespace: String, payload: String) {
        val s = socket ?: return
        synchronized(this) { CastMessage(source, sender, namespace, payload).writeTo(s.getOutputStream()) }
    }

    fun receiverStatus(id: Int, running: Boolean, level: Double = 1.0, appId: String = CastClient.DEFAULT_MEDIA_RECEIVER) {
        val apps = if (running) """[{"appId":"$appId","displayName":"Default Media Receiver","sessionId":"s-1","transportId":"$transport"}]""" else "[]"
        reply("receiver-0", CastMessage.NS_RECEIVER, """{"type":"RECEIVER_STATUS","requestId":$id,"status":{"applications":$apps,"volume":{"controlType":"attenuation","level":$level,"muted":false}}}""")
    }

    fun mediaStatus(id: Int, idleReason: String? = null) {
        val idle = idleReason?.let { ""","idleReason":"$it"""" } ?: ""
        val tracks = listOf(finds, given).filter { it.isNotEmpty() }.joinToString(",")
        reply(transport, CastMessage.NS_MEDIA, """{"type":"MEDIA_STATUS","requestId":$id,"status":[{"mediaSessionId":3,"playerState":"$playerState","currentTime":${current()}$idle,"activeTrackIds":$active,"media":{"duration":$length,"tracks":[$tracks]}}]}""")
    }

    /** The device says what has become of what it was playing. */
    fun say(state: String, idleReason: String? = null) {
        playerState = state
        mediaStatus(0, idleReason)
    }

    /** The addresses it has been given to play. */
    fun loads(): List<String> = received.filter { it.second["type"]?.jsonPrimitive?.contentOrNull == "LOAD" }
        .map { it.second["media"]!!.jsonObject["contentId"]!!.jsonPrimitive.content }

    fun types(): List<String> = received.mapNotNull { it.second["type"]?.jsonPrimitive?.contentOrNull }
    fun last(type: String): Pair<CastMessage, JsonObject> = received.last { it.second["type"]?.jsonPrimitive?.contentOrNull == type }
    fun close() { runCatching { socket?.close() }; runCatching { server.close() } }
}
