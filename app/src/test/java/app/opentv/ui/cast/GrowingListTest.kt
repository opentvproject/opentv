/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.cast

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GrowingListTest {
    private var now = 10_000L
    private val list = GrowingList { now }

    @Test
    fun `a tap doesn't go to a television that has only just taken the place of another`() {
        list.shows(listOf("living room"))
        assertThat(list.isSteady()).isFalse()
        now += 600
        assertThat(list.isSteady()).isTrue()

        // The bedroom answers late, and comes first in the list.
        now += 5_000
        list.shows(listOf("bedroom", "living room"))
        now += 300
        assertThat(list.isSteady()).isFalse()
        now += 300
        assertThat(list.isSteady()).isTrue()
    }

    @Test
    fun `drawing the same list again changes nothing`() {
        list.shows(listOf("living room"))
        now += 599
        list.shows(listOf("living room"))
        now += 1
        assertThat(list.isSteady()).isTrue()
    }

    @Test
    fun `one that goes moves the others too`() {
        list.shows(listOf("bedroom", "living room"))
        now += 5_000
        list.shows(listOf("living room"))
        assertThat(list.isSteady()).isFalse()
    }
}
