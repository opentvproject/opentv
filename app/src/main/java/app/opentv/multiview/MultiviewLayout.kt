/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.multiview

import kotlin.math.abs

/** A tile's place on screen, as fractions of the screen's width and height. */
data class TileRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f
}

/** The largest picture a tile asks the track selector for. */
data class VideoCap(val maxWidth: Int, val maxHeight: Int)

enum class MoveDirection { UP, DOWN, LEFT, RIGHT }

/**
 * The ways two to four channels share the screen.
 *
 * Every tile is 16:9 on a 16:9 screen, so a channel is never stretched or cropped to fit its slot;
 * the price is some black around the side-by-side pair, which is what a television does too. Tile 0
 * is always the "main" slot: the big one in 1+2 and 1+3, top-left otherwise. Swapping a channel into
 * tile 0 is how a viewer promotes it.
 */
enum class MultiviewLayout(val capacity: Int) {
    SIDE_BY_SIDE(2),
    LEFT_60(2),
    RIGHT_60(2),
    LEFT_70(2),
    RIGHT_70(2),
    STACKED(2),
    ONE_PLUS_TWO(3),
    ONE_PLUS_THREE(4),
    GRID_2X2(4),
    ;

    fun tiles(): List<TileRect> = when (this) {
        SIDE_BY_SIDE -> listOf(
            TileRect(0f, 0.25f, 0.5f, 0.5f),
            TileRect(0.5f, 0.25f, 0.5f, 0.5f),
        )
        LEFT_60 -> split(0.6f)
        RIGHT_60 -> split(0.4f)
        LEFT_70 -> split(0.7f)
        RIGHT_70 -> split(0.3f)
        STACKED -> listOf(
            TileRect(0.25f, 0f, 0.5f, 0.5f),
            TileRect(0.25f, 0.5f, 0.5f, 0.5f),
        )
        ONE_PLUS_TWO -> {
            val big = 2f / 3f
            val small = 1f / 3f
            val top = (1f - big) / 2f
            listOf(
                TileRect(0f, top, big, big),
                TileRect(big, top, small, small),
                TileRect(big, top + small, small, small),
            )
        }
        ONE_PLUS_THREE -> {
            val top = 0.125f
            listOf(
                TileRect(0f, top, 0.75f, 0.75f),
                TileRect(0.75f, top, 0.25f, 0.25f),
                TileRect(0.75f, top + 0.25f, 0.25f, 0.25f),
                TileRect(0.75f, top + 0.5f, 0.25f, 0.25f),
            )
        }
        GRID_2X2 -> listOf(
            TileRect(0f, 0f, 0.5f, 0.5f),
            TileRect(0.5f, 0f, 0.5f, 0.5f),
            TileRect(0f, 0.5f, 0.5f, 0.5f),
            TileRect(0.5f, 0.5f, 0.5f, 0.5f),
        )
    }

    private fun split(left: Float): List<TileRect> {
        val right = 1f - left
        return listOf(
            TileRect(0f, right / 2, left, left),
            TileRect(left, left / 2, right, right),
        )
    }

    companion object {
        /**
         * The layout for [count] channels. Four channels have two shapes; [preferred] keeps the one
         * the viewer picked, so adding a fourth channel to a 1+3 screen doesn't jump to a grid.
         * Null below two: one channel is the ordinary player, not multiview.
         */
        fun forCount(count: Int, preferred: MultiviewLayout? = null): MultiviewLayout? = when {
            count < 2 -> null
            count == 2 -> preferred?.takeIf { it.capacity == 2 } ?: SIDE_BY_SIDE
            count == 3 -> ONE_PLUS_TWO
            preferred != null && preferred.capacity == 4 -> preferred
            else -> GRID_2X2
        }

        /** The shapes that fit exactly [count] channels, for the layout picker. */
        fun optionsFor(count: Int): List<MultiviewLayout> = entries.filter { it.capacity == count }

        /** A stored name back to a layout, tolerating a name from a newer or older version. */
        fun parse(name: String?): MultiviewLayout? = entries.firstOrNull { it.name == name }

        /**
         * The tile D-pad [direction] moves to from [from], or [from] itself at the edge.
         *
         * Geometric rather than a table per layout: of the tiles lying in that direction, the one
         * overlapping the current tile's row (or column) wins, then the nearest. That is what a
         * viewer expects from the 1+3 shape, where Right from the big tile should land on the small
         * tile beside its middle, not the one in the corner.
         */
        fun neighbour(layout: MultiviewLayout, from: Int, direction: MoveDirection): Int {
            val tiles = layout.tiles()
            val here = tiles.getOrNull(from) ?: return from
            var best = from
            var bestScore = Float.MAX_VALUE
            tiles.forEachIndexed { index, tile ->
                if (index == from) return@forEachIndexed
                val ahead = when (direction) {
                    MoveDirection.LEFT -> tile.right <= here.left + EPS
                    MoveDirection.RIGHT -> tile.left >= here.right - EPS
                    MoveDirection.UP -> tile.bottom <= here.top + EPS
                    MoveDirection.DOWN -> tile.top >= here.bottom - EPS
                }
                if (!ahead) return@forEachIndexed
                val horizontal = direction == MoveDirection.LEFT || direction == MoveDirection.RIGHT
                // Distance along the direction of travel, and how far off the line of travel it is.
                val along = if (horizontal) abs(tile.centerX - here.centerX) else abs(tile.centerY - here.centerY)
                val across = if (horizontal) abs(tile.centerY - here.centerY) else abs(tile.centerX - here.centerX)
                val overlaps = if (horizontal) {
                    tile.top < here.bottom - EPS && tile.bottom > here.top + EPS
                } else {
                    tile.left < here.right - EPS && tile.right > here.left + EPS
                }
                val score = (if (overlaps) 0f else 10f) + along + across * 2f
                if (score < bestScore) {
                    bestScore = score
                    best = index
                }
            }
            return best
        }

        /**
         * The largest picture worth decoding for a tile of [tile]'s size on a screen of
         * [screenWidth]×[screenHeight] pixels: the smallest common rung that still covers it.
         * Asking a quarter-screen tile for 1080p costs a decoder and bandwidth for detail nobody
         * can see, and four of them is often more than a TV box's decoder will take.
         */
        fun videoCapFor(tile: TileRect, screenWidth: Int, screenHeight: Int): VideoCap {
            val w = (tile.width * screenWidth).toInt()
            val h = (tile.height * screenHeight).toInt()
            val rung = LADDER.firstOrNull { it.maxWidth >= w && it.maxHeight >= h } ?: LADDER.last()
            return rung
        }

        private val LADDER = listOf(
            VideoCap(640, 360),
            VideoCap(854, 480),
            VideoCap(1280, 720),
            VideoCap(1920, 1080),
        )

        private const val EPS = 0.001f
    }
}

/**
 * What multiview is showing: which channel is in which tile, the shape, and which tile has the
 * sound. Immutable; every change returns a new value, which is what makes it easy to test and to
 * persist as "the last layout".
 */
data class MultiviewState(
    val channelIds: List<Long>,
    val layout: MultiviewLayout?,
    val focused: Int = 0,
) {
    val count: Int get() = channelIds.size

    fun canAdd(maxTiles: Int): Boolean = count < maxTiles.coerceAtMost(MAX_TILES)

    /** Adds [channelId] in the next free tile and moves the sound to it. Unchanged when full or a repeat. */
    fun add(channelId: Long, maxTiles: Int): MultiviewState {
        if (!canAdd(maxTiles) || channelId in channelIds) return this
        val ids = channelIds + channelId
        return copy(channelIds = ids, layout = MultiviewLayout.forCount(ids.size, layout), focused = ids.lastIndex)
    }

    /** Puts [channelId] in tile [index] in place of what was there. A channel already on screen just swaps places. */
    fun replace(index: Int, channelId: Long): MultiviewState {
        if (index !in channelIds.indices) return this
        val existing = channelIds.indexOf(channelId)
        if (existing >= 0) return swap(index, existing)
        return copy(channelIds = channelIds.toMutableList().also { it[index] = channelId }, focused = index)
    }

    /** Advance only the selected tile. Never swap it with a channel already in another tile. */
    fun stepChannel(queue: List<Long>, forward: Boolean): MultiviewState {
        val current = channelIds.getOrNull(focused) ?: return this
        val start = queue.indexOf(current)
        val at = if (start < 0 && !forward) 0 else start
        for (distance in 1..queue.size) {
            val offset = if (forward) distance else -distance
            val next = queue[Math.floorMod(at + offset, queue.size)]
            if (next !in channelIds) return replace(focused, next)
        }
        return this
    }

    fun remove(index: Int): MultiviewState {
        if (index !in channelIds.indices) return this
        val ids = channelIds.filterIndexed { i, _ -> i != index }
        val focus = when {
            ids.isEmpty() -> 0
            focused > index -> focused - 1
            else -> focused.coerceAtMost(ids.lastIndex)
        }
        return copy(channelIds = ids, layout = MultiviewLayout.forCount(ids.size, layout), focused = focus)
    }

    /** Swaps two tiles' channels. The sound follows the channel that was focused. */
    fun swap(a: Int, b: Int): MultiviewState {
        if (a !in channelIds.indices || b !in channelIds.indices || a == b) return this
        val ids = channelIds.toMutableList()
        ids[a] = channelIds[b]
        ids[b] = channelIds[a]
        val focus = when (focused) {
            a -> b
            b -> a
            else -> focused
        }
        return copy(channelIds = ids, focused = focus)
    }

    fun move(direction: MoveDirection): MultiviewState {
        val shape = layout ?: return this
        return copy(focused = MultiviewLayout.neighbour(shape, focused, direction))
    }

    /** A different shape for the same channels; ignored when it doesn't hold exactly that many. */
    fun withLayout(next: MultiviewLayout): MultiviewState =
        if (next.capacity == count) copy(layout = next) else this

    /**
     * Fits a stored state to what this device can show now: extra channels beyond [maxTiles] are
     * dropped (a layout saved on a TV opened on a phone), and the shape follows the count.
     */
    fun fittedTo(maxTiles: Int): MultiviewState {
        val ids = channelIds.distinct().take(maxTiles.coerceIn(0, MAX_TILES))
        return MultiviewState(
            channelIds = ids,
            layout = MultiviewLayout.forCount(ids.size, layout),
            focused = focused.coerceIn(0, (ids.size - 1).coerceAtLeast(0)),
        )
    }

    companion object {
        const val MAX_TILES = 4
        val EMPTY = MultiviewState(emptyList(), null, 0)
    }
}
