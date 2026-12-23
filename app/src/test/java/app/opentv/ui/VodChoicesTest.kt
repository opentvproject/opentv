/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import app.opentv.data.model.Addon
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.ui.vod.VodChoices
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What can be chosen at the top of Movies and Shows. */
class VodChoicesTest {
    private val one = Source(id = 1, name = "One", kind = SourceKind.XTREAM, url = "http://one.example")
    private val two = one.copy(id = 2, name = "Two")
    private val addon = Addon("https://harbour.example/manifest.json", "Harbour", null)

    private fun VodChoices.offered() = entries("All").map { it.second }
    private fun VodChoices.shown() = entries("All").filter { isShown(it.first) }.map { it.second }

    @Test
    fun `a single provider leaves nothing to choose`() {
        assertThat(VodChoices(listOf(one)).offered()).isEmpty()
        assertThat(VodChoices().offered()).isEmpty()
        assertThat(VodChoices().addon).isNull()
    }

    @Test
    fun `several providers can be seen together, or one by one`() {
        assertThat(VodChoices(listOf(one, two)).offered()).containsExactly("All", "One", "Two").inOrder()
        assertThat(VodChoices(listOf(one, two)).shown()).containsExactly("All")
        assertThat(VodChoices(listOf(one, two), chosen = 2).shown()).containsExactly("Two")
        assertThat(VodChoices(listOf(one, two), chosen = 2).provider).isEqualTo(2)
    }

    @Test
    fun `an add-on stands beside the providers, and isn't shown unless it is chosen`() {
        val both = VodChoices(listOf(one), listOf(addon))
        assertThat(both.offered()).containsExactly("One", "Harbour").inOrder()
        assertThat(both.shown()).containsExactly("One")
        assertThat(both.addon).isNull()
        val chosen = VodChoices(listOf(one), listOf(addon), chosen = addon.id)
        assertThat(chosen.shown()).containsExactly("Harbour")
        assertThat(chosen.addon).isEqualTo(addon)
        assertThat(chosen.provider).isNull()
    }

    @Test
    fun `an add-on that is all there is fills the page`() {
        assertThat(VodChoices(addons = listOf(addon)).addon).isEqualTo(addon)
        assertThat(VodChoices(addons = listOf(addon)).offered()).isEmpty()
    }

    @Test
    fun `what was chosen can be gone`() {
        assertThat(VodChoices(listOf(one), listOf(addon), chosen = 7).isValid).isFalse()
        assertThat(VodChoices(listOf(one), chosen = addon.id).isValid).isFalse()
        assertThat(VodChoices(listOf(one), chosen = 1).isValid).isTrue()
        assertThat(VodChoices(listOf(one)).isValid).isTrue()
    }
}
