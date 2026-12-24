/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

/** The right to make sound, which every app on the device has to share. */
interface SoundFocus {
    enum class Change {
        GAINED,

        /** For good: another app plays now. */
        LOST,

        /** For a while: a call, an alarm, spoken directions. */
        INTERRUPTED,

        /** Something short is being said over us. */
        QUIETER,
    }

    var onChange: (Change) -> Unit

    /** False when it can't be had now, during a call for one. */
    fun request(): Boolean
    fun release()
}
