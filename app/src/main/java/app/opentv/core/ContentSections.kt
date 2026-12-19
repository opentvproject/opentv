/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

/**
 * The three sections a viewer can switch on and off under Settings → Content. A switch means
 * "show this section": off hides its tab, keeps it out of Search and My Views, and skips it when
 * syncing. On brings all of that back.
 */
enum class ContentSection { LIVE, MOVIES, SERIES }

object ContentSections {

    /** Which sections are on, in [ContentSection] order. */
    data class State(val live: Boolean, val movies: Boolean, val series: Boolean) {
        fun isOn(section: ContentSection): Boolean = when (section) {
            ContentSection.LIVE -> live
            ContentSection.MOVIES -> movies
            ContentSection.SERIES -> series
        }

        val onCount: Int get() = listOf(live, movies, series).count { it }
    }

    /**
     * Whether [section] may be switched off. The last section that is on has to stay on: with
     * nothing left the app would be an empty shell with nothing to sync and nothing to find.
     */
    fun canTurnOff(section: ContentSection, state: State): Boolean =
        !state.isOn(section) || state.onCount > 1

    /**
     * Settings saved before the last-one rule existed could have every section off. Read that as
     * every section on, which is what such a viewer last saw as tabs (0.15.0 kept a tab while it
     * still had content), rather than leave them with nothing.
     */
    fun normalised(state: State): State =
        if (state.onCount == 0) State(live = true, movies = true, series = true) else state
}
