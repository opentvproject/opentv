/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo.server

import app.opentv.data.repo.SourceNotes
import java.io.File
import kotlinx.serialization.Serializable

/**
 * What the app remembers about each media server from one visit to the next. The worst that comes of
 * losing it is a tick too many.
 */
class ServerNotes(folder: File) : SourceNotes<ServerNotes.Note>(folder, Note.serializer(), Note()) {

    @Serializable
    data class Note(
        /**
         * Whose watching the server keeps track of. A sign-in is one person's, and so is a profile,
         * so the others in the house keep their places on this device alone.
         */
        val profileId: Long? = null,
        /**
         * Titles the server had as watched when it was last asked. When one of them isn't among
         * its next answer's, it was unmarked on another device.
         */
        val played: Set<String> = emptySet(),
        /** Media keys of what was watched or marked here while the server couldn't be told. */
        val untold: Set<String> = emptySet(),
        /** Addresses of live channels that are open on the server, each of them holding a tuner. */
        val open: Set<String> = emptySet(),
        /** The server no longer accepts the saved login. */
        val refused: Boolean = false,
    )
}
