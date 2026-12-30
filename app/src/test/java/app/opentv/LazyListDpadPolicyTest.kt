/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.ui.LazyListDpadPolicy
import app.opentv.ui.LazyListDpadPolicy.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LazyListDpadPolicyTest {
    private val all: (Int) -> Boolean = { true }

    @Test
    fun nextFocusableSkipsHeadersAndStopsAtEitherEnd() {
        // 0 = header, 4 = spacer: neither takes focus.
        val canFocus: (Int) -> Boolean = { it != 0 && it != 4 }

        assertEquals(5, LazyListDpadPolicy.nextFocusable(3, 1, 10, canFocus))
        assertEquals(3, LazyListDpadPolicy.nextFocusable(5, -1, 10, canFocus))
        assertNull(LazyListDpadPolicy.nextFocusable(1, -1, 10, canFocus))
        assertNull(LazyListDpadPolicy.nextFocusable(9, 1, 10, canFocus))
    }

    @Test
    fun nextFocusableNeverWalksALongRunOfUnfocusableItems() {
        assertNull(LazyListDpadPolicy.nextFocusable(0, 1, 5_000) { it == 4_999 })
    }

    @Test
    fun ownedStepFocusesAComposedNeighbourDirectly() {
        assertEquals(Step.Focus(11), LazyListDpadPolicy.owned(10, 1, 400, { it in 2..14 }, all))
        assertEquals(Step.Focus(9), LazyListDpadPolicy.owned(10, -1, 400, { it in 2..14 }, all))
    }

    @Test
    fun ownedStepRevealsANeighbourThatIsNotComposed() {
        // Focus on the last composed entry, or kept composed far from the viewport.
        assertEquals(Step.Reveal(15), LazyListDpadPolicy.owned(14, 1, 400, { it in 2..14 }, all))
        assertEquals(Step.Reveal(350), LazyListDpadPolicy.owned(349, 1, 400, { it in 46..54 || it == 349 }, all))
    }

    @Test
    fun ownedStepIsClosedAtBothEnds() {
        assertEquals(Step.Stop, LazyListDpadPolicy.owned(399, 1, 400, { true }, all))
        assertEquals(Step.Stop, LazyListDpadPolicy.owned(0, -1, 400, { true }, all))
    }

    @Test
    fun ownedStepLeavesKeysAloneWhenNoItemHasFocus() {
        assertEquals(Step.PassThrough, LazyListDpadPolicy.owned(-1, 1, 400, { true }, all))
    }

    @Test
    fun boundedStepLetsComposeMoveWithinOrJustBeyondTheScreen() {
        assertEquals(Step.PassThrough, LazyListDpadPolicy.bounded(10, 1, 6_000, 5..12))
        assertEquals(Step.PassThrough, LazyListDpadPolicy.bounded(12, 1, 6_000, 5..12))
        assertEquals(Step.PassThrough, LazyListDpadPolicy.bounded(5, -1, 6_000, 5..12))
    }

    @Test
    fun boundedStepRevealsFirstWhenFocusIsOffScreen() {
        assertEquals(Step.Reveal(3_001), LazyListDpadPolicy.bounded(3_000, 1, 6_000, 5..12))
        assertEquals(Step.Reveal(2_999), LazyListDpadPolicy.bounded(3_000, -1, 6_000, 5..12))
        assertEquals(Step.Reveal(1), LazyListDpadPolicy.bounded(0, 1, 6_000, IntRange.EMPTY))
    }

    @Test
    fun boundedStepLeavesTheEndsToTheRowBoundary() {
        assertEquals(Step.PassThrough, LazyListDpadPolicy.bounded(5_999, 1, 6_000, 5_990..5_999))
        assertEquals(Step.PassThrough, LazyListDpadPolicy.bounded(0, -1, 6_000, 0..7))
        assertEquals(Step.PassThrough, LazyListDpadPolicy.bounded(-1, 1, 6_000, 0..7))
    }

    @Test
    fun pageStepsByWholeRowsAndClampsAtTheEnds() {
        assertEquals(15, LazyListDpadPolicy.page(9, 1, 6, 1000, all))
        assertEquals(9, LazyListDpadPolicy.page(15, -1, 6, 1000, all))
        assertEquals(0, LazyListDpadPolicy.page(2, -1, 6, 1000, all))
        assertEquals(999, LazyListDpadPolicy.page(998, 1, 6, 1000, all))
        assertEquals(10, LazyListDpadPolicy.page(9, 1, 0, 1000, all))
    }

    @Test
    fun pageSkipsHeadersAndTheNextArrowStartsAtTheNewItem() {
        val rail: (Int) -> Boolean = { it != 0 && it != 4 }
        val target = LazyListDpadPolicy.page(1, 1, 3, 20, rail)
        assertEquals(5, target)
        assertEquals(Step.Focus(6), LazyListDpadPolicy.owned(target, 1, 20, all, rail))
        assertEquals(1, LazyListDpadPolicy.page(target, -1, 6, 20, rail))
    }
}
