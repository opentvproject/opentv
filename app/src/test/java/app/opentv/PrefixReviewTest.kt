/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.ui.settings.REVIEW_PREVIEW
import app.opentv.ui.settings.ReviewSection
import app.opentv.ui.settings.activeSectionIndex
import app.opentv.ui.settings.sectionStarts
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PrefixReviewTest {
    private fun section(key: String, count: Int) =
        ReviewSection(key, key, List(count) { "$key $it" })

    @Test
    fun `a small group shows everything and has no fold`() {
        val s = section("a", REVIEW_PREVIEW)

        assertThat(s.foldable).isFalse()
        assertThat(s.shown(expanded = false)).hasSize(REVIEW_PREVIEW)
        assertThat(s.rowCount(expanded = false)).isEqualTo(1 + REVIEW_PREVIEW)
    }

    @Test
    fun `a big group folds to the first 25 plus a more row, and expands to all`() {
        val s = section("a", 100)

        assertThat(s.foldable).isTrue()
        assertThat(s.shown(false)).containsExactlyElementsIn(s.lines.take(25)).inOrder()
        assertThat(s.rowCount(false)).isEqualTo(1 + 25 + 1)
        assertThat(s.shown(true)).hasSize(100)
        assertThat(s.rowCount(true)).isEqualTo(1 + 100)
    }

    @Test
    fun `section starts follow which groups are expanded`() {
        val sections = listOf(section("a", 100), section("b", 3), section("c", 40))

        assertThat(sectionStarts(sections, emptySet())).containsExactly(0, 27, 31).inOrder()
        assertThat(sectionStarts(sections, setOf("a"))).containsExactly(0, 101, 105).inOrder()
    }

    @Test
    fun `the active section is the last one starting at or before the first visible row`() {
        val starts = listOf(0, 27, 31)

        assertThat(activeSectionIndex(starts, 0)).isEqualTo(0)
        assertThat(activeSectionIndex(starts, 26)).isEqualTo(0)
        assertThat(activeSectionIndex(starts, 27)).isEqualTo(1)
        assertThat(activeSectionIndex(starts, 500)).isEqualTo(2)
    }
}
