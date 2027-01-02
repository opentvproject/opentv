/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.app.Application
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MimeTypes
import androidx.test.core.app.ApplicationProvider
import app.opentv.radio.FakeStation
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A channel that is to be had from more than one server, when the one it comes from is gone (#303). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PlayerElsewhereTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val player = PlayerController(context, scope, OkHttpClient(), sound = null)
    private val states = CopyOnWriteArrayList<PlayerController.State>()

    private val closed = CountDownLatch(1)
    private var answer: () -> Response = { Response(404, "") }
    private val first = FakeHttpServer { answer() }
    private var secondAnswer: () -> Response = { Response(404, "") }
    private val second = FakeHttpServer { secondAnswer() }

    /** One that plays. */
    private val station = FakeStation()

    init {
        scope.launch { player.state.collect { states += it } }
    }

    @After
    fun tearDown() {
        closed.countDown()
        player.release()
        scope.cancel()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        first.close()
        second.close()
        station.close()
    }

    /** The channel at each of its [addresses]. The next one is used once [gone] says so, which takes [asking] milliseconds. */
    private class Channel(
        servers: List<FakeHttpServer>, private val gone: Boolean = true, private val asking: Long = 0,
        private val addresses: List<String> = servers.map { "${it.url}/live/1.ts" },
    ) : ServedStream {
        private var at = 0
        var questions = 0
            private set

        override val elsewhere get() = true

        override suspend fun open(converted: Boolean, afresh: Boolean): ServedStream.Opened {
            if (afresh) moved()
            return ServedStream.Opened(addresses[at])
        }

        override suspend fun moved(): Boolean {
            questions++
            delay(asking)
            if (!gone || at == addresses.lastIndex) return false
            at++
            return true
        }
    }

    private fun play(channel: ServedStream, address: String = "${first.url}/live/1.ts", isLive: Boolean = true) = player.play(
        PlayerController.Request(address, title = "Harbour News", userAgent = "Test", isLive = isLive, served = channel), debounce = false,
    )

    /** How many milliseconds it takes on the device's clock. */
    private fun until(what: String, there: () -> Boolean): Long {
        val began = SystemClock.uptimeMillis()
        val deadline = System.currentTimeMillis() + 120_000
        while (!there()) {
            check(System.currentTimeMillis() < deadline) { "Waited in vain for $what. It has been $states" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(5)
        }
        return SystemClock.uptimeMillis() - began
    }

    private fun errors() = states.filterIsInstance<PlayerController.State.Error>()

    @Test
    fun `a server that says nothing is given a few seconds`() {
        answer = { closed.await(); Response(503, "") }
        play(Channel(listOf(first, second)))
        val waited = until("the second server") { second.requests.isNotEmpty() }
        assertThat(waited).isAtLeast(3_900)
        assertThat(waited).isLessThan(6_000)
        assertThat(errors()).isEmpty()
    }

    @Test
    fun `one that turns the channel down isn't waited for`() {
        answer = { Response(503, "") }
        play(Channel(listOf(first, second)))
        assertThat(until("the second server") { second.requests.isNotEmpty() }).isLessThan(1_500)
        assertThat(errors()).isEmpty()
    }

    /** The channel is asked for again every other second or so. */
    @Test
    fun `what fails meanwhile doesn't put the answer off`() {
        answer = { Response(503, "") }
        // What fails there is a question of its own.
        secondAnswer = { closed.await(); Response(503, "") }
        val channel = Channel(listOf(first, second), asking = 6_000)
        play(channel)
        assertThat(until("the second server") { second.requests.isNotEmpty() }).isLessThan(8_000)
        assertThat(first.requests.size).isAtLeast(2)
        assertThat(channel.questions).isEqualTo(1)
    }

    @Test
    fun `as long as the server is there, the channel is waited for`() {
        answer = { closed.await(); Response(503, "") }
        val channel = Channel(listOf(first, second), gone = false)
        play(channel)
        until("a third look") { channel.questions >= 3 }
        assertThat(errors()).isEmpty()
        assertThat(first.requests).hasSize(1)
        assertThat(second.requests).isEmpty()
    }

    /** The name of a server that is no more often leads to somebody's page. */
    @Test
    fun `nobody reads of an error that only the first server has`() {
        answer = { Response(200, "<html>This domain is for sale</html>", "text/html") }
        play(Channel(listOf(first, second)))
        until("the second server") { second.requests.isNotEmpty() }
        assertThat(errors()).isEmpty()
    }

    /** What comes from the first is tried as another kind of stream as well, before the others have answered. */
    @Test
    fun `the second server's stream is taken for what it is`() {
        FakeStation.addDecoder()
        answer = { Response(200, "<html>This domain is for sale</html>", "text/html") }
        play(Channel(emptyList(), asking = 500, addresses = listOf("${first.url}/live/1.ts", "${station.url}/live/1.ts")))
        until("the channel from the second server") { player.hasPlayed }
        assertThat(station.paths).containsExactly("/live/1.ts")
        assertThat(errors()).isEmpty()
    }

    @Test
    fun `and so is its playlist`() {
        answer = { Response(200, "<html>This domain is for sale</html>", "text/html") }
        val addresses = listOf(first, second).map { "${it.url}/live/1.m3u8" }
        play(Channel(emptyList(), asking = 500, addresses = addresses), addresses.first())
        until("the second server") { second.requests.isNotEmpty() }
        assertThat(player.player.currentMediaItem?.localConfiguration?.mimeType).isEqualTo(MimeTypes.APPLICATION_M3U8)
    }

    /** Its server is gone in the middle of it, and somebody's page is there by the time it is opened once more. */
    @Test
    fun `a film that has been on goes on from the second server`() {
        FakeStation.addDecoder()
        answer = {
            // Much longer than that by its own account.
            if (first.requests.size == 1) Response(200, silence(seconds = 12), mapOf("Content-Length" to "1600000"), stream = {})
            else if ("range" in first.requests.last().headers) Response(404, "")
            else Response(200, "<html>This domain is for sale</html>", "text/html")
        }
        play(Channel(emptyList(), asking = 5_000, addresses = listOf("${first.url}/movie/1.mp4", "${station.url}/movie/1.mp4")), isLive = false)
        until("the film") { player.hasPlayed }
        until("the film from the second server") { station.paths.isNotEmpty() && player.state.value is PlayerController.State.Playing }
        assertThat(errors()).isEmpty()
    }

    /** MP3 with 48 kHz and 128 kbit/s: 384 bytes for 24 milliseconds. */
    private fun silence(seconds: Int) = ByteArray(seconds * 16_000).also { sound ->
        for (at in 0 until sound.size - 3 step 384) byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x94.toByte(), 0x00).copyInto(sound, at)
    }

    @Test
    fun `an error that they all have is shown`() {
        answer = { Response(200, "<html>Nothing here</html>", "text/html") }
        val channel = Channel(listOf(first))
        play(channel)
        until("the error") { errors().isNotEmpty() }
        assertThat(channel.questions).isAtLeast(1)
        assertThat(player.state.value).isInstanceOf(PlayerController.State.Error::class.java)
    }

    @Test
    fun `changing the channel ends the search`() {
        answer = { closed.await(); Response(503, "") }
        val left = Channel(listOf(first, second))
        play(left)
        until("the first server") { first.requests.isNotEmpty() }
        player.stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
        assertThat(left.questions).isEqualTo(0)
        assertThat(second.requests).isEmpty()
    }
}
