/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Movie
import app.opentv.data.repo.collapseMovieVariants
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which films of a list are one film in several qualities, and which only look like it. */
class MovieVariantsTest {

    private var next = 0L

    private fun film(name: String, year: Int? = null) = Movie(
        id = ++next, sourceId = 1, streamId = "$next", name = name, categoryId = "1", posterUrl = null, rating = null,
        year = year, plot = null, durationSeconds = null, containerExtension = "mkv", streamUrl = "http://example.com/$next.mkv",
    )

    private fun cards(vararg films: Movie) = collapseMovieVariants(films.toList()).map { card -> card.variants.map { it.movie.name } }

    @Test
    fun `the copies of a film are one card, the best first`() {
        assertThat(cards(film("The Kid 1921 HD"), film("The Kid 4K", 1921), film("The Kid 1921 SD")))
            .containsExactly(listOf("The Kid 4K", "The Kid 1921 HD", "The Kid 1921 SD"))
        // Another year, or another cut, is another film.
        assertThat(cards(film("The Kid 1921"), film("The Kid 2000"), film("The Kid 1921 EXTENDED"))).hasSize(3)
    }

    @Test
    fun `films in other alphabets are not copies because they are of one year`() {
        // Up to 0.15.8 a category of Russian films showed one of each year.
        assertThat(cards(film("Брат", 1997), film("Вор", 1997), film("Сирота казанская", 1997), film("Брат 2", 2000))).hasSize(4)
        assertThat(cards(film("أفلام", 2020), film("الفيل الأزرق", 2020), film("הלהקה", 2020), film("शोले", 2020), film("英雄", 2020))).hasSize(5)
        assertThat(cards(film("Брат (1997) HD"), film("БРАТ", 1997), film("Вор (1997)"))).hasSize(2)
    }

    @Test
    fun `a name that gives nothing to go by is only a copy of itself`() {
        assertThat(cards(film("★★★", 2020), film("!!!", 2020), film("★★★", 2020))).containsExactly(listOf("★★★", "★★★"), listOf("!!!"))
    }
}
