/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.ui.channels.RecordActionPolicy
import app.opentv.ui.channels.RecordActionPolicy.ChannelAction
import app.opentv.ui.channels.RecordActionPolicy.ProgrammeAction
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What the guide and the player offer with recording switched on and off (#41). */
class RecordActionPolicyTest {

    private fun programme(
        enabled: Boolean,
        liveNow: Boolean = false,
        recordingThis: Boolean = false,
        isPast: Boolean = false,
        hasCatchup: Boolean = false,
    ) = RecordActionPolicy.programmeAction(enabled, liveNow, recordingThis, isPast, hasCatchup)

    @Test
    fun `switched on, the programme dialog is unchanged`() {
        assertThat(programme(true, liveNow = true, recordingThis = true)).isEqualTo(ProgrammeAction.STOP_RECORDING)
        assertThat(programme(true, liveNow = true)).isEqualTo(ProgrammeAction.RECORD_NOW)
        assertThat(programme(true, isPast = true, hasCatchup = true)).isEqualTo(ProgrammeAction.WATCH_FROM_START)
        assertThat(programme(true)).isEqualTo(ProgrammeAction.SCHEDULE_RECORDING)
        assertThat(programme(true, isPast = true)).isNull()
    }

    @Test
    fun `switched off, nothing in the programme dialog starts a recording`() {
        assertThat(programme(false, liveNow = true)).isNull()
        assertThat(programme(false)).isNull()
        assertThat(programme(false, isPast = true)).isNull()
        assertThat(RecordActionPolicy.offersSeriesLink(false)).isFalse()
        assertThat(RecordActionPolicy.offersSeriesLink(true)).isTrue()
    }

    @Test
    fun `switched off, catch-up and stopping still work`() {
        assertThat(programme(false, isPast = true, hasCatchup = true)).isEqualTo(ProgrammeAction.WATCH_FROM_START)
        assertThat(programme(false, liveNow = true, recordingThis = true)).isEqualTo(ProgrammeAction.STOP_RECORDING)
    }

    @Test
    fun `channel menu offers record only when switched on, stop always`() {
        assertThat(RecordActionPolicy.channelAction(recordingEnabled = true, recordingThis = false))
            .isEqualTo(ChannelAction.RECORD_NOW)
        assertThat(RecordActionPolicy.channelAction(recordingEnabled = false, recordingThis = false)).isNull()
        assertThat(RecordActionPolicy.channelAction(recordingEnabled = false, recordingThis = true))
            .isEqualTo(ChannelAction.STOP_RECORDING)
    }

    @Test
    fun `record button stays only while there is something to stop`() {
        assertThat(RecordActionPolicy.showsRecordButton(recordingEnabled = true, recordingThis = false)).isTrue()
        assertThat(RecordActionPolicy.showsRecordButton(recordingEnabled = false, recordingThis = false)).isFalse()
        assertThat(RecordActionPolicy.showsRecordButton(recordingEnabled = false, recordingThis = true)).isTrue()
    }
}
