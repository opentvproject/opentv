/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import app.opentv.core.AppSettings.SkipMode
import app.opentv.data.model.SkipKind
import app.opentv.player.skip.SkipPlan
import app.opentv.player.skip.SkipSegment
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SkipControlTest {

    private val seeks = mutableListOf<Long>()
    private val control = SkipControl { seeks += it }.apply {
        plan = SkipPlan(listOf(SkipSegment(SkipKind.INTRO, 60_000, 120_000)), 45 * 60_000L)
    }

    private fun at(position: Long, now: Long = position, mode: SkipMode = SkipMode.ASK, playing: Boolean = true) =
        control.update(position, now, mode, playing)

    @Test
    fun `the button shows by itself for ten seconds, then only with the controls`() {
        at(59_000)
        assertThat(control.showing(withControls = true)).isFalse()
        at(60_000)
        assertThat(control.showing(withControls = false)).isTrue()
        at(71_000)
        assertThat(control.showing(withControls = false)).isFalse()
        assertThat(control.showing(withControls = true)).isTrue()
        at(119_000)
        assertThat(control.showing(withControls = true)).isFalse()
    }

    @Test
    fun `pressing it jumps to the end of the intro, once`() {
        at(60_000)

        assertThat(control.press()).isTrue()
        assertThat(control.press()).isFalse()
        assertThat(seeks).containsExactly(120_000L)
    }

    @Test
    fun `OK does nothing special when there is nothing to skip`() {
        at(10_000)
        assertThat(control.press()).isFalse()
        assertThat(seeks).isEmpty()
    }

    @Test
    fun `automatic skips once and can be undone`() {
        at(60_300, mode = SkipMode.AUTOMATIC)
        assertThat(seeks).containsExactly(120_000L)
        at(120_100, now = 60_900, mode = SkipMode.AUTOMATIC)
        assertThat(control.showing(withControls = false)).isTrue()

        // Undo goes back to the start of the intro, and this time it is left alone.
        assertThat(control.press()).isTrue()
        at(60_100, now = 61_500, mode = SkipMode.AUTOMATIC)
        at(60_600, now = 62_000, mode = SkipMode.AUTOMATIC)
        assertThat(seeks).containsExactly(120_000L, 60_000L).inOrder()
    }

    @Test
    fun `the way back is offered for a few seconds only`() {
        at(60_300, now = 0, mode = SkipMode.AUTOMATIC)
        at(121_000, now = SkipControl.UNDO_MILLIS - 1, mode = SkipMode.AUTOMATIC)
        assertThat(control.undoTo).isEqualTo(60_000L)
        at(127_000, now = SkipControl.UNDO_MILLIS, mode = SkipMode.AUTOMATIC)
        assertThat(control.undoTo).isNull()
        assertThat(control.showing(withControls = true)).isFalse()
    }

    @Test
    fun `nothing is skipped while paused, and nothing is offered when switched off`() {
        at(60_300, mode = SkipMode.AUTOMATIC, playing = false)
        assertThat(seeks).isEmpty()

        at(60_300, mode = SkipMode.OFF)
        assertThat(control.showing(withControls = true)).isFalse()
        assertThat(control.press()).isFalse()
    }

    @Test
    fun `the next episode starts afresh`() {
        at(60_300, mode = SkipMode.AUTOMATIC)
        control.reset()
        assertThat(control.undoTo).isNull()

        control.plan = SkipPlan(listOf(SkipSegment(SkipKind.INTRO, 60_000, 120_000)), 45 * 60_000L)
        at(60_300, now = 999_000, mode = SkipMode.AUTOMATIC)
        assertThat(seeks).containsExactly(120_000L, 120_000L)
    }
}
