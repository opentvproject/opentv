/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.ui.channels.GuideLoadWindow
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Which guide rows get programmes (0.15.2): a short list loads whole, a long one loads the rows on
 * screen plus a margin, and the amount loaded never grows with the provider.
 */
class GuideLoadWindowTest {

    @Test
    fun `a category-sized list loads every row, wherever it is scrolled`() {
        val load = GuideLoadWindow.load(firstVisible = 300, lastVisible = 310, size = 400)
        assertThat(load.range).isEqualTo(0 until 400)
        assertThat(load.pinned).isEqualTo(-1)
    }

    @Test
    fun `an empty list loads nothing`() {
        assertThat(GuideLoadWindow.load(0, 0, 0).indices()).isEmpty()
    }

    @Test
    fun `a long list loads the rows on screen and a margin either side`() {
        val load = GuideLoadWindow.load(firstVisible = 1000, lastVisible = 1007, size = 6000)
        assertThat(load.range.first).isAtMost(1000 - GuideLoadWindow.MARGIN_ROWS)
        assertThat(load.range.last).isAtLeast(1007 + GuideLoadWindow.MARGIN_ROWS)
        assertThat(load.size).isAtMost(5 * GuideLoadWindow.PAGE_ROWS)
    }

    @Test
    fun `the top of a long list starts at the first row`() {
        val load = GuideLoadWindow.load(firstVisible = 0, lastVisible = 7, size = 6000)
        assertThat(load.range.first).isEqualTo(0)
        assertThat(load.range.last).isAtLeast(7 + GuideLoadWindow.MARGIN_ROWS)
    }

    @Test
    fun `the bottom of a long list stops at the last row`() {
        val load = GuideLoadWindow.load(firstVisible = 5992, lastVisible = 5999, size = 6000)
        assertThat(load.range.last).isEqualTo(5999)
        assertThat(load.range.first).isAtMost(5992 - GuideLoadWindow.MARGIN_ROWS)
    }

    @Test
    fun `the amount loaded does not grow with the provider`() {
        val sizes = listOf(1_000, 6_000, 20_000, 100_000).map { size ->
            GuideLoadWindow.load(firstVisible = size / 2, lastVisible = size / 2 + 10, size = size, pinnedIndex = 3).size
        }
        sizes.forEach { assertThat(it).isAtMost(5 * GuideLoadWindow.PAGE_ROWS + 1) }
        assertThat(sizes.toSet()).hasSize(1)
    }

    @Test
    fun `scrolling one row at a time re-reads only when a page boundary is crossed`() {
        val loads = (1000..1100).map { first -> GuideLoadWindow.load(first, first + 7, size = 6000) }
        val changes = loads.zipWithNext().count { (a, b) -> a != b }
        // Each edge of the loaded range moves once per page crossed: 100 rows is 2 pages, so 2 each.
        assertThat(changes).isAtMost(2 * (100 / GuideLoadWindow.PAGE_ROWS + 1))
        assertThat(changes).isAtLeast(1)
        // Every step still covers what is on screen.
        loads.forEachIndexed { step, load ->
            (1000 + step..1007 + step).forEach { assertThat(it in load).isTrue() }
        }
    }

    @Test
    fun `the highlighted row is loaded even when it has scrolled away`() {
        val load = GuideLoadWindow.load(firstVisible = 3000, lastVisible = 3007, size = 6000, pinnedIndex = 12)
        assertThat(load.pinned).isEqualTo(12)
        assertThat(12 in load).isTrue()
        assertThat(load.indices().first()).isEqualTo(12)
        assertThat(load.indices()).isInOrder()
    }

    @Test
    fun `a highlighted row inside the loaded pages adds nothing`() {
        val plain = GuideLoadWindow.load(firstVisible = 3000, lastVisible = 3007, size = 6000)
        val pinned = GuideLoadWindow.load(firstVisible = 3000, lastVisible = 3007, size = 6000, pinnedIndex = 3003)
        assertThat(pinned).isEqualTo(plain)
    }

    @Test
    fun `a stale viewport past the end of a shorter list is clamped`() {
        val load = GuideLoadWindow.load(firstVisible = 9000, lastVisible = 9007, size = 1200)
        assertThat(load.range.last).isEqualTo(1199)
        assertThat(load.range.isEmpty()).isFalse()
    }

    @Test
    fun `a pinned row on screen only checks keys in the loaded pages`() {
        val visits = mutableListOf<Int>()
        val page = GuideLoadWindow.loadForKey(5980, 5987, 6000, "channel-5984") {
            visits.add(it)
            "channel-$it"
        }
        assertThat(page.pinned).isEqualTo(-1)
        assertThat(visits.last()).isEqualTo(5984)
        assertThat(visits.all { it in page.range }).isTrue()
    }

    @Test
    fun `an unpinned or fully loaded list needs no key lookups`() {
        val small = GuideLoadWindow.loadForKey(80, 90, 400, 85L) { error("unexpected lookup") }
        val large = GuideLoadWindow.loadForKey(80, 90, 6000, null) { error("unexpected lookup") }
        assertThat(small).isEqualTo(GuideLoadWindow.load(80, 90, 400))
        assertThat(large).isEqualTo(GuideLoadWindow.load(80, 90, 6000))
    }

    @Test
    fun `pinning by key agrees with pinning by index across jumps and list changes`() {
        for (first in listOf(-20, 0, 350, 705, 950)) {
            for (index in listOf(-1, 0, 250, 349, 399, 450, 699, 705, 706)) {
                val byKey = GuideLoadWindow.loadForKey(first, first + 7, 706, index.toLong()) { it.toLong() }
                assertThat(byKey).isEqualTo(GuideLoadWindow.load(first, first + 7, 706, index))
            }
        }
    }
}
