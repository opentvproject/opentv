/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import app.opentv.data.model.ChannelNumber

/**
 * The ordered channel list the full-screen player can zap through.
 *
 * Set by whatever launches playback (the guide passes the list you were browsing), read by the
 * player for channel up/down and the in-player channel list. A plain in-memory handoff rather
 * than a nav argument, because the list can be thousands of channels — far too big for a URL —
 * and it only needs to survive the hop from the guide to the player.
 */
object PlaybackQueue {
    data class Item(val id: Long, val name: String, val logoUrl: String?, val number: ChannelNumber? = null, val antenna: Boolean = false)

    @Volatile
    var items: List<Item> = emptyList()

    fun <T> lazyItems(navigation: List<T>, id: (T) -> Long, item: (T) -> Item): List<Item> =
        NavigationItems(navigation, id, item)

    fun indexOf(items: List<Item>, id: Long?): Int =
        if (items is NavigationItems<*>) items.indexOfId { it == id } else items.indexOfFirst { it.id == id }

    fun indexOfAny(items: List<Item>, ids: Set<Long>): Int =
        if (items is NavigationItems<*>) items.indexOfId { it in ids } else items.indexOfFirst { it.id in ids }

    fun itemOf(items: List<Item>, id: Long?): Item? = indexOf(items, id).takeIf { it >= 0 }?.let(items::get)

    private class NavigationItems<T>(
        private val navigation: List<T>,
        private val id: (T) -> Long,
        private val item: (T) -> Item,
    ) : AbstractList<Item>() {
        override val size: Int get() = navigation.size
        override fun get(index: Int): Item = item(navigation[index])
        fun indexOfId(wanted: (Long) -> Boolean): Int = navigation.indexOfFirst { wanted(id(it)) }
    }
}
