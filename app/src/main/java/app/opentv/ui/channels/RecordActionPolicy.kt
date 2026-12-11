/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

/**
 * Which record actions the guide, the channel menu and the player offer, given whether the
 * recording feature is switched on. Kept outside Compose so the contract is unit-testable.
 *
 * Switched off, nothing that starts a recording is offered. Stopping one always is: a capture
 * that is somehow still running must never be left without a way to end it.
 */
internal object RecordActionPolicy {

    /** The main action of the dialog for one programme in the guide. */
    enum class ProgrammeAction { STOP_RECORDING, RECORD_NOW, WATCH_FROM_START, SCHEDULE_RECORDING }

    fun programmeAction(
        recordingEnabled: Boolean,
        liveNow: Boolean,
        recordingThis: Boolean,
        isPast: Boolean,
        hasCatchup: Boolean,
    ): ProgrammeAction? = when {
        liveNow && recordingThis -> ProgrammeAction.STOP_RECORDING
        liveNow -> ProgrammeAction.RECORD_NOW.takeIf { recordingEnabled }
        isPast && hasCatchup -> ProgrammeAction.WATCH_FROM_START
        !isPast -> ProgrammeAction.SCHEDULE_RECORDING.takeIf { recordingEnabled }
        else -> null
    }

    /** Whether "Record series" is offered (programme dialog and channel menu). */
    fun offersSeriesLink(recordingEnabled: Boolean): Boolean = recordingEnabled

    /** The record entry of the channel menu (held OK / long press on a channel). */
    enum class ChannelAction { STOP_RECORDING, RECORD_NOW }

    fun channelAction(recordingEnabled: Boolean, recordingThis: Boolean): ChannelAction? = when {
        recordingThis -> ChannelAction.STOP_RECORDING
        recordingEnabled -> ChannelAction.RECORD_NOW
        else -> null
    }

    /** Whether the one-press record/stop button (guide preview pane, player bar) is shown. */
    fun showsRecordButton(recordingEnabled: Boolean, recordingThis: Boolean): Boolean =
        recordingEnabled || recordingThis
}
