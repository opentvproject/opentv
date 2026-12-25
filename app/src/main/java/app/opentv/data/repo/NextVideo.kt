/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.data.model.Episode

/** The episode after the one that is on, for the player to go on with. */
interface NextVideo {
    val mediaKey: String
    val title: String

    /** Where it plays from. Finding that out can take a while. Null if there is nothing to play it from. */
    suspend fun address(): String?

    /**
     * An episode of a provider, which comes with its address.
     *
     * @param copy where it was downloaded to, if it is to play from there.
     */
    class OfProvider(private val episode: Episode, private val copy: String? = null) : NextVideo {
        override val mediaKey get() = "ep:${episode.id}"
        override val title get() = episode.numberedTitle
        override suspend fun address() = copy ?: episode.streamUrl
    }
}
