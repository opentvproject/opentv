/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.ui.Tab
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
    fun `the library is always there`() {
        assertThat(visibleTabs(live = false, movies = false, series = false)).containsExactly(Tab.LIBRARY)
    }
}
