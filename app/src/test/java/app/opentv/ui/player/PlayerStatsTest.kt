/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */

package app.opentv.ui.player

import android.app.Application
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import app.opentv.diagnostics.HealthGrade
import app.opentv.diagnostics.LiveStats
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PlayerStatsTest {
    @get:Rule val screen = ComposeScreen()

    private val playing = LiveStats(
        channelId = 1, host = "", container = "", width = 1920, height = 1080, bitrateBps = 0, receivedBps = 0, linkBps = 0,
        bufferMillis = 0, deliveryPercent = 0, startupMillis = 0, watchedMillis = 0, stallCount = 0, stallMillis = 0, reconnects = 0,
        droppedFrames = 0, backwardJumps = 0, streamGaps = 0, lastError = null, vpn = false, transport = "", grade = HealthGrade.GOOD,
        struggling = false,
    )

    @Test
    fun `hidden statistics ignore the clock while changes in health still reach the player`() {
        val samples = mutableStateOf<LiveStats?>(playing)
        val stats = PlayerStats(samples)
        val visible = mutableStateOf(false)
        val renders = mutableListOf<Triple<Long?, HealthGrade?, Long?>>()
        screen.show {
            val display = Triple(stats.strugglingChannel, stats.grade, stats.overlay(visible.value)?.watchedMillis)
            SideEffect { renders.add(display) }
        }
        val before = renders.size
        repeat(5) {
            samples.value = playing.copy(watchedMillis = (it + 1) * 1000L)
            screen.settle()
        }
        assertThat(renders).hasSize(before)
        samples.value = playing.copy(struggling = true, grade = HealthGrade.POOR)
        screen.settle()
        assertThat(renders.last()).isEqualTo(Triple(1L, HealthGrade.POOR, null))
        samples.value = samples.value!!.copy(channelId = 2)
        screen.settle()
        assertThat(renders.last().first).isEqualTo(2L)
        visible.value = true
        screen.settle()
        assertThat(renders.last().third).isEqualTo(0L)
        samples.value = playing.copy(watchedMillis = 9000L)
        screen.settle()
        assertThat(renders.last()).isEqualTo(Triple(null, HealthGrade.GOOD, 9000L))
        samples.value = null
        screen.settle()
        assertThat(renders.last()).isEqualTo(Triple(null, null, null))
    }
}
