/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import app.opentv.data.repo.TitleIdentity
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which provider's title is taken to be which of Trakt's. When in doubt, none. */
class TraktIndexTest {
    private fun listed(name: String, year: Int?, tmdb: Long? = null, imdb: String? = null) =
        WatchedTitle(TraktMedia(name, year, TraktIds(tmdb, imdb, tmdb)), at = 1)

    private val dune = listed("Dune", 2021, 438631, "tt1160419")
    private val oldDune = listed("Dune", 1984, 841, "tt0087182")
    private val partTwo = listed("Dune: Part Two", 2024, 693134, "tt15239678")
    private val amelie = listed("Amélie", 2001, 194, "tt0211915")
    private val fastAndFurious = listed("Fast & Furious", 2009, 13804, "tt1013752")
    private val undated = listed("The Kitchen", null)
    private val index = TraktIndex(listOf(dune, oldDune, partTwo, amelie, fastAndFurious, undated))

    private fun find(name: String, year: Int? = null, tmdb: String? = null, imdb: String? = null): String? {
        val row = index.find(isMovie = true, name, year, imdb, tmdb)
        // There are two ways in, and they have to agree.
        assertThat(index.find(TitleIdentity.of(true, name, year, imdb, tmdb))).isSameInstanceAs(row)
        return row?.let { "${it.media.title} ${it.media.year}" }
    }

    private fun near(name: String, year: Int? = null, tmdb: String? = null, imdb: String? = null) =
        index.near(TitleIdentity.of(true, name, year, imdb, tmdb)).map { "${it.media.title} ${it.media.year}" }

    @Test
    fun `by TMDB number first, whatever it is called`() {
        assertThat(find("Der Wüstenplanet", 2021, tmdb = "438631")).isEqualTo("Dune 2021")
        assertThat(find("Dune", 1984, tmdb = "438631")).isEqualTo("Dune 2021")
        assertThat(find("Dune", tmdb = " 438631 ")).isEqualTo("Dune 2021")
    }

    @Test
    fun `then by IMDb number`() {
        assertThat(find("Der Wüstenplanet", 2021, imdb = "tt1160419")).isEqualTo("Dune 2021")
        assertThat(find("Der Wüstenplanet", 2021, tmdb = "0", imdb = "tt1160419")).isEqualTo("Dune 2021")
    }

    @Test
    fun `then by name and year, past what the provider puts around it`() {
        assertThat(find("Dune", 2021)).isEqualTo("Dune 2021")
        assertThat(find("4K-EN - Dune (2021)")).isEqualTo("Dune 2021")
        assertThat(find("[UK] DUNE", 1984)).isEqualTo("Dune 1984")
        assertThat(find("Dune - Part Two", 2024)).isEqualTo("Dune: Part Two 2024")
        assertThat(find("Amelie (2001)")).isEqualTo("Amélie 2001")
        assertThat(find("Fast and Furious", 2009)).isEqualTo("Fast & Furious 2009")
        // The zeros and blanks panels fill these fields with are no numbers.
        assertThat(find("Dune", 2021, tmdb = "0", imdb = "")).isEqualTo("Dune 2021")
    }

    @Test
    fun `a near miss is a miss`() {
        assertThat(find("Dune")).isNull()
        assertThat(find("Dune", 2020)).isNull()
        assertThat(find("Dune", 2022)).isNull()
        assertThat(find("Dune Part", 2024)).isNull()
        assertThat(find("Dune World", 2021)).isNull()
        assertThat(find("The Dune", 2021)).isNull()
        assertThat(find("Dune 2", 2024)).isNull()
        assertThat(find("The Kitchen", 2023)).isNull()
        assertThat(find("???", 2021)).isNull()
        assertThat(find("", 2021)).isNull()
    }

    @Test
    fun `a number that says otherwise outweighs the name`() {
        assertThat(find("Dune", 2021, tmdb = "999")).isNull()
        assertThat(find("Dune", 2021, imdb = "tt9999999")).isNull()
        // The two numbers belong to different films, so one of them is wrong. Nobody knows which.
        assertThat(find("Dune", 2021, tmdb = "438631", imdb = "tt0087182")).isNull()
    }

    @Test
    fun `two films of one name in one year can't be told apart by name`() {
        val twins = TraktIndex(listOf(listed("The Kitchen", 2023, 1), listed("The Kitchen", 2023, 2)))
        val title = TitleIdentity.of(true, "The Kitchen", 2023, null, null)
        assertThat(twins.find(title)).isNull()
        assertThat(twins.near(title)).hasSize(2)
        assertThat(twins.find(title.copy(tmdbId = "2"))?.media?.ids?.tmdb).isEqualTo(2)
    }

    @Test
    fun `what a title might be, short of being sure`() {
        assertThat(near("Dune", 2020)).containsExactly("Dune 2021")
        assertThat(near("Dune", 1985)).containsExactly("Dune 1984")
        assertThat(near("Dune")).containsExactly("Dune 2021", "Dune 1984")
        assertThat(near("The Kitchen", 2023)).containsExactly("The Kitchen null")
        assertThat(near("Dune", 2010)).isEmpty()
        assertThat(near("Dune World", 2021)).isEmpty()
        assertThat(near("Dune", 2020, tmdb = "999")).isEmpty()
    }

    @Test
    fun `an empty list has nothing in it`() {
        val nothing = TraktIndex(emptyList())
        assertThat(nothing.find(isMovie = true, "Dune", 2021, "tt1160419", "438631")).isNull()
        assertThat(nothing.find(isMovie = true, "Dune", null, null, null)).isNull()
        assertThat(nothing.near(TitleIdentity(true, "Dune", 2021))).isEmpty()
    }
}
