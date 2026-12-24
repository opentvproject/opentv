/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.ui.ChannelsViewModel
import app.opentv.ui.channels.GuideInfoPolicy
import app.opentv.ui.channels.GuideInfoPolicy.FocusedProgramme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #105: the guide's detail pane always described the programme on now, however far
 * along the row the d-pad went. It has to describe the programme block that has focus.
 */
class GuideInfoPolicyTest {

    private val hour = 60L * 60L * 1000L
    private val t0 = 1_800_000_000_000L
    private val now = t0 + hour / 2

    private fun programme(start: Long, title: String, description: String? = null) = Programme(
        feedId = 1,
        epgChannelId = "one",
        startUtcMillis = start,
        endUtcMillis = start + hour,
        title = title,
        description = description,
    )

    private val onNow = programme(t0, "News", "The headlines.")
    private val later = programme(t0 + hour, "Film", "A long film.")
    private val latest = programme(t0 + 2 * hour, "Weather")

    private fun row(id: Long, programmes: List<Programme>) = ChannelsViewModel.Row(
        primary = Channel(
            id = id,
            sourceId = 1,
            streamId = "$id",
            name = "Channel $id",
            categoryId = null,
            logoUrl = null,
            epgChannelId = "one",
            number = null,
            streamUrl = "http://example.invalid/$id",
        ),
        variants = emptyList(),
        now = programmes.firstOrNull { it.isLiveAt(now) },
        next = programmes.firstOrNull { it.startUtcMillis > now },
        programmes = programmes,
    )

    private val one = row(1, listOf(onNow, later, latest))

    @Test
    fun channelFocusDescribesWhatIsOnNow() {
        val info = GuideInfoPolicy.info(one, focused = null, nowMillis = now)
        assertEquals(onNow, info.shown)
        assertEquals(later, info.following)
        assertTrue(info.airing)
    }

    @Test
    fun aLaterBlockIsDescribedWithItsSynopsisAndTheOneAfterIt() {
        val info = GuideInfoPolicy.info(one, FocusedProgramme(one.key, later.startUtcMillis), now)
        assertEquals(later, info.shown)
        assertEquals("A long film.", info.shown?.description)
        assertEquals(latest, info.following)
        // Not on air yet: no progress bar for a programme that has not started.
        assertFalse(info.airing)
    }

    @Test
    fun theLastBlockHasNothingAfterIt() {
        val info = GuideInfoPolicy.info(one, FocusedProgramme(one.key, latest.startUtcMillis), now)
        assertEquals(latest, info.shown)
        assertNull(info.following)
    }

    @Test
    fun focusingTheOnNowBlockStillShowsItsProgress() {
        val info = GuideInfoPolicy.info(one, FocusedProgramme(one.key, onNow.startUtcMillis), now)
        assertEquals(onNow, info.shown)
        assertTrue(info.airing)
    }

    @Test
    fun aBlockFromAnotherRowIsIgnored() {
        val two = row(2, listOf(onNow, later))
        val info = GuideInfoPolicy.info(two, FocusedProgramme(one.key, latest.startUtcMillis), now)
        assertEquals(onNow, info.shown)
    }

    @Test
    fun aRefreshedRowStillFindsTheFocusedBlockByStartTime() {
        // A guide sync rebuilds the rows with fresh Programme objects (new ids).
        val refreshed = row(1, listOf(onNow.copy(id = 7), later.copy(id = 8, description = "Updated.")))
        val info = GuideInfoPolicy.info(refreshed, FocusedProgramme(one.key, later.startUtcMillis), now)
        assertEquals("Updated.", info.shown?.description)
    }

    /** The rows are read again on the half-hour, and a programme can end in between. */
    @Test
    fun byTheClockAProgrammeThatHasEndedIsNoLongerOn() {
        val info = GuideInfoPolicy.atTheMoment(one, later.startUtcMillis)
        assertEquals(later, info.shown)
        assertEquals(latest, info.following)
        assertTrue(info.airing)
    }

    @Test
    fun byTheClockAChannelCanHaveNothingOnUntilLater() {
        val info = GuideInfoPolicy.atTheMoment(row(1, listOf(later, latest)), now)
        assertNull(info.shown)
        assertEquals(later, info.following)
        assertFalse(info.airing)
        assertNull(GuideInfoPolicy.atTheMoment(row(1, emptyList()), now).following)
    }

    @Test
    fun aBlockThatIsGoneFallsBackToOnNow() {
        val info = GuideInfoPolicy.info(one, FocusedProgramme(one.key, t0 + 9 * hour), now)
        assertEquals(onNow, info.shown)
    }
}
