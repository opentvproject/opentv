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
import androidx.test.core.app.ApplicationProvider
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
    private val second = FakeHttpServer { Response(404, "") }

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
    }

    /** The channel at each of the [servers]. The next one is used once [gone] says so, which takes [asking] milliseconds. */
    private class Channel(private val servers: List<FakeHttpServer>, private val gone: Boolean = true, private val asking: Long = 0) : ServedStream {
        private var at = 0
        var questions = 0
            private set

        override val elsewhere get() = true

        override suspend fun open(converted: Boolean, afresh: Boolean): ServedStream.Opened {
            if (afresh) moved()
            return ServedStream.Opened("${servers[at].url}/live/1.ts")
        }

        override suspend fun moved(): Boolean {
            questions++
            delay(asking)
            if (!gone || at == servers.lastIndex) return false
            at++
            return true
        }
    }

    private fun play(channel: ServedStream) = player.play(
        PlayerController.Request("${first.url}/live/1.ts", title = "Harbour News", userAgent = "Test", served = channel), debounce = false,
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
