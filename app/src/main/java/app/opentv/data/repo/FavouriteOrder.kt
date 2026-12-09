/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.data.model.Channel

/**
 * Favourites sorted by the user's own [order] (channel ids). A favourite the order doesn't mention,
 * such as one starred since, keeps its place after the ordered ones.
 */
fun List<Channel>.inFavouriteOrder(order: List<Long>): List<Channel> {
    if (order.isEmpty()) return this
    val position = HashMap<Long, Int>(order.size * 2)
    order.forEachIndexed { index, id -> position.putIfAbsent(id, index) }
    // sortedBy is stable, so unlisted favourites stay in the order they arrived in.
    return sortedBy { position[it.id] ?: Int.MAX_VALUE }
}

/**
 * The favourite order after moving one guide row next to another.
 *
 * [all] is every favourite's id in the current order, including ones the guide isn't showing (a
 * provider filter hides some), so those keep their places. [moving] and [anchor] are the ids
 * behind the row being moved and the row it lands beside: one row is every quality copy of a
 * channel. The row goes just before [anchor] when [before] is true, otherwise just after it.
 */
fun moveFavouriteIds(all: List<Long>, moving: List<Long>, anchor: List<Long>, before: Boolean): List<Long> {
    val movingSet = moving.toSet()
    val rest = all.filter { it !in movingSet }
    val anchorSet = anchor.toSet()
    val at = if (before) {
        rest.indexOfFirst { it in anchorSet }
    } else {
        rest.indexOfLast { it in anchorSet }.let { if (it < 0) -1 else it + 1 }
    }
    if (at < 0) return all
    return rest.subList(0, at) + moving + rest.subList(at, rest.size)
}
