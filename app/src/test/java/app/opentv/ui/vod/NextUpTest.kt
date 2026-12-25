/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import app.opentv.data.model.Episode
import app.opentv.data.model.PlaybackPosition
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NextUpTest {

    /** Season and number make the id: 203 is S2E3. */
    private fun episode(season: Int, number: Int, id: Long = season * 100L + number) = Episode(
        id = id, sourceId = 1, seriesId = "s", episodeId = "$id", season = season, episodeNumber = number,
        title = "", plot = null, durationSeconds = null, stillUrl = null, streamUrl = "http://x/$id",
    )

    private val twoSeasons = listOf(episode(1, 1), episode(1, 2), episode(1, 3), episode(2, 1), episode(2, 2))

    private fun at(id: Long, percent: Int, day: Long) =
        "ep:$id" to PlaybackPosition(1, "ep:$id", percent * 1_000L, 100_000L, day)

    private fun offered(episodes: List<Episode>, vararg positions: Pair<String, PlaybackPosition>): String? =
        nextUp(episodes.shuffled(), mapOf(*positions))?.let {
            (if (it.begun) "resume " else "watch ") + "S${it.episode.season}E${it.episode.episodeNumber}"
        }

    @Test
    fun `a show nobody has watched begins at the beginning`() {
        assertThat(offered(twoSeasons)).isEqualTo("watch S1E1")
        assertThat(offered(emptyList())).isNull()
    }

    @Test
    fun `an episode left part-way is taken up again`() {
        assertThat(offered(twoSeasons, at(101, 100, 1), at(102, 40, 2))).isEqualTo("resume S1E2")
    }

    @Test
    fun `after a finished one comes the next, also into the next season`() {
        assertThat(offered(twoSeasons, at(101, 100, 1))).isEqualTo("watch S1E2")
        assertThat(offered(twoSeasons, at(103, 98, 1))).isEqualTo("watch S2E1")
    }

    @Test
    fun `one left long ago doesn't hold up someone who went on without it`() {
        assertThat(offered(twoSeasons, at(101, 30, 1), at(103, 100, 5))).isEqualTo("watch S2E1")
    }

    @Test
    fun `what has been seen already is passed over`() {
        assertThat(offered(twoSeasons, at(102, 100, 1), at(103, 100, 1), at(101, 100, 9))).isEqualTo("watch S2E1")
    }

    @Test
    fun `several ticked at once count up to the furthest`() {
        assertThat(offered(twoSeasons, at(101, 100, 7), at(102, 100, 7), at(103, 100, 7))).isEqualTo("watch S2E1")
    }

    @Test
    fun `at the end it goes back to what was missed, and then to the beginning`() {
        assertThat(offered(twoSeasons, at(202, 100, 9), at(101, 100, 1))).isEqualTo("watch S1E2")
        val all = twoSeasons.map { at(it.id, 100, it.id) }.toTypedArray()
        assertThat(offered(twoSeasons, *all)).isEqualTo("watch S1E1")
    }

    @Test
    fun `specials are neither the beginning nor what comes next`() {
        val withSpecials = twoSeasons + episode(0, 1) + episode(0, 2)
        assertThat(offered(withSpecials)).isEqualTo("watch S1E1")
        assertThat(offered(withSpecials, at(102, 100, 1), at(1, 100, 5))).isEqualTo("watch S1E3")
        assertThat(offered(withSpecials, at(102, 100, 1), at(1, 50, 5))).isEqualTo("resume S0E1")
        assertThat(offered(listOf(episode(0, 1), episode(0, 2)), at(1, 100, 1))).isEqualTo("watch S0E2")
    }

    @Test
    fun `an episode there twice, once for each quality, is watched once`() {
        val twice = twoSeasons + episode(1, 1, id = 901) + episode(1, 2, id = 902)
        assertThat(offered(twice, at(101, 100, 1))).isEqualTo("watch S1E2")
    }

    @Test
    fun `episodes without numbers are still told apart`() {
        val unnumbered = (1L..3L).map { episode(1, 0, id = it) }
        val next = nextUp(unnumbered, mapOf(at(1, 100, 1)))
        assertThat(next?.episode?.id).isEqualTo(2L)
    }

    @Test
    fun `how much of a season has been watched`() {
        fun watched(episodes: List<Episode>, vararg positions: Pair<String, PlaybackPosition>) =
            watchedOf(episodes, mapOf(*positions), { "ep:${it.id}" }, { it.episodeNumber })
        val season = twoSeasons.filter { it.season == 1 }
        assertThat(watched(season)).isEqualTo(0 to 3)
        assertThat(watched(season, at(101, 100, 1), at(102, 40, 2), at(201, 100, 3))).isEqualTo(1 to 3)
        // In two qualities it is still one episode.
        assertThat(watched(season + episode(1, 1, id = 901), at(901, 100, 1))).isEqualTo(1 to 3)
        // Those without a number are each one of their own.
        assertThat(watched((1L..3L).map { episode(1, 0, id = it) }, at(1, 100, 1))).isEqualTo(1 to 3)
    }

    @Test
    fun `opened by mistake isn't begun`() {
        assertThat(offered(twoSeasons, at(101, 0, 1))).isEqualTo("watch S1E1")
    }

    @Test
    fun `a soap of thousands is no work`() {
        val soap = (1..60).flatMap { season -> (1..100).map { episode(season, it, id = season * 1_000L + it) } }
        val seen = soap.take(5_000).associate { at(it.id, 100, it.id) }
        val started = System.nanoTime()
        assertThat(nextUp(soap, seen)?.episode?.id).isEqualTo(51_001L)
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(500)
    }
}
