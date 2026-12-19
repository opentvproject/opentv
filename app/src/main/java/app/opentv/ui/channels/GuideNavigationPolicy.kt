/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

/**
 * Caps held vertical navigation at a rate the guide can render without building an input backlog.
 *
 * Android TV remotes are not consistent about repeat metadata: some preserve one key down-time and
 * increment repeatCount, while others emit a rapid series of ordinary key downs. Event time is the
 * reliable common signal, so repeated key downs in the same direction are coalesced regardless of
 * how the remote labels them. A direction change is always accepted immediately.
 */
internal class GuideDirectionRepeatGate(
    private val minimumIntervalMillis: Long = DEFAULT_INTERVAL_MILLIS,
) {
    enum class Direction { UP, DOWN }

    private var lastAcceptedDirection: Direction? = null
    private var lastAcceptedEventTimeMillis: Long = Long.MIN_VALUE

    fun shouldConsume(direction: Direction, eventTimeMillis: Long): Boolean {
        val elapsed = eventTimeMillis - lastAcceptedEventTimeMillis
        if (direction != lastAcceptedDirection || elapsed < 0L || elapsed >= minimumIntervalMillis) {
            lastAcceptedDirection = direction
            lastAcceptedEventTimeMillis = eventTimeMillis
            return false
        }
        return true
    }

    fun reset() {
        lastAcceptedDirection = null
        lastAcceptedEventTimeMillis = Long.MIN_VALUE
    }

    companion object {
        const val DEFAULT_INTERVAL_MILLIS = 90L
    }
}

internal object GuideVerticalFocusBoundary {
    fun shouldConsume(
        blockUp: Boolean,
        blockDown: Boolean,
        direction: GuideDirectionRepeatGate.Direction,
    ): Boolean =
        (blockUp && direction == GuideDirectionRepeatGate.Direction.UP) ||
            (blockDown && direction == GuideDirectionRepeatGate.Direction.DOWN)
}

/**
 * Where the d-pad lands when it enters the guide from outside it: RIGHT from the category rail or
 * the app's side rail, DOWN from the preview pane's buttons. Left to Compose's own spatial search,
 * those presses went to whatever was nearest on screen (the day arrows, the Watch card, the side
 * rail's Movies) rather than into the channel list.
 *
 * The row in the preview heading (the highlighted channel) when it is on screen, otherwise the
 * first row whose top is inside the viewport, otherwise the first row showing at all. Only rows the
 * list has on screen are considered, so entering never makes the lazy list lay out anything new.
 */
internal object GuideEntryPolicy {

    /** One row the lazy list has laid out: its index, its key, and whether its top edge is showing. */
    data class Row(val index: Int, val key: Any?, val topVisible: Boolean)

    /** The index to focus, or null to leave the press to Compose's own search. */
    fun target(onScreen: List<Row>, highlightedKey: Any?, canFocus: (Int) -> Boolean): Int? {
        val usable = onScreen.filter { canFocus(it.index) }
        if (usable.isEmpty()) return null
        highlightedKey?.let { key -> usable.firstOrNull { it.key == key }?.let { return it.index } }
        return (usable.filter { it.topVisible }.minByOrNull { it.index } ?: usable.minBy { it.index }).index
    }
}
