/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.repo.CoalescingRunner
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.Collections

/**
 * Re-fetching after a category is switched back on. Several switches in a row must not start
 * several full downloads at once, and none of the switched-on sources may be dropped.
 */
class CoalescingRunnerTest {

    @Test
    fun `ids submitted while a batch runs wait and then run together as one batch`() = runBlocking<Unit> {
        val batches = Collections.synchronizedList(mutableListOf<Set<Int>>())
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        var running = 0
        var mostAtOnce = 0
        val runner = CoalescingRunner<Int> { ids ->
            synchronized(batches) { running++; mostAtOnce = maxOf(mostAtOnce, running) }
            batches += ids
            if (batches.size == 1) {
                firstStarted.complete(Unit)
                releaseFirst.await()
            }
            synchronized(batches) { running-- }
        }

        val first = launch(Dispatchers.Default) { runner.submit(listOf(1)) }
        withTimeout(5_000) { firstStarted.await() }

        // These arrive mid-download: they return at once instead of starting a second download.
        withTimeout(5_000) {
            runner.submit(listOf(2))
            runner.submit(listOf(3, 2))
        }
        assertThat(batches).containsExactly(setOf(1))

        releaseFirst.complete(Unit)
        withTimeout(5_000) { first.join() }

        assertThat(batches).containsExactly(setOf(1), setOf(2, 3)).inOrder()
        assertThat(mostAtOnce).isEqualTo(1)
    }

    @Test
    fun `a submit with nothing running runs straight away`() = runBlocking<Unit> {
        val batches = mutableListOf<Set<String>>()
        val runner = CoalescingRunner<String> { batches += it }

        runner.submit(listOf("a"))
        runner.submit(emptyList())
        runner.submit(listOf("b"))

        assertThat(batches).containsExactly(setOf("a"), setOf("b")).inOrder()
    }
}
