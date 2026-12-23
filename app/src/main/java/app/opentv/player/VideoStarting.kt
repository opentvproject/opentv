/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

/**
 * Told each time a picture is about to play, wherever in the app that is: full screen, the guide's
 * preview, a film, Multiview, a television being cast to or another player app.
 *
 * The radio listens. It plays on behind every screen, so it can't know which of them is about to open
 * a stream, and an account that allows one connection must never be asked for two. Main thread only.
 */
object VideoStarting {
    /** Set by the radio when it is first used; until then there is nobody to tell. */
    var listener: (() -> Unit)? = null

    fun announce() {
        listener?.invoke()
    }
}
