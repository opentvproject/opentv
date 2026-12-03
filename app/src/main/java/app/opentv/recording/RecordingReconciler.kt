/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus

/**
 * Decides what to do with a recording row that still says "recording" although nothing is
 * capturing it.
 *
 * The guide treats any RECORDING row as a live capture holding the provider connection: it turns
 * the channel preview off and asks before opening a live channel. So a row that is left in that
 * state by mistake — the app was killed mid-capture, or the final status write was lost — makes
 * the app behave as if it were recording forever, until the user deletes the recording. This is
 * the one place that spots such rows and says how to close them, kept free of Android and the
 * database so it can be tested on its own.
 */
internal object RecordingReconciler {

    /** How an orphaned row should be closed. */
    data class Resolution(
        val id: Long,
        val status: RecordingStatus,
        val bytes: Long,
        val endedAtMillis: Long,
        val error: String?,
    )

    /**
     * The rows in [active] (those marked RECORDING) that no capture owns. [isCapturing] is the
     * in-process truth — see [RecordingLiveState.isClaimed] — so a recording that really is
     * running is never touched, however long ago it started.
     */
    fun orphans(active: List<Recording>, isCapturing: (Long) -> Boolean): List<Recording> =
        active.filter { it.status == RecordingStatus.RECORDING && !isCapturing(it.id) }

    /**
     * Close an orphaned [recording]. Whatever was captured before the interruption is kept: if
     * there are bytes, the row becomes a finished (if short) recording the user can play, exactly
     * as if they had stopped it themselves. Only a capture that saved nothing is marked failed.
     *
     * [bytesOnDisk] is the file's real size, or negative when the storage can't cheaply say (NAS,
     * USB) — then the size the capture last reported to the database is the best we have.
     * [lastWriteMillis] is when the file was last written (0 if unknown) and gives a truer end
     * time than "now", which could be days after the capture actually died.
     */
    fun resolve(
        recording: Recording,
        bytesOnDisk: Long,
        lastWriteMillis: Long,
        nowMillis: Long,
        interruptedMessage: String,
    ): Resolution {
        val bytes = if (bytesOnDisk >= 0) bytesOnDisk else recording.sizeBytes.coerceAtLeast(0)
        val ok = bytes > 0
        val endedAt = lastWriteMillis
            .takeIf { it > 0 && it >= recording.startedAtMillis && it <= nowMillis }
            ?: nowMillis
        return Resolution(
            id = recording.id,
            status = if (ok) RecordingStatus.COMPLETED else RecordingStatus.FAILED,
            bytes = bytes,
            endedAtMillis = endedAt,
            error = if (ok) null else interruptedMessage,
        )
    }
}
