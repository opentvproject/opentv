/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Category
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.ui.vod.browseKey
import app.opentv.ui.vod.categoryLabel
import app.opentv.ui.vod.filterCategories
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The phone's category picker on Movies and Shows (#114), which replaces the side rail there. */
class VodCategoryPickerTest {

    private val one = Source(id = 1, name = "Panel A", kind = SourceKind.XTREAM, url = "http://a.invalid")
    private val two = Source(id = 2, name = "Panel B", kind = SourceKind.XTREAM, url = "http://b.invalid")

    private fun category(id: String, name: String, source: Long = 1) =
        Category(id = id, sourceId = source, name = name, kind = StreamKind.MOVIE)

    @Test
    fun `the same category id from two providers has two keys`() {
        assertThat(category("7", "Action", 1).browseKey()).isNotEqualTo(category("7", "Action", 2).browseKey())
    }

    @Test
    fun `provider name goes in front only when it tells categories apart`() {
        val action = category("7", "Action", 2)
        assertThat(categoryLabel(action, listOf(one), selectedSource = null)).isEqualTo("Action")
        assertThat(categoryLabel(action, listOf(one, two), selectedSource = null)).isEqualTo("Panel B · Action")
        assertThat(categoryLabel(action, listOf(one, two), selectedSource = 2)).isEqualTo("Action")
    }

    @Test
    fun `filtering ignores case and accents and keeps the order`() {
        val labelled = listOf("Comédie", "Action", "Comedy Classics", "Drama")
            .mapIndexed { i, name -> category("$i", name) to name }
        assertThat(filterCategories(labelled, "COME").map { it.second })
            .containsExactly("Comédie", "Comedy Classics").inOrder()
        assertThat(filterCategories(labelled, "  ")).isEqualTo(labelled)
        assertThat(filterCategories(labelled, "western")).isEmpty()
    }

    @Test
    fun `filtering matches the provider name in the label too`() {
        val labelled = listOf(category("1", "Action", 1), category("1", "Action", 2))
            .map { it to categoryLabel(it, listOf(one, two), selectedSource = null) }
        assertThat(filterCategories(labelled, "panel b").map { it.first.sourceId }).containsExactly(2L)
    }
}
