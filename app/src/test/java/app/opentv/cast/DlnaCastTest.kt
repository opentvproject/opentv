/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.player.StreamsInUse
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.net.ConnectException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A whole cast to a television that has DLNA, from a pretend provider to a pretend television. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class DlnaCastTest {
    private val clip = javaClass.classLoader!!.getResourceAsStream("cast/sample.ts")!!.use { it.readBytes() }.let { it.copyOf(it.size / 188 * 188) }
    private val film = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(5_000)

    /** How many clips the provider sends on one connection to a channel. */
    @Volatile private var clips = Int.MAX_VALUE

    /** How many are watching a channel just now. */
    private val watching = AtomicInteger()

    private val provider = FakeHttpServer { request ->
        when (val path = request.path) {
            "/film.mkv" -> {
                val range = request.headers["range"]
                val type = "Content-Type" to "video/x-matroska"
                if (range == null) Response(200, film, mapOf(type, "Accept-Ranges" to "bytes"))
                else Response(206, film.copyOfRange(0, 1), mapOf(type, "Content-Range" to "bytes 0-0/${film.size}"))
            }
            "/film.m3u8" -> Response(
                200, "#EXTM3U\n#EXT-X-TARGETDURATION:600\n#EXT-X-MEDIA-SEQUENCE:0\n" + (0..5).joinToString("") { "#EXTINF:600.0,\npiece$it.ts\n" } + "#EXT-X-ENDLIST\n",
                "application/vnd.apple.mpegurl",
            )
            "/separate.m3u8" -> Response(
                200, "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",DEFAULT=YES,URI=\"sound.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1000,AUDIO=\"a\"\nfilm.m3u8\n",
                "application/vnd.apple.mpegurl",
            )
            else -> if (path.startsWith("/piece")) Response(200, clip, mapOf("Content-Type" to "video/mp2t")) else Response(
                headers = mapOf("Content-Type" to "video/mp2t"),
                stream = { out ->
                    watching.incrementAndGet()
                    try {
                        for (i in 0 until clips) {
                            out.write(clip)
                            out.flush()
                            Thread.sleep(100)
                        }
                    } finally {
                        watching.decrementAndGet()
                    }
                },
            )
        }
    }

    private val television = FakeDlnaTv(fetches = true)
    private val network = FakeDlnaNetwork().apply { locations = listOf(television.server.url + "/desc.xml") }
    private val http = OkHttpClient()
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** For how long a channel has to come in before a television that stops was stopped by somebody. */
    private var steadyMillis = 1_000L
    private val manager by lazy {
        CastManager(
            app, http, scope,
            newClient = {
                if (it.dlna != null) DlnaClient(it, http, pollMillis = 40, lostMillis = 800, startMillis = 2_000, silentMillis = 300)
                else CastClient(it, openSocket = { throw ConnectException("nobody there") })
            },
            stuckMillis = 1_500, stillMillis = 700, confirmMillis = 200, steadyMillis = steadyMillis,
            discovery = TvDiscovery(app, DlnaDiscovery(http, scope, network.address, network.address.port), scope),
        ).also { scope.launch { it.state.collect { state -> told += state } } }
    }

    /** Everything the screens were told, in order. */
    private val told = CopyOnWriteArrayList<CastState>()
    private val stoppedAt = CopyOnWriteArrayList<Pair<Long, Long>>()

    @After
    fun tearDown() {
        runBlocking {
            val ending = withContext(main) { manager.stop() }
            // Whatever is still open would ask the pretend servers of later tests.
            assertWithMessage("ended").that(withTimeoutOrNull(15_000) { ending.join() }).isNotNull()
        }
        assertThat(StreamsInUse.urls.value).isEmpty()
        scope.cancel()
        main.close()
        television.close()
        network.close()
        provider.close()
    }

    private fun until(what: String, seconds: Int = 15, holds: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1_000L
        while (!holds()) {
            assertWithMessage("Never: $what (${manager.state.value}, ${television.names()})").that(System.currentTimeMillis()).isLessThan(deadline)
            Thread.sleep(20)
        }
    }

    private fun <T> onMain(what: () -> T): T = runBlocking { withContext(main) { what() } }

    private fun give(path: String, live: Boolean = true, startMillis: Long = 0, to: CastDevice = television.device) = onMain {
        manager.cast(to, CastRequest(provider.url + path, "News", "OpenTVTest/1", live, startMillis) { at, of -> stoppedAt += at to of })
    }

    private fun cast(path: String, live: Boolean = true, startMillis: Long = 0) {
        give(path, live, startMillis)
        until("on the television") { player() == CastPlayerState.PLAYING }
    }

    private val casting get() = manager.state.value as? CastState.Casting
    private fun player() = casting?.status?.playerState
    private fun failure() = (manager.state.value as? CastState.Failed)?.reason
    private fun given() = television.names().count { it == "SetAVTransportURI" }

    @Test
    fun `a channel goes to the television as one stream`() {
        cast("/live/me/secret/7.ts")
        until("watched") { television.bytes().size >= clip.size * 5 }
        TsReading(television.bytes()).checkSmooth("a channel")
        assertThat(television.gotType).isEqualTo("video/mpeg")
        assertThat(casting!!.device.name).isEqualTo("Living Room TV")
        // Anybody on the network may ask the television what it plays.
        assertThat(television.orders.toString()).doesNotContain("secret")
        assertThat(television.orders.toString()).doesNotContain(provider.url)
        assertThat(watching.get()).isEqualTo(1)
    }

    @Test
    fun `stopping stops it on both ends`() {
        cast("/live/1.ts")
        onMain { manager.stop() }
        until("told") { television.names().last() == "Stop" }
        until("let go of the provider") { watching.get() == 0 }
        assertThat(manager.state.value).isEqualTo(CastState.Idle)
    }

    @Test
    fun `the next channel takes the place of the one before`() {
        cast("/live/1.ts")
        give("/live/2.ts")
        until("the other one") { provider.requests.any { it.path == "/live/2.ts" } && player() == CastPlayerState.PLAYING && given() == 2 }
        until("only one") { watching.get() == 1 }
        assertThat(television.names().filter { it != "SetVolume" }).containsExactly("SetAVTransportURI", "Play", "Stop", "SetAVTransportURI", "Play").inOrder()
        assertThat(told.filterIsInstance<CastState.Failed>()).isEmpty()
    }

    /** The line to the television is kept for the next channel. The buttons need it as much as before. */
    @Test
    fun `after a change of channel the buttons still reach the television`() {
        cast("/live/1.ts")
        cast("/live/2.ts")
        onMain { manager.togglePause() }
        until("paused") { player() == CastPlayerState.PAUSED }
        onMain { manager.togglePause() }
        until("playing") { player() == CastPlayerState.PLAYING }
        until("it has said how loud it is") { casting?.status?.volume == 0.19 }
        onMain { manager.turnVolume(louder = true) }
        until("louder") { television.volume == 21 }
        onMain { manager.stop() }
        until("told to stop") { television.names().last() == "Stop" }
        until("left in peace") {
            val asked = television.orders.size
            Thread.sleep(400)
            television.orders.size == asked
        }
    }

    @Test
    fun `the television notices nothing of a channel that breaks off`() {
        clips = 6
        cast("/live/1.ts")
        until("opened again") { provider.requests.size >= 4 }
        until("watched") { television.bytes().size >= clip.size * 20 }
        TsReading(television.bytes()).checkSmooth("a channel that breaks off")
        assertThat(given()).isEqualTo(1)
        assertThat(television.server.requests.size).isGreaterThan(5)
        assertThat(told.filterIsInstance<CastState.Failed>()).isEmpty()
    }

    @Test
    fun `a television that has given up is given the channel again`() {
        clips = 3
        steadyMillis = 60_000
        cast("/live/1.ts")
        // The channel has only just come back, so nobody can say that it was somebody's wish.
        until("broken off") { provider.requests.size >= 2 }
        television.become("STOPPED")
        until("given again") { given() == 2 && player() == CastPlayerState.PLAYING }
        assertThat(told.filterIsInstance<CastState.Failed>()).isEmpty()
    }

    @Test
    fun `somebody uses the television's own remote control`() {
        cast("/live/1.ts")
        Thread.sleep(1_300)
        television.become("STOPPED")
        until("noticed") { failure() != null }
        assertThat(failure()).isEqualTo(CastState.Reason.STOPPED_THERE)
        until("let go of the provider") { watching.get() == 0 }
        assertThat(given()).isEqualTo(1)
    }

    @Test
    fun `a channel that is paused is left alone`() {
        cast("/live/1.ts")
        onMain { manager.togglePause() }
        until("paused") { player() == CastPlayerState.PAUSED }
        Thread.sleep(2_500)
        assertThat(player()).isEqualTo(CastPlayerState.PAUSED)
        onMain { manager.togglePause() }
        until("playing") { player() == CastPlayerState.PLAYING }
        assertThat(given()).isEqualTo(1)
    }

    @Test
    fun `the phone's volume keys are the television's while it plays`() {
        assertThat(onMain { manager.turnVolume(louder = true) }).isNull()
        cast("/live/1.ts")
        until("it has said how loud it is") { casting?.status?.volume == 0.19 }
        onMain { repeat(5) { manager.turnVolume(louder = true) } }
        until("louder") { television.volume == 29 }
        // A key that is held down: not every press has to arrive.
        assertThat(television.names().count { it == "SetVolume" }).isLessThan(5)
        assertThat(onMain { manager.turnVolume(louder = false) }).isWithin(1e-6).of(0.27)
        until("quieter") { television.volume == 27 }
        onMain { repeat(40) { manager.turnVolume(louder = false) } }
        until("silent") { television.volume == 0 }
        onMain { manager.stop() }
        assertThat(onMain { manager.turnVolume(louder = true) }).isNull()
    }

    @Test
    fun `a television that keeps its volume to itself leaves the keys to the phone`() {
        give("/live/1.ts", to = television.device.let { it.copy(dlna = it.dlna!!.copy(rendering = null)) })
        until("on the television") { player() == CastPlayerState.PLAYING }
        assertThat(onMain { manager.turnVolume(louder = true) }).isNull()
        assertThat(television.names()).doesNotContain("SetVolume")
    }

    @Test
    fun `a film goes on where it was left, and it is known where it stopped`() {
        television.length = 5_400.0
        television.inHandMillis = 60_000
        cast("/film.mkv", live = false, startMillis = 600_000)
        assertThat(television.uri).endsWith("/film.mkv")
        until("moved on") { television.names().contains("Seek") && casting!!.status.positionSeconds >= 600 && casting!!.status.durationSeconds == 5_400.0 }
        onMain { manager.seekTo(900.0) }
        until("moved on again") { casting!!.status.positionSeconds >= 900 }
        assertThat(given()).isEqualTo(1)
        onMain { manager.stop() }
        until("written down") { stoppedAt.isNotEmpty() }
        assertThat(stoppedAt.single().first).isAtLeast(900_000)
        assertThat(stoppedAt.single().second).isEqualTo(5_400_000)
    }

    @Test
    fun `where a film stopped is known even if the television never says where it is`() {
        television.placeWords = "00:00:00"
        television.inHandMillis = 60_000
        onMain {
            manager.cast(television.device, CastRequest(provider.url + "/film.mkv", "A film", "OpenTVTest/1", live = false, startMillis = 600_000, lengthMillis = 3_600_000) { at, of -> stoppedAt += at to of })
        }
        until("counted") { (casting?.status?.positionSeconds ?: 0.0) > 600.5 }
        assertThat(casting!!.status.durationSeconds).isEqualTo(3_600.0)
        onMain { manager.stop() }
        until("written down") { stoppedAt.isNotEmpty() }
        assertThat(stoppedAt.single().first).isAtLeast(600_500)
        assertThat(stoppedAt.single().first).isLessThan(620_000)
        assertThat(stoppedAt.single().second).isEqualTo(3_600_000)
    }

    @Test
    fun `a film that is over is over`() {
        television.length = 100.0
        television.inHandMillis = 60_000
        cast("/film.mkv", live = false)
        television.jumpTo(98.0)
        until("near its end") { casting!!.status.positionSeconds >= 98 }
        television.become("STOPPED")
        television.jumpTo(0.0)
        until("over") { manager.state.value == CastState.Idle }
        assertThat(stoppedAt.single().first).isAtLeast(98_000)
        assertThat(told.filterIsInstance<CastState.Failed>()).isEmpty()
    }

    @Test
    fun `a film in pieces is given to it from where one wants to be`() {
        television.inHandMillis = 60_000
        cast("/film.m3u8", live = false, startMillis = 1_300_000)
        fun pieces() = provider.requests.map { it.path }.filter { it.startsWith("/piece") }
        until("there") { pieces().size == 4 }
        assertThat(pieces().first()).isEqualTo("/piece2.ts")
        assertThat(casting!!.status.positionSeconds).isAtLeast(1_200.0)
        assertThat(casting!!.status.positionSeconds).isLessThan(1_300.0)
        assertThat(casting!!.status.durationSeconds).isEqualTo(3_600.0)
        onMain { manager.seekTo(3_010.0) }
        until("there") { pieces().size == 5 && player() == CastPlayerState.PLAYING }
        assertThat(pieces().last()).isEqualTo("/piece5.ts")
        assertThat(casting!!.status.positionSeconds).isAtLeast(3_000.0)
        assertThat(television.names()).doesNotContain("Seek")
        assertThat(told.filterIsInstance<CastState.Failed>()).isEmpty()
    }

    @Test
    fun `what it can't have is said to be so`() {
        give("/separate.m3u8")
        until("refused") { failure() != null }
        assertThat(failure()).isEqualTo(CastState.Reason.NOT_PLAYABLE)
        assertThat(given()).isEqualTo(0)
    }

    @Test
    fun `what it won't have is said to be so`() {
        television.refusals["SetAVTransportURI"] = MutableList(20) { 714 }
        television.inHandMillis = 60_000
        give("/film.mkv", live = false)
        until("refused") { failure() != null }
        assertThat(failure()).isEqualTo(CastState.Reason.NOT_PLAYABLE)
    }

    @Test
    fun `an address that somebody typed may be that of a television with DLNA`() {
        give("/live/1.ts", to = CastDevice("127.0.0.1", "127.0.0.1", CastDevice.DEFAULT_PORT))
        until("on the television") { player() == CastPlayerState.PLAYING }
        assertThat(casting!!.device.name).isEqualTo("Living Room TV")
        assertThat(casting!!.device.dlna).isNotNull()
        assertThat(watching.get()).isEqualTo(1)
    }

    @Test
    fun `a television that is switched off is missed`() {
        cast("/live/1.ts")
        television.close()
        until("missed") { failure() != null }
        assertThat(failure()).isEqualTo(CastState.Reason.LOST)
        until("let go of the provider") { watching.get() == 0 }
    }

    @Test
    fun `somebody else has it now`() {
        cast("/live/1.ts")
        until("known by its name") { television.orders.count { it.first == "GetPositionInfo" } > 3 }
        television.uri = "http://127.0.0.1:9/another/film.mp4"
        until("noticed") { failure() != null }
        assertThat(failure()).isEqualTo(CastState.Reason.TAKEN_OVER)
        assertThat(television.names()).doesNotContain("Stop")
    }
}
