/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.AppSettings.PlaylistMode.MERGED
import app.opentv.core.AppSettings.PlaylistMode.ORIGINAL
import app.opentv.data.antenna.ANTENNA_ID
import app.opentv.data.antenna.Antenna
import app.opentv.data.model.Category
import app.opentv.data.model.StreamKind
import app.opentv.data.repo.CategoryLocks
import app.opentv.data.repo.liveGroupKey
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What is hidden behind the parental PIN, with two providers that number their categories alike. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class CategoryLocksTest {

    private fun category(source: Long, id: String, name: String) =
        Category(id = id, sourceId = source, name = name, kind = StreamKind.LIVE)

    private val sports = category(1, "10", "US| SPORTS")
    private val sportsHd = category(1, "11", "US| SPORTS HD")
    private val ukSports = category(1, "12", "UK| SPORTS")
    private val news = category(1, "13", "US| NEWS")
    /** Another provider's, under the number the first one has for sports. */
    private val kids = category(2, "10", "KIDS")
    private val otherSports = category(2, "77", "US| SPORTS")
    private val all = listOf(sports, sportsHd, ukSports, news, kids, otherSports)

    private fun held(stored: Set<String>, mode: AppSettings.PlaylistMode, among: List<Category> = all) =
        among.filter(CategoryLocks.of(stored, mode)::holds)

    @Test
    fun `nothing stored, nothing locked`() {
        assertThat(held(emptySet(), MERGED)).isEmpty()
        assertThat(held(emptySet(), ORIGINAL)).isEmpty()
        assertThat(CategoryLocks.NONE.isEmpty).isTrue()
    }

    @Test
    fun `in the merged list one lock holds for the category at every provider`() {
        val stored = CategoryLocks.of(emptySet(), MERGED).with(listOf(sports, sportsHd, ukSports, otherSports), all)
        // What 0.15.8 stores too, so the two understand each other in a device sync.
        assertThat(stored).containsExactly(liveGroupKey(sports))
        assertThat(held(stored, MERGED)).containsExactly(sports, sportsHd, ukSports, otherSports)
        // The provider was added again, and has other numbers now.
        assertThat(held(stored, MERGED, listOf(category(9, "501", "US| SPORTS")))).hasSize(1)

        assertThat(CategoryLocks.of(stored, MERGED).without(listOf(sports, sportsHd, ukSports, otherSports), all)).isEmpty()
    }

    @Test
    fun `in the provider's own list a lock holds for that name and not for that number`() {
        val stored = CategoryLocks.of(emptySet(), ORIGINAL).with(listOf(sports), all)
        assertThat(held(stored, ORIGINAL)).containsExactly(sports, otherSports)
        assertThat(held(stored, ORIGINAL, listOf(category(1, "999", "US| Sports ")))).hasSize(1)
        assertThat(CategoryLocks.of(stored, ORIGINAL).without(listOf(otherSports), all)).isEmpty()
    }

    @Test
    fun `a lock on the TV tuner's channels outlasts another language in the app`() {
        for (mode in listOf(MERGED, ORIGINAL)) {
            val tuner = category(ANTENNA_ID, Antenna.CATEGORY, "TV tuner")
            val stored = CategoryLocks.of(emptySet(), mode).with(listOf(tuner), all + tuner)
            val inGerman = tuner.copy(name = "TV-Tuner")
            assertThat(held(stored, mode, all + inGerman)).containsExactly(inGerman)
            assertThat(CategoryLocks.of(stored, mode).without(listOf(inGerman), all + inGerman)).isEmpty()
        }
    }

    @Test
    fun `a lock survives a change of list`() {
        val inOriginal = CategoryLocks.of(emptySet(), ORIGINAL).with(listOf(sports), all)
        assertThat(held(inOriginal, MERGED)).containsExactly(sports, otherSports)

        val inMerged = CategoryLocks.of(emptySet(), MERGED).with(listOf(sports, sportsHd, ukSports, otherSports), all)
        assertThat(held(inMerged, ORIGINAL)).containsExactly(sports, sportsHd, ukSports, otherSports)
    }

    @Test
    fun `opening one of several that share a lock leaves the others shut`() {
        val inMerged = setOf(liveGroupKey(sports))
        val stored = CategoryLocks.of(inMerged, ORIGINAL).without(listOf(ukSports), all)
        assertThat(held(stored, ORIGINAL)).containsExactly(sports, sportsHd, otherSports)
        assertThat(held(stored, MERGED)).containsExactly(sports, sportsHd, otherSports)
    }

    @Test
    fun `a number stored by an earlier version still shuts what it shut`() {
        val stored = setOf("10")
        assertThat(held(stored, ORIGINAL)).containsExactly(sports, kids)
        // There the merged list never went by numbers.
        assertThat(held(stored, MERGED)).isEmpty()

        // Open again, it leaves the other provider's category with that number shut.
        val opened = CategoryLocks.of(stored, ORIGINAL).without(listOf(kids), all)
        assertThat(held(opened, ORIGINAL)).containsExactly(sports, otherSports)
    }

    @Test
    fun `a lock from when other alphabets were left out still shuts what it shut`() {
        val headlines = category(1, "20", "RU| НОВОСТИ")
        val sport = category(1, "21", "RU| СПОРТ")
        val films = category(1, "22", "КИНО")
        val russia = category(1, "23", "RU")
        val russian = listOf(headlines, sport, films, russia)
        // Up to 0.15.8 all but the films were the one entry "ru", and those went by their number.
        assertThat(held(setOf("ru"), MERGED, russian)).containsExactly(headlines, sport, russia)
        assertThat(held(setOf("22"), MERGED, russian)).containsExactly(films)

        val opened = CategoryLocks.of(setOf("ru"), MERGED).without(listOf(headlines), russian)
        assertThat(held(opened, MERGED, russian)).containsExactly(sport, russia)

        // Each on its own from now on, the one called RU as well.
        for (one in russian) {
            val stored = CategoryLocks.of(emptySet(), MERGED).with(listOf(one), russian)
            assertThat(held(stored, MERGED, russian)).containsExactly(one)
            assertThat(CategoryLocks.of(stored, MERGED).without(listOf(one), russian)).isEmpty()
        }
    }

    @Test
    fun `an update gives those numbers their names`() {
        val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
        try {
            settings.setPlaylistMode(ORIGINAL)
            settings.setHiddenCategories(setOf("13"))
            CategoryLocks.nameTheNumbered(settings, all)
            assertThat(held(settings.hiddenCategories.value, ORIGINAL)).containsExactly(news)
            assertThat(held(settings.hiddenCategories.value, MERGED)).containsExactly(news)
            // The provider numbers anew.
            assertThat(held(settings.hiddenCategories.value, ORIGINAL, listOf(category(1, "88", "US| NEWS")))).hasSize(1)

            // In the merged list nothing was stored by number, so a name that happens to be one is left alone.
            settings.setPlaylistMode(MERGED)
            settings.setHiddenCategories(setOf("13"))
            CategoryLocks.nameTheNumbered(settings, all)
            assertThat(settings.hiddenCategories.value).containsExactly("13")
        } finally {
            settings.setPlaylistMode(MERGED)
            settings.setHiddenCategories(emptySet())
        }
    }
}
