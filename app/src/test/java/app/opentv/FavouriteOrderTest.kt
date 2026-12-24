/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Channel
import app.opentv.data.repo.doubled
import app.opentv.data.repo.inFavouriteOrder
import app.opentv.data.repo.moveFavouriteIds
import org.junit.Assert.assertEquals
import org.junit.Test

class FavouriteOrderTest {

    private fun channel(id: Long) = Channel(
        id = id,
        sourceId = 1,
        streamId = "s$id",
        name = "Channel $id",
        categoryId = null,
        logoUrl = null,
        epgChannelId = null,
        number = null,
        streamUrl = "http://example.test/$id",
    )

    private fun ids(channels: List<Channel>) = channels.map { it.id }

    @Test
    fun `no saved order leaves favourites as they came`() {
        val favourites = listOf(channel(3), channel(1), channel(2))
        assertEquals(listOf(3L, 1L, 2L), ids(favourites.inFavouriteOrder(emptyList())))
    }

    @Test
    fun `saved order wins and new favourites follow in their own order`() {
        val favourites = listOf(channel(1), channel(2), channel(3), channel(4), channel(5))
        // 9 is a favourite that has since been removed; 2 and 5 were starred after the order was saved.
        assertEquals(listOf(4L, 1L, 3L, 2L, 5L), ids(favourites.inFavouriteOrder(listOf(4, 9, 1, 3))))
    }

    @Test
    fun `moving up puts the row before the one above it`() {
        assertEquals(
            listOf(1L, 3L, 2L, 4L),
            moveFavouriteIds(all = listOf(1, 2, 3, 4), moving = listOf(3), anchor = listOf(2), before = true),
        )
    }

    @Test
    fun `moving down puts the row after every copy of the one below it`() {
        // 2 and 3 are two quality copies of the same channel, shown as one row.
        assertEquals(
            listOf(2L, 3L, 1L, 4L),
            moveFavouriteIds(all = listOf(1, 2, 3, 4), moving = listOf(1), anchor = listOf(2, 3), before = false),
        )
    }

    @Test
    fun `a row's copies move together and favourites not on screen keep their places`() {
        // 5 belongs to a provider the guide is filtered away from: it sits between the two rows.
        assertEquals(
            listOf(3L, 4L, 1L, 5L, 2L),
            moveFavouriteIds(all = listOf(1, 5, 2, 3, 4), moving = listOf(3, 4), anchor = listOf(1), before = true),
        )
    }

    @Test
    fun `another provider's copy without a place of its own is a double`() {
        val favourites = listOf(
            channel(1), channel(2),
            // Starred since, with nothing else at its address.
            channel(3).copy(sourceId = 2),
            channel(4).copy(sourceId = 2, streamUrl = channel(1).streamUrl),
            channel(5).copy(sourceId = 3, streamUrl = channel(1).streamUrl),
            // The same playlist has one address for several channels that wait for something to be on.
            channel(6).copy(streamUrl = channel(2).streamUrl),
        )
        assertEquals(listOf(4L, 5L), ids(favourites.doubled(listOf(2, 1))))
    }

    @Test
    fun `copies that the viewer has put in their places, or that nobody has, are left alone`() {
        val favourites = listOf(channel(1), channel(2).copy(sourceId = 2, streamUrl = channel(1).streamUrl))
        assertEquals(emptyList<Long>(), ids(favourites.doubled(listOf(1, 2))))
        assertEquals(emptyList<Long>(), ids(favourites.doubled(listOf(7))))
        assertEquals(emptyList<Long>(), ids(favourites.doubled(emptyList())))
    }

    @Test
    fun `an anchor that is not a favourite changes nothing`() {
        assertEquals(
            listOf(1L, 2L, 3L),
            moveFavouriteIds(all = listOf(1, 2, 3), moving = listOf(3), anchor = listOf(8), before = true),
        )
    }
}
