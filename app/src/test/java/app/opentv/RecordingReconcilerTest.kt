/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.recording.RecordingLiveState
import app.opentv.recording.RecordingReconciler
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * A row left in RECORDING with no capture behind it made the guide act as if it were recording
 * for ever (no preview, "stop recording?" before every channel). These pin down which rows count
 * as leftovers and how they are closed.
 */
class RecordingReconcilerTest {

    private fun recording(
        id: Long,
        status: RecordingStatus = RecordingStatus.RECORDING,
        startedAt: Long = 1_000L,
        sizeBytes: Long = 0L,
    ) = Recording(
        id = id,
        channelId = 10,
        sourceId = 1,
        channelName = "Channel",
        title = "Programme",
        filePath = "/recordings/$id.ts",
        streamUrl = "http://example.invalid/$id.ts",
        startedAtMillis = startedAt,
        status = status,
        sizeBytes = sizeBytes,
    )

    @Test
    fun `a recording row nobody is capturing is an orphan`() {
        val orphans = RecordingReconciler.orphans(listOf(recording(1), recording(2))) { false }

        assertThat(orphans.map { it.id }).containsExactly(1L, 2L)
    }

    @Test
    fun `a recording that is really being captured is left alone`() {
        val orphans = RecordingReconciler.orphans(listOf(recording(1), recording(2))) { it == 2L }

        assertThat(orphans.map { it.id }).containsExactly(1L)
    }

    @Test
    fun `rows that are not in progress are never orphans`() {
        val rows = listOf(
            recording(1, RecordingStatus.SCHEDULED),
            recording(2, RecordingStatus.COMPLETED),
            recording(3, RecordingStatus.FAILED),
        )

        assertThat(RecordingReconciler.orphans(rows) { false }).isEmpty()
    }

    @Test
    fun `an interrupted recording that saved something becomes a finished recording`() {
        val resolution = RecordingReconciler.resolve(
            recording = recording(1, startedAt = 1_000L),
            bytesOnDisk = 5_000_000L,
            lastWriteMillis = 61_000L,
            nowMillis = 900_000L,
            interruptedMessage = "interrupted",
        )

        assertThat(resolution.status).isEqualTo(RecordingStatus.COMPLETED)
        assertThat(resolution.bytes).isEqualTo(5_000_000L)
        assertThat(resolution.error).isNull()
        // The end is when the file stopped growing, not when the app happened to be reopened.
        assertThat(resolution.endedAtMillis).isEqualTo(61_000L)
    }

    @Test
    fun `an interrupted recording that saved nothing is marked failed`() {
        val resolution = RecordingReconciler.resolve(
            recording = recording(1, sizeBytes = 4_000_000L),
            bytesOnDisk = 0L,
            lastWriteMillis = 0L,
            nowMillis = 900_000L,
            interruptedMessage = "interrupted",
        )

        // The file on the box is the truth, even if the database had an older, larger figure.
        assertThat(resolution.status).isEqualTo(RecordingStatus.FAILED)
        assertThat(resolution.bytes).isEqualTo(0L)
        assertThat(resolution.error).isEqualTo("interrupted")
        assertThat(resolution.endedAtMillis).isEqualTo(900_000L)
    }

    @Test
    fun `when the storage cannot be measured the last reported size decides`() {
        val saved = RecordingReconciler.resolve(recording(1, sizeBytes = 8_000_000L), -1L, 0L, 900_000L, "interrupted")
        val empty = RecordingReconciler.resolve(recording(2, sizeBytes = 0L), -1L, 0L, 900_000L, "interrupted")

        assertThat(saved.status).isEqualTo(RecordingStatus.COMPLETED)
        assertThat(saved.bytes).isEqualTo(8_000_000L)
        assertThat(empty.status).isEqualTo(RecordingStatus.FAILED)
    }

    @Test
    fun `an implausible file time falls back to now`() {
        // A box with no clock battery can stamp files in 1970 or in the future.
        val before = RecordingReconciler.resolve(recording(1, startedAt = 50_000L), 10L, 20_000L, 900_000L, "x")
        val after = RecordingReconciler.resolve(recording(1, startedAt = 50_000L), 10L, 950_000L, 900_000L, "x")

        assertThat(before.endedAtMillis).isEqualTo(900_000L)
        assertThat(after.endedAtMillis).isEqualTo(900_000L)
    }

    @Test
    fun `a capture is claimed from its start request until it is retired`() {
        val id = 987_654L
        assertThat(RecordingLiveState.isClaimed(id)).isFalse()

        RecordingLiveState.claim(id)
        RecordingLiveState.claim(id)
        assertThat(RecordingLiveState.isClaimed(id)).isTrue()
        assertThat(RecordingReconciler.orphans(listOf(recording(id)), RecordingLiveState::isClaimed)).isEmpty()

        RecordingLiveState.release(id)
        assertThat(RecordingLiveState.isClaimed(id)).isFalse()
        assertThat(RecordingReconciler.orphans(listOf(recording(id)), RecordingLiveState::isClaimed)).hasSize(1)
    }
}
