/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import androidx.compose.ui.focus.FocusRequester
import app.opentv.ui.channels.GuideEntryFocus
import app.opentv.ui.channels.GuideEntryPolicy
import app.opentv.ui.channels.GuideEntryPolicy.Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideEntryPolicyTest {
    private val all: (Int) -> Boolean = { true }

    @Test
    fun highlightedRowOnScreenIsTheWayIn() {
        val rows = listOf(Row(10, "a", true), Row(11, "b", true), Row(12, "c", true))

        assertEquals(12, GuideEntryPolicy.target(rows, "c", all))
    }

    @Test
    fun highlightedRowCutOffAtTheTopStillCounts() {
        val rows = listOf(Row(10, "a", topVisible = false), Row(11, "b", true))

        assertEquals(10, GuideEntryPolicy.target(rows, "a", all))
    }

    @Test
    fun highlightedRowOffScreenFallsBackToFirstFullRow() {
        val rows = listOf(Row(10, "a", topVisible = false), Row(11, "b", true), Row(12, "c", true))

        assertEquals(11, GuideEntryPolicy.target(rows, "far-away", all))
        assertEquals(11, GuideEntryPolicy.target(rows, null, all))
    }

    @Test
    fun onlyPartRowsShowingTakesTheFirstOfThem() {
        val rows = listOf(Row(4, "a", topVisible = false))

        assertEquals(4, GuideEntryPolicy.target(rows, null, all))
    }

    @Test
    fun rowsWithoutAnAttachedRequesterAreSkipped() {
        val rows = listOf(Row(0, "a", true), Row(1, "b", true), Row(2, "c", true))

        assertEquals(1, GuideEntryPolicy.target(rows, "c", canFocus = { it == 1 }))
    }

    @Test
    fun nothingOnScreenLeavesThePressToCompose() {
        assertNull(GuideEntryPolicy.target(emptyList(), "a", all))
        assertNull(GuideEntryPolicy.target(listOf(Row(0, "a", true)), "a", canFocus = { false }))
    }

    @Test
    fun entryFocusIsDefaultUntilAListConnects() {
        val entry = GuideEntryFocus()

        assertSame(FocusRequester.Default, entry.target())
    }

    @Test
    fun entryFocusHandsOutTheChosenRowsRequester() {
        val entry = GuideEntryFocus()
        val third = entry.requester(2)
        val picker: () -> Int? = { 2 }
        entry.connect(picker)

        assertSame(third, entry.target())
        assertSame(third, entry.requester(2))

        entry.disconnect(picker)
        assertSame(FocusRequester.Default, entry.target())
    }

    @Test
    fun disconnectOfAStaleListKeepsTheNewOne() {
        val entry = GuideEntryFocus()
        val old: () -> Int? = { 0 }
        val new: () -> Int? = { 1 }
        val second = entry.requester(1)
        entry.connect(old)
        entry.connect(new)

        entry.disconnect(old)

        assertSame(second, entry.target())
    }

    @Test
    fun anIndexStaysHeldWhileAnyRowHoldsIt() {
        val entry = GuideEntryFocus()
        // Rows shifting: the incoming row takes index 3 before the outgoing one lets it go.
        entry.hold(3)
        entry.hold(3)
        entry.release(3)
        assertTrue(entry.isHeld(3))

        entry.release(3)
        assertFalse(entry.isHeld(3))
    }
}
