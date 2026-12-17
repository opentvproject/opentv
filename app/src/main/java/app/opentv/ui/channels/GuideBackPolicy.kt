/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

/**
 * What Back does in the Live TV guide. Pure, so it can be tested without Compose.
 *
 * Back in the guide goes back to the channel last watched, which is the quick way back to full
 * screen after a look round the guide. But Back in full screen comes to the guide, so if that
 * always held the two passed the viewer between them for ever and there was no way out of the
 * app with the remote (#108). So once the viewer has just backed out of full screen, Back in the
 * guide is left to the shell, which asks whether to leave the app.
 */
internal object GuideBackPolicy {
    fun resumesChannel(
        currentChannelId: Long,
        overlayOpen: Boolean,
        cameBackFromPlayer: Boolean,
    ): Boolean = currentChannelId > 0L && !overlayOpen && !cameBackFromPlayer
}
