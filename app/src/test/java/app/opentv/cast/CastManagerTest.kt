/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.player.ServedStream
import app.opentv.player.StreamsInUse
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.decodeBase64
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A whole cast, from a pretend provider to a pretend television. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class CastManagerTest {
    private val clip = javaClass.classLoader!!.getResourceAsStream("cast/sample.ts")!!.use { it.readBytes() }

    /** How the provider answers for everything but pieces; null as ever. */
    @Volatile private var trouble: Response? = null

    /** How many clips it sends on one connection to a channel in a single stream. */
    @Volatile private var clips = Int.MAX_VALUE

    private val provider = FakeHttpServer { request ->
        trouble ?: when {
            request.path == "/news.m3u8" -> Response(
                200, "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:7\n#EXTINF:4.0,\nseg7.ts\n", "application/x-mpegURL",
            )
            request.path == "/film.mp4" -> Response(200, "a film", "video/mp4")
            else -> Response(
                headers = mapOf("Content-Type" to "video/mp2t"),
                stream = { out ->
                    for (i in 0 until clips) {
                        out.write(clip)
                        out.flush()
                        Thread.sleep(100)
                    }
                },
            )
        }
    }

    private val television = FakeReceiver().apply { runs = true }
    private val device = CastDevice("Test TV", "127.0.0.1", television.server.localPort)
    private val http = OkHttpClient()
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)

    /** How many times the television has been knocked at, and how many of those it sleeps through. */
    private val knocks = AtomicInteger()
    @Volatile private var asleepFor = 0
    private val manager = CastManager(
        ApplicationProvider.getApplicationContext(),
        http,
        scope,
        newClient = {
            CastClient(
                it,
                openSocket = { d -> if (knocks.incrementAndGet() <= asleepFor) throw ConnectException("asleep") else Socket(d.host, d.port) },
                heartbeatMillis = 100,
                pollMillis = 100,
            )
        },
        stuckMillis = 1_500,
        stillMillis = 500,
        confirmMillis = 100,
    )

    /** Everything the screens were told, in order. */
    private val told = CopyOnWriteArrayList<CastState>()

    init {
        scope.launch { manager.state.collect { told += it } }
    }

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
        provider.close()
    }

    private fun until(what: String, seconds: Int = 10, holds: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1_000L
        while (!holds()) {
            assertWithMessage("Never: $what (${manager.state.value})").that(System.currentTimeMillis()).isLessThan(deadline)
            Thread.sleep(20)
        }
    }

    private fun cast(path: String, live: Boolean = true, served: ServedStream? = null) {
        runBlocking { withContext(main) { manager.cast(device, CastRequest(provider.url + path, "News", "OpenTVTest/1", live, served = served)) } }
        until("on the television") { player() == CastPlayerState.PLAYING }
        told.clear()
    }

    private fun player() = (manager.state.value as? CastState.Casting)?.status?.playerState
    private fun asked(path: String) = provider.requests.count { it.path == path }

    /** What the television gets when it asks for the last thing it was given. */
    private fun fetch(): String = http.newCall(Request.Builder().url(television.loads().last()).build()).execute().use { it.body!!.string() }

    @Test
    fun `a channel that the television gave up on is put back`() {
        cast("/news.m3u8")
        assertThat(television.loads()).hasSize(1)
        trouble = Response(503)
        television.say("IDLE", "ERROR")
        until("said to be loading") { player() == CastPlayerState.BUFFERING }
        until("asked for again, in vain") { asked("/news.m3u8") >= 2 }
        trouble = null
        until("back") { television.loads().size == 2 && player() == CastPlayerState.PLAYING }
        assertThat(fetch()).contains("#EXT-X-MEDIA-SEQUENCE:7")
        assertThat(told.all { it is CastState.Casting }).isTrue()
    }

    @Test
    fun `a channel whose list says that it is over is asked for again too`() {
        cast("/news.m3u8")
        television.say("IDLE", "FINISHED")
        until("back") { television.loads().size == 2 && player() == CastPlayerState.PLAYING }
        assertThat(told.all { it is CastState.Casting }).isTrue()
    }

    @Test
    fun `a television that stands still while the channel comes in is given it again`() {
        cast("/live/1.ts")
        television.say("BUFFERING")
        until("back") { television.loads().size == 2 && player() == CastPlayerState.PLAYING }
        assertThat(fetch()).contains("#EXTINF")
        assertThat(told.all { it is CastState.Casting }).isTrue()
    }

    /** As a real one does: having begun to play, it says that it plays whether or not anything moves. */
    @Test
    fun `a television that says it plays while its picture stands still isn't believed`() {
        cast("/live/1.ts")
        television.runs = false
        until("said to be loading") { player() == CastPlayerState.BUFFERING }
        assertThat(television.loads()).hasSize(1)
        television.runs = true
        until("said to play again") { player() == CastPlayerState.PLAYING }
        assertThat(television.loads()).hasSize(1)
        television.runs = false
        until("given the channel again") { television.loads().size == 2 }
        television.runs = true
        until("back") { player() == CastPlayerState.PLAYING }
        assertThat(told.all { it is CastState.Casting }).isTrue()
    }

    @Test
    fun `a paused channel stands still for a reason`() {
        cast("/live/1.ts")
        runBlocking { withContext(main) { manager.togglePause() } }
        until("paused") { player() == CastPlayerState.PAUSED }
        Thread.sleep(2_500)
        assertThat(player()).isEqualTo(CastPlayerState.PAUSED)
        runBlocking { withContext(main) { manager.togglePause() } }
        until("playing") { player() == CastPlayerState.PLAYING }
        assertThat(television.loads()).hasSize(1)
    }

    /** The line to the television is kept for the next channel. The buttons need it as much as before. */
    @Test
    fun `after a change of channel the buttons still reach the television`() {
        cast("/live/1.ts")
        cast("/live/2.ts")
        assertThat(knocks.get()).isEqualTo(1)
        assertThat(television.loads()).hasSize(2)
        runBlocking { withContext(main) { manager.togglePause() } }
        until("paused") { player() == CastPlayerState.PAUSED }
        runBlocking { withContext(main) { manager.togglePause() } }
        until("playing") { player() == CastPlayerState.PLAYING }
        runBlocking { withContext(main) { manager.stop() } }
        until("told to stop") { television.last("STOP").first.namespace == CastMessage.NS_RECEIVER }
        until("left in peace") {
            val heard = television.received.size
            Thread.sleep(400)
            television.received.size == heard
        }
    }

    /** After a long pause, what it would go on with isn't kept any more. */
    @Test
    fun `a television left too far behind is given the channel again`() {
        cast("/live/1.ts")
        val first = television.loads().single()
        until("the first piece gone") {
            http.newCall(Request.Builder().url(first.replace("live.m3u8", "seg0.ts")).build()).execute().use { it.code } == 404
        }
        until("back") { television.loads().size == 2 && player() == CastPlayerState.PLAYING }
        assertThat(told.all { it is CastState.Casting }).isTrue()
    }

    @Test
    fun `one that is paused is only given it when it is to play on`() {
        cast("/live/1.ts")
        val first = television.loads().single()
        fun piece(n: Int) = http.newCall(Request.Builder().url(first.replace("live.m3u8", "seg$n.ts")).build()).execute().use { it.code }
        runBlocking { withContext(main) { manager.togglePause() } }
        until("paused") { player() == CastPlayerState.PAUSED }
        until("the first piece gone") { piece(0) == 404 }
        Thread.sleep(1_000)
        assertThat(television.loads()).hasSize(1)
        runBlocking { withContext(main) { manager.togglePause() } }
        until("back") { television.loads().size == 2 && player() == CastPlayerState.PLAYING }
    }

    /** A portal: each link opens once, and there is a new one for the asking. */
    private inner class Portal : ServedStream {
        val given = CopyOnWriteArrayList<Boolean>()
        @Volatile var refusal: String? = null
        override val singleUse get() = true
        override suspend fun open(converted: Boolean, afresh: Boolean): ServedStream.Opened {
            refusal?.let { throw IOException(it) }
            given += afresh
            return ServedStream.Opened("${provider.url}/link${given.size}.ts")
        }
    }

    @Test
    fun `a portal's channel goes on with a new link, and the television notices nothing`() {
        val portal = Portal()
        clips = 1
        cast("portal:7", served = portal)
        until("a third link") { asked("/link3.ts") == 1 }
        assertThat(portal.given.take(3)).containsExactly(false, true, true).inOrder()
        assertThat((1..portal.given.size).map { asked("/link$it.ts") }.max()).isEqualTo(1)
        assertThat(television.loads()).hasSize(1)
        until("only the newest in use") { StreamsInUse.urls.value == setOf("${provider.url}/link${portal.given.size}.ts") }
        assertThat(fetch()).contains("#EXTINF")
        assertThat(told.all { it is CastState.Casting }).isTrue()
    }

    @Test
    fun `a portal that refuses at first says why`() {
        val portal = Portal().apply { refusal = "This account doesn't include this channel." }
        runBlocking { withContext(main) { manager.cast(device, CastRequest("portal:7", "News", "OpenTVTest/1", live = true, served = portal)) } }
        until("given up") { manager.state.value is CastState.Failed }
        val failed = manager.state.value as CastState.Failed
        assertThat(failed.reason).isEqualTo(CastState.Reason.PROVIDER)
        assertThat(failed.message).isEqualTo("This account doesn't include this channel.")
    }

    @Test
    fun `a television that won't have the channel any more is believed the third time`() {
        cast("/news.m3u8")
        television.acceptsMedia = false
        television.say("IDLE", "ERROR")
        until("given up", seconds = 20) { manager.state.value is CastState.Failed }
        assertThat((manager.state.value as CastState.Failed).reason).isEqualTo(CastState.Reason.NOT_PLAYABLE)
        assertThat(television.loads()).hasSize(4)
    }

    @Test
    fun `a television that sleeps through the first knock is knocked at again`() {
        asleepFor = 1
        cast("/news.m3u8")
        assertThat(knocks.get()).isEqualTo(2)
        assertThat(television.loads()).hasSize(1)
    }

    @Test
    fun `a television that answers and hangs up is not asked a second time`() {
        val silent = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val caller = scope.async(Dispatchers.IO) { silent.accept() }
        runBlocking {
            withContext(main) {
                val request = CastRequest("${provider.url}/news.m3u8", "News", "OpenTVTest/1", live = true)
                manager.cast(CastDevice("Silent TV", "127.0.0.1", silent.localPort), request)
            }
            caller.await().close()
        }
        until("given up") { manager.state.value is CastState.Failed }
        assertThat(knocks.get()).isEqualTo(1)
        silent.close()
    }

    @Test
    fun `a television that never answers is out of reach`() {
        asleepFor = Int.MAX_VALUE
        runBlocking { withContext(main) { manager.cast(device, CastRequest("${provider.url}/news.m3u8", "News", "OpenTVTest/1", live = true)) } }
        until("given up") { manager.state.value is CastState.Failed }
        assertThat((manager.state.value as CastState.Failed).reason).isEqualTo(CastState.Reason.UNREACHABLE)
        assertThat(knocks.get()).isEqualTo(2)
    }

    @Test
    fun `a television switched off while the channel is waited for is not waited for`() {
        cast("/news.m3u8")
        trouble = Response(503)
        television.say("IDLE", "ERROR")
        // From here on it is left alone for two seconds, then for five.
        until("asked for again, in vain") { asked("/news.m3u8") >= 3 }
        television.close()
        until("noticed", seconds = 2) { manager.state.value is CastState.Failed }
        assertThat((manager.state.value as CastState.Failed).reason).isEqualTo(CastState.Reason.LOST)
    }

    /** Whoever asks a television what it is playing is told the address, and a provider's has the login in it. */
    @Test
    fun `the television is never given the provider's address`() {
        cast("/film.mp4", live = false)
        assertThat(fetch()).isEqualTo("a film")
        cast("/news.m3u8")
        val list = fetch()
        assertThat(list).contains("#EXTM3U")
        val given = television.loads() + list.lines().filter { it.startsWith("http") }
        assertThat(given.size).isAtLeast(3)
        val provider = provider.url.removePrefix("http://")
        for (address in given) {
            assertThat(address).doesNotContain(provider)
            assertThat(address.substringAfter("u=").decodeBase64()?.utf8().orEmpty()).doesNotContain(provider)
        }
    }

    @Test
    fun `a film is not started again, whether it failed or is over`() {
        cast("/film.mp4", live = false)
        television.say("IDLE", "ERROR")
        until("given up") { manager.state.value is CastState.Failed }
        assertThat((manager.state.value as CastState.Failed).reason).isEqualTo(CastState.Reason.NOT_PLAYABLE)
        assertThat(television.loads()).hasSize(1)
    }

    @Test
    fun `a file in the list of channels has an end`() {
        cast("/film.mp4")
        television.say("IDLE", "FINISHED")
        until("over") { manager.state.value == CastState.Idle }
        assertThat(television.loads()).hasSize(1)
    }

    @Test
    fun `stopping while the provider hasn't answered doesn't wait for it`() {
        trouble = Response(stream = { Thread.sleep(30_000) }, headers = mapOf("Content-Type" to "video/mp2t"))
        runBlocking { withContext(main) { manager.cast(device, CastRequest("${provider.url}/live/1.ts", "News", "OpenTVTest/1", live = true)) } }
        until("asked") { asked("/live/1.ts") == 1 }
        runBlocking { withContext(main) { manager.stop() } }
        trouble = null
        val began = System.nanoTime()
        // One television takes one connection here, so it is enough that the next channel is asked for.
        runBlocking { withContext(main) { manager.cast(device, CastRequest("${provider.url}/news.m3u8", "News", "OpenTVTest/1", live = true)) } }
        until("the next one asked for", seconds = 5) { asked("/news.m3u8") == 1 }
        assertThat((System.nanoTime() - began) / 1_000_000).isLessThan(4_000)
    }
}
