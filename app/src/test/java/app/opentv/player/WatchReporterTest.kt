/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import app.opentv.player.WatchEvent.Kind
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class WatchReporterTest {
    private val heard = CopyOnWriteArrayList<WatchEvent>()
    private val kinds get() = heard.map { it.kind }

    /** Without runTest, which fails as well for what an earlier test has left running in the background. */
    private fun test(vararg listeners: WatchListener = arrayOf(WatchListener { heard += it }), body: suspend TestScope.(WatchReporter) -> Unit) =
        runBlocking<Unit> {
            with(TestScope(UnconfinedTestDispatcher())) {
                body(WatchReporter(backgroundScope, listeners.toList()))
                backgroundScope.cancel()
            }
        }

    @Test
    fun `an ordinary viewing`() = test {
        val viewing = it.viewing("ep:7", 3)
        viewing.update(playing = false, 0, 1000, nowMillis = 0)
        assertThat(kinds).isEmpty()

        for (second in 0..25) viewing.update(playing = true, second * 1000L, 90_000, nowMillis = second * 1000L)
        viewing.update(playing = false, 26_000, 90_000, nowMillis = 26_000)
        viewing.update(playing = false, 26_000, 90_000, nowMillis = 60_000)
        viewing.update(playing = true, 26_000, 90_000, nowMillis = 61_000)
        viewing.stop(27_000, 90_000)
        viewing.stop(0, 0)

        assertThat(kinds).containsExactly(
            Kind.START, Kind.PROGRESS, Kind.PROGRESS, Kind.PAUSE, Kind.RESUME, Kind.STOP,
        ).inOrder()
        assertThat(heard.map { e -> e.positionMillis }).containsExactly(0L, 10_000L, 20_000L, 26_000L, 26_000L, 27_000L).inOrder()
        assertThat(heard.map { e -> e.sessionId }.toSet()).hasSize(1)
        assertThat(heard.all { e -> e.mediaKey == "ep:7" && e.profileId == 3L && e.durationMillis == 90_000L }).isTrue()
    }

    @Test
    fun `starting again after a stop is another viewing`() = test {
        val viewing = it.viewing("movie:1", 1)
        viewing.goesBy("the server's own")
        viewing.update(true, 0, 1000, 0)
        viewing.stop(500, 1000)
        viewing.update(true, 500, 1000, 1)
        viewing.stop(900, 1000)
        assertThat(kinds).containsExactly(Kind.START, Kind.STOP, Kind.START, Kind.STOP).inOrder()
        assertThat(heard[0].sessionId).isEqualTo("the server's own")
        assertThat(heard[1].sessionId).isEqualTo("the server's own")
        assertThat(heard[2].sessionId).isNotEqualTo("the server's own")
        assertThat(heard[3].sessionId).isEqualTo(heard[2].sessionId)
    }

    @Test
    fun `a title the server begins to convert half-way is another viewing to it`() = test {
        val viewing = it.viewing("movie:1", 1)
        viewing.goesBy(null)
        viewing.update(true, 1_000, 90_000, 0)
        viewing.goesBy(null)
        viewing.goesBy("conversion-1")
        viewing.update(true, 2_000, 90_000, 1)
        viewing.goesBy("conversion-1")
        viewing.update(true, 3_000, 90_000, 2)
        viewing.stop(4_000, 90_000)
        assertThat(kinds).containsExactly(Kind.START, Kind.STOP, Kind.START, Kind.STOP).inOrder()
        assertThat(heard.map { e -> e.positionMillis }).containsExactly(1_000L, 1_000L, 2_000L, 4_000L).inOrder()
        assertThat(heard[1].sessionId).isEqualTo(heard[0].sessionId)
        assertThat(heard.drop(2).map { e -> e.sessionId }).containsExactly("conversion-1", "conversion-1")
    }

    @Test
    fun `a player that was stopped first doesn't take the viewer back to the start`() = test {
        val viewing = it.viewing("movie:1", 1)
        viewing.update(true, 40_000, 90_000, 0)
        viewing.update(true, 45_000, 90_000, 5_000)
        viewing.stop(0, -9_223_372_036_854_775_807)
        assertThat(heard.last().positionMillis).isEqualTo(45_000)
        assertThat(heard.last().durationMillis).isEqualTo(90_000)
    }

    @Test
    fun `leaving before it has started says nothing`() = test {
        it.viewing("movie:1", 1).stop(0, 0)
        assertThat(kinds).isEmpty()
    }

    @Test
    fun `a listener that fails or hangs is no trouble to the others`() {
        val never = CompletableDeferred<Unit>()
        test(WatchListener { never.await() }, WatchListener { throw IOException("no network") }, WatchListener { heard += it }) {
            val viewing = it.viewing("movie:1", 1)
            viewing.update(true, 0, 1000, 0)
            viewing.stop(900, 1000)
            assertThat(kinds).containsExactly(Kind.START, Kind.STOP).inOrder()
        }
    }

    @Test
    fun `a slow listener is spared the old news, but never a start or a stop`() {
        val first = CompletableDeferred<Unit>()
        test(WatchListener { event -> if (event.kind == Kind.START) first.await(); heard += event }) {
            val viewing = it.viewing("movie:1", 1)
            for (n in 0..5) viewing.update(true, n * 10_000L, 90_000, n * 10_000L)
            viewing.stop(55_000, 90_000)
            first.complete(Unit)
            testScheduler.runCurrent()
            assertThat(kinds).containsExactly(Kind.START, Kind.STOP).inOrder()
        }
    }

    @Test
    fun `marks made by hand`() = test {
        it.marked("ep:9", 2, watched = true)
        it.marked("ep:9", 2, watched = false)
        assertThat(kinds).containsExactly(Kind.MARKED_WATCHED, Kind.MARKED_UNWATCHED).inOrder()
    }
}
