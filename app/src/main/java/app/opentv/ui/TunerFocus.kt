/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester

/** Ask immediately. A target just scrolled into view may attach during the next layout pass. */
internal suspend fun FocusRequester.focusWhenReady(alreadyThere: () -> Boolean = { false }) {
    repeat(8) { attempt ->
        if (attempt > 0) withFrameNanos { }
        if (alreadyThere()) return
        // FocusRequester throws while its node is unattached. A successful handoff is final.
        try {
            requestFocus()
            return
        } catch (_: IllegalStateException) {
            // Not placed yet.
        }
    }
}
