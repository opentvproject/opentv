/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.core.AppSettings
import app.opentv.ui.channels.GuidePreviewPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuidePreviewPolicyTest {
    @Test
    fun currentModeKeepsThePlayingChannel() {
        assertEquals(
            42L,
            GuidePreviewPolicy.channelId(
                AppSettings.GuidePreviewMode.CURRENT_CHANNEL,
                currentChannelId = 42L,
                highlightedChannelId = 99L,
            ),
        )
    }

    @Test
    fun currentModeFallsBackToHighlightBeforeFirstPlayback() {
        assertEquals(
            99L,
            GuidePreviewPolicy.channelId(
                AppSettings.GuidePreviewMode.CURRENT_CHANNEL,
                currentChannelId = 0L,
                highlightedChannelId = 99L,
            ),
        )
    }

    @Test
    fun highlightedModeFollowsBrowsing() {
        assertEquals(
            99L,
            GuidePreviewPolicy.channelId(
                AppSettings.GuidePreviewMode.HIGHLIGHTED_CHANNEL,
                currentChannelId = 42L,
                highlightedChannelId = 99L,
            ),
        )
    }

    @Test
    fun noChannelIsChosenBeforePlaybackOrGuideData() {
        assertNull(
            GuidePreviewPolicy.channelId(
                AppSettings.GuidePreviewMode.CURRENT_CHANNEL,
                currentChannelId = 0L,
                highlightedChannelId = null,
            ),
        )
    }

    @Test
    fun guideReturnSelectsTheRowContainingTheCurrentChannel() {
        assertEquals(
            1,
            GuidePreviewPolicy.returningRowIndex(
                currentChannelId = 42L,
                rowChannelIds = listOf(setOf(10L), setOf(42L), setOf(99L)),
            ),
        )
    }

    @Test
    fun guideReturnRecognizesAQualityVariantInItsParentRow() {
        assertEquals(
            1,
            GuidePreviewPolicy.returningRowIndex(
                currentChannelId = 43L,
                rowChannelIds = listOf(setOf(10L), setOf(42L, 43L), setOf(99L)),
            ),
        )
    }

    @Test
    fun guideReturnHasNoTargetWhenCurrentChannelIsNotVisible() {
        assertNull(
            GuidePreviewPolicy.returningRowIndex(
                currentChannelId = 42L,
                rowChannelIds = listOf(setOf(10L), setOf(99L)),
            ),
        )
    }

    @Test
    fun guideReturnFindsTheRowItWasChosenByWhenAnotherCopyIsOn() {
        val rows = listOf(setOf(10L), setOf(42L), setOf(99L))
        assertEquals(1, GuidePreviewPolicy.returningRowIndex(currentChannelId = 7L, chosenChannelId = 42L, rowChannelIds = rows))
        // What is on comes first.
        assertEquals(2, GuidePreviewPolicy.returningRowIndex(currentChannelId = 99L, chosenChannelId = 42L, rowChannelIds = rows))
        assertNull(GuidePreviewPolicy.returningRowIndex(currentChannelId = 0L, chosenChannelId = 0L, rowChannelIds = rows))
    }
}
