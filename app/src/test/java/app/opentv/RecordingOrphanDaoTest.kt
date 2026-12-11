/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The guide's "a recording is in progress" state is the set of RECORDING rows. Closing a leftover
 * row must empty that set, and must not disturb a row that has already moved on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RecordingOrphanDaoTest {
    private lateinit var database: OpenTvDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            OpenTvDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun recording(status: RecordingStatus) = Recording(
        channelId = 10,
        sourceId = 1,
        channelName = "Channel",
        title = "Programme",
        filePath = "/recordings/programme.ts",
        streamUrl = "http://example.invalid/1.ts",
        startedAtMillis = 1_000L,
        status = status,
    )

    @Test
    fun `closing a leftover row ends the in-progress state and keeps the recording`() {
        runBlocking {
            val dao = database.recordings()
            val id = dao.insert(recording(RecordingStatus.RECORDING))
            assertThat(dao.observeActive().first()).hasSize(1)

            val changed = dao.closeOrphan(id, RecordingStatus.COMPLETED, endedAt = 61_000L, bytes = 5_000L, error = null)

            assertThat(changed).isEqualTo(1)
            assertThat(dao.observeActive().first()).isEmpty()
            val row = dao.byId(id)!!
            assertThat(row.status).isEqualTo(RecordingStatus.COMPLETED)
            assertThat(row.sizeBytes).isEqualTo(5_000L)
            assertThat(row.endedAtMillis).isEqualTo(61_000L)
            assertThat(row.filePath).isEqualTo("/recordings/programme.ts")
        }
    }

    @Test
    fun `a row that already finished or is still booked is not touched`() {
        runBlocking {
            val dao = database.recordings()
            val done = dao.insert(recording(RecordingStatus.COMPLETED))
            val booked = dao.insert(recording(RecordingStatus.SCHEDULED))

            assertThat(dao.closeOrphan(done, RecordingStatus.FAILED, 9L, 0L, "interrupted")).isEqualTo(0)
            assertThat(dao.closeOrphan(booked, RecordingStatus.FAILED, 9L, 0L, "interrupted")).isEqualTo(0)

            assertThat(dao.byId(done)!!.status).isEqualTo(RecordingStatus.COMPLETED)
            assertThat(dao.byId(booked)!!.status).isEqualTo(RecordingStatus.SCHEDULED)
        }
    }

    @Test
    fun `a missed booking is closed with its reason, and a started one is left alone`() {
        runBlocking {
            val dao = database.recordings()
            val booked = dao.insert(recording(RecordingStatus.SCHEDULED))
            val started = dao.insert(recording(RecordingStatus.RECORDING))

            assertThat(dao.closeMissed(booked, endedAt = 9_000L, error = "Missed")).isEqualTo(1)
            assertThat(dao.closeMissed(started, endedAt = 9_000L, error = "Missed")).isEqualTo(0)

            val row = dao.byId(booked)!!
            assertThat(row.status).isEqualTo(RecordingStatus.FAILED)
            assertThat(row.error).isEqualTo("Missed")
            assertThat(row.endedAtMillis).isEqualTo(9_000L)
            assertThat(dao.byId(started)!!.status).isEqualTo(RecordingStatus.RECORDING)
        }
    }
}
