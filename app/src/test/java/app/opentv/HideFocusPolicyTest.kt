/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.ui.channels.rowToFocusAfterHide
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HideFocusPolicyTest {
    private val keys: List<Any> = listOf("a", "b", "c")

    @Test fun movesUpOneRow() {
        assertThat(rowToFocusAfterHide(keys, "c")).isEqualTo("b")
        assertThat(rowToFocusAfterHide(keys, "b")).isEqualTo("a")
    }

    @Test fun firstRowFallsDownToTheNext() {
        assertThat(rowToFocusAfterHide(keys, "a")).isEqualTo("b")
    }

    @Test fun onlyRowLeavesNothingToFocus() {
        assertThat(rowToFocusAfterHide(listOf<Any>("a"), "a")).isNull()
    }

    @Test fun unknownRowLeavesNothingToFocus() {
        assertThat(rowToFocusAfterHide(keys, "zzz")).isNull()
    }
}
