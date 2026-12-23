/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

import app.opentv.data.model.Programme
import app.opentv.data.parser.XmltvParser
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which of several categories a programme is kept under. */
// The parser needs android.util.Xml. A plain Application avoids booting OpenTvApp.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class CategoryChoiceTest {

    private fun kept(vararg categories: String, marked: Boolean = false) = CategoryChoice().of(categories.asList(), marked)

    @Test
    fun `the first is kept where it isn't sport`() {
        assertThat(kept()).isNull()
        assertThat(kept("News")).isEqualTo("News")
        assertThat(kept("Series", "Drama", "Thriller")).isEqualTo("Series")
        assertThat(kept("Kids", "Series")).isEqualTo("Kids")
    }

    @Test
    fun `the one that names the sport is kept, wherever it stands`() {
        assertThat(kept("Sports event", "Football")).isEqualTo("Football")
        assertThat(kept("Series", "Sports", "Tennis")).isEqualTo("Tennis")
        assertThat(kept("Series", "Sports")).isEqualTo("Sports")
        assertThat(kept("Live", "Sport", "Fußball")).isEqualTo("Fußball")
        assertThat(kept("Sports", "Esportes")).isEqualTo("Sports")
    }

    @Test
    fun `a magazine about it stays one`() {
        assertThat(kept("Football", "Sports magazines")).isEqualTo("Sports magazines")
    }

    @Test
    fun `a film or a drama about sport is neither here nor there`() {
        assertThat(kept("Movie", "Sports")).isEqualTo("Movie")
        assertThat(kept("Drama", "Football")).isEqualTo("Drama")
        assertThat(kept("Sports", "Comedy")).isEqualTo("Sports")
        assertWithMessage("a mark changes nothing about that").that(kept("Drama", "Football", marked = true)).isEqualTo("Drama")
    }

    @Test
    fun `a mark counts where no category says sport`() {
        assertThat(kept(marked = true)).isEqualTo("Sports")
        assertThat(kept("Special", marked = true)).isEqualTo("Sports")
        assertThat(kept("Kiezliga", marked = true)).isEqualTo("Sports")
        assertThat(kept("Soccer", marked = true)).isEqualTo("Soccer")
        assertThat(kept("Sportsendung", marked = true)).isEqualTo("Sportsendung")
    }

    @Test
    fun `a guide's programmes are filed that way`() = runBlocking<Unit> {
        val programmes = mutableListOf<Programme>()
        fun programme(title: String, vararg categories: String) =
            """<programme channel="c" start="20261223120000 +0000" stop="20261223130000 +0000"><title>$title</title>
                ${categories.joinToString("") { """<category lang="en">$it</category>""" }}<icon src="http://pics/1"/></programme>"""
        XmltvParser.parse(
            input = listOf(
                programme("Northport v Southbay", "Series", " Sports ", "Football"),
                programme("The News", "News", "Weather"),
                programme("Nothing said", "", " "),
                programme("Nothing at all"),
            ).joinToString("", "<tv>", "</tv>").byteInputStream(),
            feedId = 1,
            onProgramme = { programmes += it },
        )
        assertThat(programmes.map { it.title to it.category }).containsExactly(
            "Northport v Southbay" to "Football", "The News" to "News", "Nothing said" to null, "Nothing at all" to null,
        ).inOrder()
        // What comes after the categories is still read.
        assertThat(programmes.map { it.iconUrl }.toSet()).containsExactly("http://pics/1")
    }
}
