/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.player.PlaybackQueue
import app.opentv.ui.radio.airingOn
import app.opentv.ui.radio.radioRows
import app.opentv.ui.radio.zapTarget
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What the Radio page and the audio screen work out for themselves. */
class RadioRowsTest {

    private fun station(id: Long, guideId: String? = null, more: List<Channel> = emptyList()) =
        RadioStation(listOf(channel(id, guideId)) + more)

    private fun channel(id: Long, guideId: String? = null) = Channel(
        id = id, sourceId = 1, streamId = "$id", name = "Station $id", categoryId = "r", logoUrl = null,
        epgChannelId = guideId, number = null, streamUrl = "http://radio.test/$id", radio = true,
    )

    private fun section(key: String, kind: RadioSection.Kind, vararg stations: RadioStation) =
        RadioSection(kind, key, key, stations.toList())

    private fun programme(guideId: String, title: String, from: Long) = Programme(
        feedId = 1, epgChannelId = guideId, startUtcMillis = from, endUtcMillis = from + 100, title = title,
    )

    @Test
    fun `as many stations in a row as fit, each section starting a new one`() {
        val list = RadioList(
            listOf(
                section("favourites", RadioSection.Kind.FAVOURITES, station(2)),
                section("local", RadioSection.Kind.CATEGORY, station(1), station(2), station(3)),
            ),
        )
        val rows = radioRows(list, columns = 2)
        assertThat(rows.map { row -> row.stations.map { it.id } }).containsExactly(listOf(2L), listOf(1L, 2L), listOf(3L)).inOrder()
        assertThat(rows.map { it.startsSection }).containsExactly(true, true, false).inOrder()
        assertThat(radioRows(list, columns = 1)).hasSize(4)
        assertThat(radioRows(RadioList.EMPTY, columns = 3)).isEmpty()
    }

    @Test
    fun `a favourite's two cards are told apart`() {
        val favourite = station(2)
        val rows = radioRows(
            RadioList(
                listOf(
                    section("favourites", RadioSection.Kind.FAVOURITES, favourite),
                    section("local", RadioSection.Kind.CATEGORY, favourite),
                ),
            ),
            columns = 3,
        )
        assertThat(rows.map { it.key }).containsNoDuplicates()
        assertThat(rows.map { it.cardKey(favourite) }).containsNoDuplicates()
    }

    @Test
    fun `what is on comes from the first guide id that has anything`() {
        val airing = airingOn(
            listOf(station(1, "harbour.uk", more = listOf(channel(11, "harbour.other"))), station(2, "jazz.uk"), station(3)),
            listOf(
                programme("harbour.other", "Evening", from = 200),
                programme("harbour.other", "Morning", from = 100),
                programme("somebody.else", "Nothing to do with it", from = 100),
            ),
        )
        assertThat(airing.keys).containsExactly(1L)
        assertThat(airing.getValue(1).map { it.title }).containsExactly("Morning", "Evening").inOrder()
    }

    private val queue = listOf(1L, 2L, 3L).map { PlaybackQueue.Item(it, "Channel $it", null) }

    @Test
    fun `stepping goes round the list, on from where the remote had got to`() {
        assertThat(zapTarget(queue, station(2), picked = null, by = 1)?.id).isEqualTo(3)
        assertThat(zapTarget(queue, station(2), picked = queue[2], by = 1)?.id).isEqualTo(1)
        assertThat(zapTarget(queue, station(1), picked = null, by = -1)?.id).isEqualTo(3)
    }

    @Test
    fun `a station is found in the list by any of its copies`() {
        val station = station(20, more = listOf(channel(2)))
        assertThat(zapTarget(queue, station, picked = null, by = 1)?.id).isEqualTo(3)
    }

    @Test
    fun `nowhere to step to, in a list without the station or with nothing else`() {
        assertThat(zapTarget(queue, station(9), picked = null, by = 1)).isNull()
        assertThat(zapTarget(queue.take(1), station(1), picked = null, by = 1)).isNull()
        assertThat(zapTarget(emptyList(), station(1), picked = null, by = 1)).isNull()
    }
}
