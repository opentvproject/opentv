/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.repo.GuideSearch
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GuideSearchTest {

    private val hour = 60L * 60L * 1000L
    private val now = 1_800_000_000_000L

    private fun programme(id: String, start: Long, title: String, feed: Long = 1) =
        Programme(feedId = feed, epgChannelId = id, startUtcMillis = start, endUtcMillis = start + hour, title = title)

    private fun channel(id: Long, name: String, guide: String, group: String = name.lowercase(), favourite: Boolean = false) =
        Channel(
            id = id, sourceId = 1, streamId = "$id", name = name, displayName = name, groupKey = group,
            categoryId = null, logoUrl = null, epgChannelId = guide, number = null,
            streamUrl = "http://example.invalid/$id", favourite = favourite,
        )

    @Test
    fun `too short a query asks for nothing`() {
        assertThat(GuideSearch.likePattern(" a ")).isNull()
        assertThat(GuideSearch.likePattern("news")).isEqualTo("%news%")
    }

    @Test
    fun `wildcards in the query are escaped`() {
        assertThat(GuideSearch.likePattern("100%")).isEqualTo("%100\\%%")
        assertThat(GuideSearch.likePattern("a_b")).isEqualTo("%a\\_b%")
        assertThat(GuideSearch.likePattern("c:\\x")).isEqualTo("%c:\\\\x%")
    }

    @Test
    fun `title starts beat title contains beat description, then live, then soonest`() {
        val channels = listOf(channel(1, "One", "one"))
        val hits = GuideSearch.rank(
            "news",
            listOf(
                programme("one", now + 3 * hour, "Weather").copy(description = "then the news"),
                programme("one", now + 2 * hour, "Late News"),
                programme("one", now + 5 * hour, "News at Ten"),
                programme("one", now - hour / 2, "News Now"),
            ),
            channels,
            now,
        )
        assertThat(hits.map { it.programme.title })
            .containsExactly("News Now", "News at Ten", "Late News", "Weather").inOrder()
    }

    @Test
    fun `the same airing from two feeds is listed once`() {
        val hits = GuideSearch.rank(
            "film",
            listOf(programme("one", now, "Film", feed = 1), programme("one", now, "Film", feed = 2)),
            listOf(channel(1, "One", "one")),
            now,
        )
        assertThat(hits).hasSize(1)
    }

    @Test
    fun `a programme no visible channel carries is dropped`() {
        val hits = GuideSearch.rank("film", listOf(programme("ghost", now, "Film")), listOf(channel(1, "One", "one")), now)
        assertThat(hits).isEmpty()
    }

    @Test
    fun `quality copies count once and favourites come first`() {
        val hits = GuideSearch.rank(
            "match",
            listOf(programme("sport", now, "The Match")),
            listOf(
                channel(1, "Sport HD", "sport", group = "sport"),
                channel(2, "Sport SD", "sport", group = "sport"),
                channel(3, "Sport Extra", "sport", group = "sportextra", favourite = true),
            ),
            now,
        )
        assertThat(hits.single().channels.map { it.id }).containsExactly(3L, 1L).inOrder()
    }

    @Test
    fun `results are capped`() {
        val many = (0 until 100).map { programme("one", now + it * hour, "Show $it") }
        assertThat(GuideSearch.rank("show", many, listOf(channel(1, "One", "one")), now, limit = 10)).hasSize(10)
    }
}
