/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.ui.Tab
import app.opentv.ui.tabWidths
import app.opentv.ui.visibleTabs
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The tabs along the bottom of a phone, or down the rail on a TV, follow the section switches in
 * Settings → Content exactly (#106). 0.15.0 kept a switched-off tab while it still had content;
 * since 0.15.1 a switched-off section is hidden everywhere instead, behind a confirmation.
 */
class NavTabsTest {

    @Test
    fun `every section on shows every tab, library last`() {
        assertThat(visibleTabs(live = true, movies = true, series = true))
            .containsExactly(Tab.LIVE, Tab.MY_VIEW, Tab.MOVIES, Tab.SHOWS, Tab.LIBRARY).inOrder()
    }

    @Test
    fun `a section switched off loses its tab`() {
        assertThat(visibleTabs(live = true, movies = false, series = true))
            .containsExactly(Tab.LIVE, Tab.MY_VIEW, Tab.SHOWS, Tab.LIBRARY).inOrder()
        assertThat(visibleTabs(live = false, movies = true, series = true))
            .containsExactly(Tab.MY_VIEW, Tab.MOVIES, Tab.SHOWS, Tab.LIBRARY).inOrder()
    }

    @Test
    fun `my views goes when neither movies nor shows is on`() {
        assertThat(visibleTabs(live = true, movies = false, series = false))
            .containsExactly(Tab.LIVE, Tab.LIBRARY).inOrder()
    }

    @Test
    fun `only shows on, as on the phone in the report`() {
        assertThat(visibleTabs(live = false, movies = false, series = true))
            .containsExactly(Tab.MY_VIEW, Tab.SHOWS, Tab.LIBRARY).inOrder()
    }

    @Test
    fun `radio has a tab when there are stations, after the shows`() {
        assertThat(visibleTabs(live = true, movies = true, series = true, radio = true))
            .containsExactly(Tab.LIVE, Tab.MY_VIEW, Tab.MOVIES, Tab.SHOWS, Tab.RADIO, Tab.LIBRARY).inOrder()
        assertThat(visibleTabs(live = true, movies = false, series = false, radio = true))
            .containsExactly(Tab.LIVE, Tab.RADIO, Tab.LIBRARY).inOrder()
    }

    @Test
    fun `tabs are all as wide as each other while their names fit`() {
        assertThat(tabWidths(listOf(40, 50, 30, 20), available = 240, gap = 10)).containsExactly(60, 60, 60, 60)
        assertThat(tabWidths(emptyList(), available = 240, gap = 10)).isEmpty()
    }

    @Test
    fun `a long name gets room from the short ones`() {
        val widths = tabWidths(listOf(40, 90, 30, 40), available = 260, gap = 10)
        // 20 are left over, 5 for each.
        assertThat(widths).containsExactly(55, 105, 45, 55).inOrder()
    }

    @Test
    fun `when there isn't room for all, the longest are cut`() {
        val widths = tabWidths(listOf(130, 100, 30, 40), available = 270, gap = 10)
        assertThat(widths).containsExactly(90, 90, 40, 50).inOrder()
        assertThat(widths.sum()).isAtMost(270)
        for (width in tabWidths(listOf(50, 50), available = 0, gap = 0)) assertThat(width).isEqualTo(0)
    }

    @Test
    fun `the library is always there`() {
        assertThat(visibleTabs(live = false, movies = false, series = false)).containsExactly(Tab.LIBRARY)
    }
}
