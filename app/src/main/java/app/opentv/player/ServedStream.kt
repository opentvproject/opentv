/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import app.opentv.data.remote.server.ServerSubtitle

/**
 * A stream that has to be asked for before it can be played: a channel of a Stalker portal, a channel or title on a
 * media server, or anything of a provider with several servers. [PlayerController.Request.url] then only says which
 * one it is.
 */
interface ServedStream {

    /** Whether there may be a version that the server has turned into something every device plays. */
    val converts: Boolean get() = false

    /** Whether an address it gives is good for one connection only, so that every other needs one of its own. */
    val singleUse: Boolean get() = false

    /**
     * Whether it is an address like any other, except that there is more than one server to have it from. What it gave
     * then stays good for as long as something comes from there.
     */
    val elsewhere: Boolean get() = false

    /**
     * Asks for the address to play from now. Null if there is no such version.
     *
     * @param converted for a device that can't play the stream as it is.
     * @param afresh the address given before has stopped working.
     * @throws Exception with a message fit to show.
     */
    suspend fun open(converted: Boolean, afresh: Boolean): Opened?

    /** Asks for it once more, now that the connection to where it was has ended. [failed] if nothing came of that one. */
    suspend fun again(converted: Boolean, failed: Boolean): Opened? = open(converted, afresh = failed || !elsewhere)

    /**
     * To be asked when nothing comes from the address it gave. True if the server there turns out to be gone, and there
     * is another, which [open] goes by from now on.
     */
    suspend fun moved(): Boolean = false

    /**
     * The same for another viewing: after the first has ended, or on a television. A media server
     * tells them apart, and lets go of what it had ready for one as that ends.
     */
    fun anew(): ServedStream = this

    class Opened(
        /** The address, possibly with `|headers` after it (see [StreamSpec]). */
        val url: String,
        /** Subtitle files that belong with it, for the viewer to choose from. */
        val subtitles: List<ServerSubtitle> = emptyList(),
    )
}
