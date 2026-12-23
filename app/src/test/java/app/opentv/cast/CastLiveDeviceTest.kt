package app.opentv.cast

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress

/**
 * The real thing: this code against a real Chromecast on the developer's network.
 *
 * Skipped unless OPENTV_CAST_DEVICE (the Chromecast's address), OPENTV_CAST_SELF (this
 * machine's address on the same network) and OPENTV_CAST_MEDIA (a web address serving t.ts as an
 * endless /live.ts, h.m3u8, t.mkv and t.mp4, with no CORS headers) are set.
 */
class CastLiveDeviceTest {
    private val deviceHost = System.getenv("OPENTV_CAST_DEVICE")
    private val self = System.getenv("OPENTV_CAST_SELF")
    private val media = System.getenv("OPENTV_CAST_MEDIA")
    // As patient as the app's own streaming client: a channel can take a while to send its first bytes.
    private val http = OkHttpClient.Builder().readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build()

    private fun cast(body: suspend (CastClient) -> Unit) = runBlocking {
        assumeTrue(deviceHost != null && self != null && media != null)
        val client = CastClient(CastDevice("Device under test", deviceHost!!))
        client.connect()
        try { body(client) } finally { client.close() }
    }

    private fun relay(path: String) =
        CastRelay(http, media + path, mapOf("User-Agent" to "OpenTV-test"), self!!, InetAddress.getByName("0.0.0.0"))

    private suspend fun CastClient.awaitPlaying(seconds: Long = 40) = withTimeout(seconds * 1000) {
        status.first { it.playerState == CastPlayerState.PLAYING || it.loadFailed }
    }

    /** Watches for [seconds]; returns how far the position moved and how many times it stalled. */
    private suspend fun CastClient.watch(seconds: Int): Pair<Double, Int> {
        val from = status.value.positionSeconds
        var stalls = 0
        var last = status.value.playerState
        repeat(seconds * 4) {
            delay(250)
            val now = status.value.playerState
            if (now == CastPlayerState.BUFFERING && last == CastPlayerState.PLAYING) stalls++
            last = now
        }
        return (status.value.positionSeconds - from) to stalls
    }

    @Test
    fun `a raw ts channel plays through the relay`() = cast { client ->
        val relay = relay("/live.ts")
        try {
            val started = relay.start()
            assertThat(started.kind).isEqualTo(CastRelay.Kind.TS_LIVE)
            assertThat(client.load(CastMedia(started.url, started.contentType, "Relay test: live TS", live = true))).isTrue()
            assertThat(client.awaitPlaying().loadFailed).isFalse()
            val (moved, stalls) = client.watch(45)
            println("TS live: moved ${moved}s in 45s, stalls=$stalls, served=${relay.bytesServed}")
            assertThat(moved).isGreaterThan(38.0)
            assertThat(stalls).isAtMost(1)
            client.pause()
            withTimeout(8_000) { client.status.first { it.playerState == CastPlayerState.PAUSED } }
            client.play()
            withTimeout(8_000) { client.status.first { it.playerState == CastPlayerState.PLAYING } }
        } finally { relay.stop() }
    }

    @Test
    fun `an HLS channel from a server without CORS plays through the relay`() = cast { client ->
        val relay = relay("/h.m3u8")
        try {
            val started = relay.start()
            assertThat(started.kind).isEqualTo(CastRelay.Kind.HLS)
            assertThat(client.load(CastMedia(started.url, started.contentType, "Relay test: HLS", live = false))).isTrue()
            assertThat(client.awaitPlaying().loadFailed).isFalse()
            val (moved, stalls) = client.watch(20)
            println("HLS: moved ${moved}s in 20s, stalls=$stalls")
            assertThat(moved).isGreaterThan(15.0)
        } finally { relay.stop() }
    }

    @Test
    fun `the same HLS channel sent directly is refused, which is why the relay exists`() = cast { client ->
        val ok = client.load(CastMedia("$media/h.m3u8", CastRelay.HLS_TYPE, "Direct HLS, no CORS", live = false), timeoutMillis = 20_000)
        if (ok) delay(6_000)
        println("Direct HLS without CORS: accepted=$ok state=${client.status.value}")
        assertThat(!ok || client.status.value.loadFailed || client.status.value.playerState == CastPlayerState.IDLE).isTrue()
    }

    @Test
    fun `a film plays through the relay from a resume point and seeks`() = cast { client ->
        val relay = relay("/t.mkv")
        try {
            val started = relay.start()
            assertThat(started.kind).isEqualTo(CastRelay.Kind.FILE)
            assertThat(started.contentType).isEqualTo("video/x-matroska")
            assertThat(client.load(CastMedia(started.url, started.contentType, "Relay test: film", live = false, startSeconds = 20.0))).isTrue()
            val playing = client.awaitPlaying()
            assertThat(playing.loadFailed).isFalse()
            delay(4_000)
            println("Film: resumed at ${client.status.value.positionSeconds}s of ${client.status.value.durationSeconds}s")
            assertThat(client.status.value.positionSeconds).isWithin(8.0).of(24.0)
            assertThat(client.status.value.durationSeconds).isWithin(2.0).of(90.0)
            client.seek(60.0)
            delay(5_000)
            println("Film: after seek ${client.status.value.positionSeconds}s")
            assertThat(client.status.value.positionSeconds).isWithin(8.0).of(64.0)
        } finally { relay.stop() }
    }
}
