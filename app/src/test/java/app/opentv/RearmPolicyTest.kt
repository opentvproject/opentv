/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.recording.RearmPolicy
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Re-arming bookings after a launch or after recording is switched back on (#41). */
class RearmPolicyTest {

    private val now = 1_000_000L

    private fun booking(id: Long, start: Long, end: Long) = Recording(
        id = id,
        channelId = 10,
        sourceId = 1,
        channelName = "Channel",
        title = "Programme",
        filePath = "/recordings/$id.ts",
        streamUrl = "http://example.invalid/1.ts",
        scheduledStartMillis = start,
        scheduledEndMillis = end,
        status = RecordingStatus.SCHEDULED,
    )

    @Test
    fun `a future booking is armed for its start`() {
        val plan = RearmPolicy.plan(listOf(booking(1, now + 60_000, now + 120_000)), now)
        assertThat(plan.arm).containsExactly(1L to now + 60_000)
        assertThat(plan.missed).isEmpty()
    }

    @Test
    fun `a booking that is on now fires straight away`() {
        val plan = RearmPolicy.plan(listOf(booking(2, now - 60_000, now + 60_000)), now)
        assertThat(plan.arm).containsExactly(2L to now + RearmPolicy.DUE_DELAY_MILLIS)
        assertThat(plan.missed).isEmpty()
    }

    @Test
    fun `a booking whose slot is over is missed, never armed`() {
        val plan = RearmPolicy.plan(
            listOf(
                booking(3, now - 120_000, now - 60_000),
                booking(4, now - 60_000, now),
                booking(5, now + 60_000, now + 120_000),
            ),
            now,
        )
        assertThat(plan.missed).containsExactly(3L, 4L)
        assertThat(plan.arm.map { it.first }).containsExactly(5L)
    }

    @Test
    fun `retry starts nothing while recording is off`() {
        fun retry(enabled: Boolean, start: Long, end: Long) =
            RearmPolicy.retry(enabled, start, end, now, leadMillis = 20_000)

        assertThat(retry(true, now + 60_000, now + 120_000)).isEqualTo(RearmPolicy.Retry.REARM)
        assertThat(retry(true, now - 60_000, now + 60_000)).isEqualTo(RearmPolicy.Retry.START_NOW)
        assertThat(retry(true, now - 60_000, 0)).isEqualTo(RearmPolicy.Retry.START_NOW)
        assertThat(retry(true, now - 120_000, now - 60_000)).isEqualTo(RearmPolicy.Retry.NONE)
        assertThat(retry(false, now + 60_000, now + 120_000)).isEqualTo(RearmPolicy.Retry.NONE)
        assertThat(retry(false, now - 60_000, now + 60_000)).isEqualTo(RearmPolicy.Retry.NONE)
    }
}
