/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.repo.coalescedReads
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CoalescedReadsTest {
    @Test
    fun `write bursts execute one trailing query with the final data`() = runTest {
        val changes = MutableSharedFlow<Unit>()
        var latest = 0
        var reads = 0
        val values = mutableListOf<Int>()
        val watching = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            changes.onStart { emit(Unit) }.coalescedReads {
                reads++
                latest
            }.collect { values += it }
        }
        assertThat(values).containsExactly(0)
        repeat(1_000) {
            latest++
            changes.emit(Unit)
        }
        assertThat(reads).isEqualTo(1)
        advanceTimeBy(500)
        runCurrent()
        assertThat(reads).isEqualTo(2)
        assertThat(values).containsExactly(0, 1_000).inOrder()
        watching.cancelAndJoin()
    }

    @Test
    fun `unchanged query results do not rebuild consumers`() = runTest {
        val changes = MutableSharedFlow<Unit>()
        val values = mutableListOf<Int>()
        val watching = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            changes.onStart { emit(Unit) }.coalescedReads { 1 }.collect { values += it }
        }
        changes.emit(Unit)
        advanceTimeBy(500)
        runCurrent()
        assertThat(values).containsExactly(1)
        watching.cancelAndJoin()
    }

    @Test
    fun `changing the requested page reads immediately and cancels the old pending read`() = runTest {
        val changes = MutableSharedFlow<Unit>()
        var latest = 1
        val values = mutableListOf<Int>()
        fun watch() = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            changes.onStart { emit(Unit) }.coalescedReads { latest }.collect { values += it }
        }
        val first = watch()
        latest = 2
        changes.emit(Unit)
        first.cancelAndJoin()
        val second = watch()
        assertThat(values).containsExactly(1, 2).inOrder()
        advanceTimeBy(1_000)
        runCurrent()
        assertThat(values).containsExactly(1, 2).inOrder()
        second.cancelAndJoin()
    }
}
