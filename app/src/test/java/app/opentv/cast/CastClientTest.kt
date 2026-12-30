package app.opentv.cast

import com.google.common.truth.Truth.assertThat
import java.net.InetAddress
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket

class CastClientTest {
    private val receivers = ArrayList<FakeReceiver>()

    @After
    fun tearDown() = receivers.forEach { it.close() }

    private fun pair(receiver: FakeReceiver, silenceTimeout: Long = 20_000): CastClient {
        receivers += receiver
        return CastClient(
            CastDevice("Test TV", "127.0.0.1", receiver.server.localPort),
            openSocket = { Socket(it.host, it.port) },
            heartbeatMillis = 100,
            silenceTimeoutMillis = silenceTimeout,
            pollMillis = 100,
        )
    }

    private suspend fun CastClient.await(what: (CastStatus) -> Boolean): CastStatus = withTimeout(5_000) { status.first(what) }

    private val film = CastMedia("http://192.168.0.5:9000/x/film.mp4", "video/mp4", "A Film", live = false, startSeconds = 42.0)

    @Test
    fun `connecting launches the default player and joins it`() = runBlocking {
        val receiver = FakeReceiver()
        val client = pair(receiver)
        client.connect()
        assertThat(client.status.value.ready).isTrue()
        assertThat(client.status.value.volume).isEqualTo(1.0)
        val launch = receiver.last("LAUNCH")
        assertThat(launch.first.destination).isEqualTo("receiver-0")
        assertThat(launch.second["appId"]!!.jsonPrimitive.content).isEqualTo("CC1AD845")
        // A CONNECT to the receiver, then one to the player app's own channel. The client doesn't
        // wait for that last one to arrive, so the television may be a moment behind.
        fun connects() = receiver.received.filter { it.second["type"]?.jsonPrimitive?.contentOrNull == "CONNECT" }.map { it.first.destination }
        withTimeoutOrNull(5_000) { while (connects().size < 2) delay(5) }
        assertThat(connects()).containsExactly("receiver-0", "web-7").inOrder()
        client.close()
    }

    @Test
    fun `loading sends the media and reports it playing from the resume point`() = runBlocking {
        val receiver = FakeReceiver()
        val client = pair(receiver)
        client.connect()
        assertThat(client.load(film)).isTrue()
        val (message, load) = receiver.last("LOAD")
        assertThat(message.destination).isEqualTo("web-7")
        assertThat(message.namespace).isEqualTo(CastMessage.NS_MEDIA)
        val media = load["media"]!!.jsonObject
        assertThat(media["contentId"]!!.jsonPrimitive.content).isEqualTo(film.url)
        assertThat(media["contentType"]!!.jsonPrimitive.content).isEqualTo("video/mp4")
        assertThat(media["streamType"]!!.jsonPrimitive.content).isEqualTo("BUFFERED")
        assertThat(media["metadata"]!!.jsonObject["title"]!!.jsonPrimitive.content).isEqualTo("A Film")
        assertThat(load["currentTime"]!!.jsonPrimitive.content.toDouble()).isEqualTo(42.0)
        val status = client.await { it.playerState == CastPlayerState.PLAYING }
        assertThat(status.positionSeconds).isEqualTo(42.0)
        assertThat(status.durationSeconds).isEqualTo(120.5)
        client.close()
    }

    @Test
    fun `a live channel is described as live`() = runBlocking {
        val receiver = FakeReceiver()
        val client = pair(receiver)
        client.connect()
        client.load(CastMedia("http://192.168.0.5:9000/x/live.m3u8", "application/x-mpegURL", "News", live = true))
        assertThat(receiver.last("LOAD").second["media"]!!.jsonObject["streamType"]!!.jsonPrimitive.content).isEqualTo("LIVE")
        client.close()
    }

    @Test
    fun `pause, play, seek and volume reach the device`() = runBlocking {
        val receiver = FakeReceiver()
        val client = pair(receiver)
        client.connect()
        client.load(film)
        client.pause()
        client.await { it.playerState == CastPlayerState.PAUSED }
        assertThat(receiver.last("PAUSE").second["mediaSessionId"]!!.jsonPrimitive.content).isEqualTo("3")
        client.play()
        client.await { it.playerState == CastPlayerState.PLAYING }
        client.seek(90.0)
        assertThat(client.await { it.positionSeconds == 90.0 }.positionSeconds).isEqualTo(90.0)
        // Nothing about playing: a film that is paused stays paused.
        assertThat(receiver.last("SEEK").second["resumeState"]).isNull()
        client.setVolume(0.25)
        assertThat(client.await { it.volume == 0.25 }.volume).isEqualTo(0.25)
        assertThat(receiver.last("SET_VOLUME").first.destination).isEqualTo("receiver-0")
        client.close()
    }

    @Test
    fun `the position follows the device while it plays`() = runBlocking {
        val receiver = FakeReceiver()
        val client = pair(receiver)
        client.connect()
        client.load(film)
        receiver.position = 61.5 // the device has moved on; only a poll will show it
        assertThat(client.await { it.positionSeconds == 61.5 }.positionSeconds).isEqualTo(61.5)
        client.close()
    }

    @Test
    fun `a refused stream is reported, not left spinning`() = runBlocking {
        val receiver = FakeReceiver(acceptsMedia = false)
        val client = pair(receiver)
        client.connect()
        assertThat(client.load(film)).isFalse()
        assertThat(client.status.value.loadFailed).isTrue()
        assertThat(client.status.value.playerState).isEqualTo(CastPlayerState.IDLE)
        client.close()
    }

    @Test
    fun `a stream that dies on the device is reported`() = runBlocking {
        val receiver = FakeReceiver()
        val client = pair(receiver)
        client.connect()
        client.load(film)
        receiver.playerState = "IDLE"
        receiver.mediaStatus(0, idleReason = "ERROR")
        val status = client.await { it.playerState == CastPlayerState.IDLE }
        assertThat(status.idleReason).isEqualTo("ERROR")
        assertThat(status.loadFailed).isTrue()
        client.close()
    }

    @Test
    fun `a film that finishes is reported as finished`() = runBlocking {
        val receiver = FakeReceiver()
        val client = pair(receiver)
        client.connect()
        client.load(film)
        receiver.playerState = "IDLE"
        receiver.mediaStatus(0, idleReason = "FINISHED")
        val status = client.await { it.idleReason == "FINISHED" }
        assertThat(status.loadFailed).isFalse()
        client.close()
    }

    @Test
    fun `a device that says why it stopped only once is taken at its word`() = runBlocking<Unit> {
        val receiver = FakeReceiver()
        val client = pair(receiver)
        client.connect()
        client.load(film)
        receiver.say("IDLE", "FINISHED")
        // The answer to a question asked in the same moment: idle, and no word about the reason.
        receiver.position = 120.0
        receiver.mediaStatus(0)
        assertThat(client.await { it.positionSeconds == 120.0 }.idleReason).isEqualTo("FINISHED")

        // It was the reason for that film, not for the next one.
        client.load(film)
        assertThat(client.await { it.playerState == CastPlayerState.PLAYING }.idleReason).isNull()
        client.close()
    }

    @Test
    fun `closing stops the player on the television`() = runBlocking {
        val receiver = FakeReceiver()
        val client = pair(receiver)
        client.connect()
        client.close()
        assertThat(client.status.value.ended).isEqualTo(CastStatus.EndReason.CLOSED)
        withTimeout(2_000) { while ("STOP" !in receiver.types()) kotlinx.coroutines.delay(20) }
        assertThat(receiver.last("STOP").second["sessionId"]!!.jsonPrimitive.content).isEqualTo("s-1")
    }

    @Test
    fun `another app taking the screen ends the session`() = runBlocking {
        val receiver = FakeReceiver()
        val client = pair(receiver)
        client.connect()
        receiver.receiverStatus(0, running = true, appId = "YouTube")
        assertThat(client.await { it.ended != null }.ended).isEqualTo(CastStatus.EndReason.TAKEN_OVER)
    }

    @Test
    fun `the device going away ends the session`() = runBlocking {
        val receiver = FakeReceiver()
        val client = pair(receiver)
        client.connect()
        receiver.socket!!.close()
        assertThat(client.await { it.ended != null }.ended).isEqualTo(CastStatus.EndReason.LOST)
    }

    @Test
    fun `a device that goes silent is given up on`() = runBlocking {
        val receiver = FakeReceiver(answersPings = false)
        val client = pair(receiver, silenceTimeout = 400)
        // On a slow machine that may be before it has even connected.
        runCatching { client.connect() }
        assertThat(client.await { it.ended != null }.ended).isEqualTo(CastStatus.EndReason.LOST)
        assertThat(receiver.types()).contains("PING")
    }

    @Test
    fun `a device whose player never starts fails the connect`() = runBlocking {
        val receiver = FakeReceiver(launches = false)
        val client = pair(receiver)
        val failure = runCatching { client.connect(launchTimeoutMillis = 300) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(client.status.value.ended).isNotNull()
    }

    @Test
    fun `nothing listening fails the connect`() = runBlocking {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val client = CastClient(CastDevice("Gone", "127.0.0.1", port), openSocket = { Socket(it.host, it.port) })
        assertThat(runCatching { client.connect() }.exceptionOrNull()).isInstanceOf(IOException::class.java)
    }

    @Test
    fun `a device that takes the call and says nothing is not waited for for ever`() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { silent ->
            val device = CastDevice("Silent", "127.0.0.1", silent.localPort)
            val failure = runCatching { CastSockets.open(device, greetingTimeoutMillis = 200) }.exceptionOrNull()
            assertThat(failure).isInstanceOf(IOException::class.java)
        }
    }

    @Test
    fun `an address off the local network is refused before connecting`() {
        val failure = runCatching { CastSockets.open(CastDevice("Remote", "8.8.8.8")) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(failure!!.message).contains("local network")
    }
}
