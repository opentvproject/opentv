/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo.portal

import app.opentv.data.remote.PortalShelf
import app.opentv.data.repo.SourceNotes
import java.io.File
import kotlinx.serialization.Serializable

/**
 * What the app remembers about each Stalker portal from one visit to the next. Losing it means
 * reading its lists from the start again.
 */
class PortalNotes(folder: File) : SourceNotes<PortalNotes.Note>(folder, Note.serializer(), Note()) {

    @Serializable
    data class Note(
        /** Whether it has a list of shows beside the one of films. Null until it has been asked. */
        val showsApart: Boolean? = null,
        val films: Reading = Reading(),
        val shows: Reading = Reading(),
    ) {
        fun of(shelf: PortalShelf) = if (shelf == PortalShelf.FILMS) films else shows

        fun with(shelf: PortalShelf, reading: Reading) =
            if (shelf == PortalShelf.FILMS) copy(films = reading) else copy(shows = reading)
    }

    /** How far one of its lists has been read. */
    @Serializable
    data class Reading(
        /** What was taken from it: one list can have both. */
        val films: Boolean = false,
        val shows: Boolean = false,
        /** The page to go on from. 1 before the first, 0 after the last. */
        val next: Int = 1,
        /** When the last page was read. 0 if it never was. */
        val doneAt: Long = 0,
    )
}
