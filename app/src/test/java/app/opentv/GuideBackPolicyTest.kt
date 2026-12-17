/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.ui.channels.GuideBackPolicy
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Back in the guide, and the way out of the app (#108).
 *
 * Back in full screen opens the guide, and Back in the guide went back to full screen, so on a
 * remote the two passed the viewer between them for ever and the app could not be left.
 */
class GuideBackPolicyTest {

    @Test
    fun `back in the guide returns to the last channel on a fresh visit`() {
        assertThat(GuideBackPolicy.resumesChannel(42L, overlayOpen = false, cameBackFromPlayer = false)).isTrue()
    }

    @Test
    fun `after backing out of full screen, back is left to the exit prompt`() {
        assertThat(GuideBackPolicy.resumesChannel(42L, overlayOpen = false, cameBackFromPlayer = true)).isFalse()
    }

    @Test
    fun `with nothing watched yet, back is left to the exit prompt`() {
        assertThat(GuideBackPolicy.resumesChannel(0L, overlayOpen = false, cameBackFromPlayer = false)).isFalse()
    }

    @Test
    fun `an open menu or prompt takes back first`() {
        assertThat(GuideBackPolicy.resumesChannel(42L, overlayOpen = true, cameBackFromPlayer = false)).isFalse()
    }

    @Test
    fun `player and guide never pass back between them for ever`() {
        // Simulate the remote: start in the guide with a channel watched before, press Back over
        // and over, and count how many presses it takes to reach the exit prompt.
        var inPlayer = false
        var cameBack = false
        var presses = 0
        while (presses < 10) {
            presses++
            if (inPlayer) {
                inPlayer = false
                cameBack = true
            } else if (GuideBackPolicy.resumesChannel(42L, overlayOpen = false, cameBackFromPlayer = cameBack)) {
                inPlayer = true
                cameBack = false
            } else {
                break
            }
        }
        assertThat(presses).isAtMost(3)
    }
}
