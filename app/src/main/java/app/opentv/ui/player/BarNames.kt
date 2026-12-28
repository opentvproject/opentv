/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

/**
 * Which buttons of the live player's bar have their name beside the icon, on a television (issue #179).
 *
 * The bar used to shrink until every name fitted. With a dozen buttons that was half the size, too small to
 * read from the sofa. Now the buttons are as big as those under a film, and it is names that give way: each
 * button without one says it for as long as the remote is on it.
 */
internal object BarNames {

    /** @param width what the name takes, with the space around it. */
    data class Button(
        val width: Float,
        /** Rewind, pause, forward: the icons say it by themselves, so their names are the first to go. */
        val plain: Boolean = false,
    )

    /**
     * The places of the buttons that have their name, out of [buttons]: from the left, as many as fit into
     * [room], which is what the icons leave of the bar. There is always space for the longest name that is
     * hidden as well, so the bar stays where it is while the remote goes along it.
     */
    fun shown(buttons: List<Button>, room: Float): Set<Int> {
        val byUse = buttons.indices.sortedBy { buttons[it].plain }
        for (count in byUse.size downTo 1) {
            val shown = byUse.take(count)
            val longestHidden = byUse.drop(count).maxOfOrNull { buttons[it].width } ?: 0f
            if (shown.sumOf { buttons[it].width.toDouble() } + longestHidden <= room) return shown.toSet()
        }
        return emptySet()
    }
}
