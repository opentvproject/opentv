/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.multiview

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt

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

/** Fraction of the available travel on each axis, so an edge stays flush after resizing. */
@Serializable
data class InsetPosition(val x: Float, val y: Float) {
    fun bounded() = InsetPosition(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))

    fun rect(size: Float) = TileRect(x * (1f - size), y * (1f - size), size, size)

    fun nearestCorner() = InsetCorner.entries.first { it.right == (x >= 0.5f) && it.top == (y < 0.5f) }
}

/** Physical corners in clockwise order. The main picture stays put when the inset moves. */
enum class InsetCorner(val right: Boolean, val top: Boolean) {
    TOP_RIGHT(true, true), BOTTOM_RIGHT(true, false), BOTTOM_LEFT(false, false), TOP_LEFT(false, true);

    fun next(): InsetCorner = entries[(ordinal + 1) % entries.size]

    fun rect(size: Float): TileRect {
        val margin = 0.03f
        val far = 1f - margin - size
        return TileRect(if (right) far else margin, if (top) margin else far, size, size)
    }

    /** Press towards the inset for its sound, or away for the main channel. */
    fun focus(direction: MoveDirection): Int {
        val towards = when (direction) {
            MoveDirection.LEFT -> !right
            MoveDirection.RIGHT -> right
            MoveDirection.UP -> top
            MoveDirection.DOWN -> !top
        }
        return if (towards) 1 else 0
    }
}

/**
 * The ways two to four channels share the screen.
 *
 * Every tile is 16:9 on a 16:9 screen, so a channel is never stretched or cropped to fit its slot;
 * the price is some black around the side-by-side pair, which is what a television does too. Tile 0
 * is always the main slot. In picture-in-picture it fills the screen behind the inset. In 1+2
 * and 1+3 it is the largest tile. Swapping a channel into tile 0 promotes it.
 */
enum class MultiviewLayout(val capacity: Int, val insetSize: Float? = null) {
    SIDE_BY_SIDE(2),
    PIP_SMALL(2, 0.25f),
    PIP_LARGE(2, 1f / 3f),
    LEFT_60(2),
    RIGHT_60(2),
    LEFT_70(2),
    RIGHT_70(2),
    STACKED(2),
    THREE_EQUAL(3),
    ONE_PLUS_TWO(3),
    ONE_PLUS_THREE(4),
    GRID_2X2(4),
    ;

    fun tiles(corner: InsetCorner = InsetCorner.TOP_RIGHT): List<TileRect> = when (this) {
        PIP_SMALL, PIP_LARGE -> listOf(TileRect(0f, 0f, 1f, 1f), corner.rect(checkNotNull(insetSize)))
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
        THREE_EQUAL -> listOf(
            TileRect(0f, 0f, 0.5f, 0.5f),
            TileRect(0.5f, 0f, 0.5f, 0.5f),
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
         * Two, three and four channels have several shapes. [preferred] is kept when it holds exactly
         * [count], as when a saved layout is opened again, and two channels go back to the shape such a
         * [pair] had last. Null below two: one channel is the ordinary player, not multiview.
         */
        fun forCount(count: Int, preferred: MultiviewLayout? = null, pair: MultiviewLayout = SIDE_BY_SIDE): MultiviewLayout? = when {
            count < 2 -> null
            preferred != null && preferred.capacity == count -> preferred
            count == 2 -> pair
            count == 3 -> ONE_PLUS_TWO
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
        fun neighbour(
            layout: MultiviewLayout,
            from: Int,
            direction: MoveDirection,
            corner: InsetCorner = InsetCorner.TOP_RIGHT,
        ): Int {
            if (layout.insetSize != null && from in 0..1) return corner.focus(direction)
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
    val corner: InsetCorner = InsetCorner.TOP_RIGHT,
    val position: InsetPosition? = null,
    /** The shape two channels had last, for when there are two again. */
    val pair: MultiviewLayout = layout?.takeIf { it.capacity == 2 } ?: MultiviewLayout.SIDE_BY_SIDE,
) {
    val count: Int get() = channelIds.size

    /** Sound follows the pinned channel through a swap, or the cursor when there is no pin. */
    fun soundChannel(pinned: Long?): Long? =
        pinned?.takeIf { it in channelIds } ?: channelIds.getOrNull(focused)

    fun canAdd(maxTiles: Int): Boolean = count < maxTiles.coerceAtMost(MAX_TILES)

    /** Adds [channelId] in the next free tile and moves the sound to it. Unchanged when full or a repeat. */
    fun add(channelId: Long, maxTiles: Int): MultiviewState {
        if (!canAdd(maxTiles) || channelId in channelIds) return this
        val ids = channelIds + channelId
        return copy(channelIds = ids, layout = MultiviewLayout.forCount(ids.size, layout, pair), focused = ids.lastIndex)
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
        return copy(channelIds = ids, layout = MultiviewLayout.forCount(ids.size, layout, pair), focused = focus)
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

    fun rectangles(): List<TileRect> {
        val shape = layout ?: return listOf(TileRect(0f, 0f, 1f, 1f))
        val size = shape.insetSize
        if (size == null || position == null) return shape.tiles(corner)
        return listOf(TileRect(0f, 0f, 1f, 1f), position.rect(size))
    }

    /** Only the inset moves. Measure in pixels so a single press is precise at either size. */
    fun nudge(direction: MoveDirection, width: Int, height: Int, pixels: Int): MultiviewState {
        val size = layout?.insetSize ?: return this
        if (width <= 0 || height <= 0) return this
        val rect = position?.rect(size) ?: corner.rect(size)
        fun shift(at: Float, span: Int, delta: Int): Float {
            val max = (span - (size * span).roundToInt()).coerceAtLeast(1)
            return ((at * span).roundToInt() + delta).coerceIn(0, max).toFloat() / max
        }
        val dx = when (direction) { MoveDirection.LEFT -> -pixels; MoveDirection.RIGHT -> pixels; else -> 0 }
        val dy = when (direction) { MoveDirection.UP -> -pixels; MoveDirection.DOWN -> pixels; else -> 0 }
        val next = InsetPosition(shift(rect.left, width, dx), shift(rect.top, height, dy))
        return copy(position = next, corner = next.nearestCorner())
    }

    /** The inset moved along with a finger, by a part of the screen's [width][dx] and [height][dy]. */
    fun drag(dx: Float, dy: Float): MultiviewState {
        val size = layout?.insetSize ?: return this
        val rect = position?.rect(size) ?: corner.rect(size)
        val room = 1f - size
        val next = InsetPosition((rect.left + dx) / room, (rect.top + dy) / room).bounded()
        return copy(position = next, corner = next.nearestCorner())
    }

    /** The large slot is independent of both remote focus and the channel with a sound pin. */
    val mainSlot: Int? get() = when (layout) {
        MultiviewLayout.RIGHT_60, MultiviewLayout.RIGHT_70 -> 1
        MultiviewLayout.LEFT_60, MultiviewLayout.LEFT_70, MultiviewLayout.PIP_SMALL,
        MultiviewLayout.PIP_LARGE, MultiviewLayout.ONE_PLUS_TWO, MultiviewLayout.ONE_PLUS_THREE -> 0
        else -> null
    }

    fun toggleMain(preferSeventy: Boolean = false): MultiviewState {
        if (count < 2) return this
        val main = mainSlot
        if (main == focused) return withLayout(
            when (count) {
                2 -> MultiviewLayout.SIDE_BY_SIDE
                3 -> MultiviewLayout.THREE_EQUAL
                else -> MultiviewLayout.GRID_2X2
            },
        )
        if (main != null) return swap(focused, main)
        if (count == 2) return withLayout(emphasis(preferSeventy))
        return swap(focused, 0).withLayout(
            if (count == 3) MultiviewLayout.ONE_PLUS_TWO else MultiviewLayout.ONE_PLUS_THREE,
        )
    }

    private fun emphasis(seventy: Boolean) = when {
        focused == 0 && seventy -> MultiviewLayout.LEFT_70
        focused == 0 -> MultiviewLayout.LEFT_60
        seventy -> MultiviewLayout.RIGHT_70
        else -> MultiviewLayout.RIGHT_60
    }

    fun arrangements(): List<MultiviewLayout> {
        if (count != 2) return MultiviewLayout.optionsFor(count)
        val offered = listOf(
            MultiviewLayout.SIDE_BY_SIDE, emphasis(false), emphasis(true),
            MultiviewLayout.STACKED, MultiviewLayout.PIP_SMALL, MultiviewLayout.PIP_LARGE,
        )
        // From the smaller of two pictures, the shape they have isn't one of those that would enlarge it.
        val current = layout?.takeIf { it !in offered } ?: return offered
        return offered.take(1) + current + offered.drop(1)
    }

    fun resizePip(): MultiviewState = when (layout) {
        MultiviewLayout.PIP_SMALL -> withLayout(MultiviewLayout.PIP_LARGE)
        MultiviewLayout.PIP_LARGE -> withLayout(MultiviewLayout.PIP_SMALL)
        else -> this
    }

    fun move(direction: MoveDirection): MultiviewState {
        val shape = layout ?: return this
        return copy(focused = MultiviewLayout.neighbour(shape, focused, direction, corner))
    }

    /** A different shape for the same channels; ignored when it doesn't hold exactly that many. */
    fun withLayout(next: MultiviewLayout): MultiviewState =
        if (next.capacity == count) copy(layout = next, pair = if (count == 2) next else pair) else this

    /**
     * Fits a stored state to what this device can show now: extra channels beyond [maxTiles] are
     * dropped (a layout saved on a TV opened on a phone), and the shape follows the count.
     */
    fun fittedTo(maxTiles: Int): MultiviewState {
        val ids = channelIds.distinct().take(maxTiles.coerceIn(0, MAX_TILES))
        return copy(
            channelIds = ids,
            layout = MultiviewLayout.forCount(ids.size, layout, pair),
            focused = focused.coerceIn(0, (ids.size - 1).coerceAtLeast(0)),
        )
    }

    companion object {
        const val MAX_TILES = 4
        val EMPTY = MultiviewState(emptyList(), null, 0)
    }
}
