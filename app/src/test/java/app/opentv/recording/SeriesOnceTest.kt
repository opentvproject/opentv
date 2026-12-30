/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import android.app.Application
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Programme
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.SeriesRule
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A series is recorded, and each episode of it once: however many guides have it, whenever they are
 * refreshed, and also when they change their mind about the time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SeriesOnceTest {

    private val app = RuntimeEnvironment.getApplication()
    private val graph get() = ServiceLocator.get(app)
    private val recordings get() = graph.database.recordings()
    private val now = System.currentTimeMillis()

    /** Tonight's episode begins in five hours. */
    private val tonight = now + 5 * HOUR
    private val paddingAsBefore = graph.settings.let { it.recordPadStartMinutes.value to it.recordPadEndMinutes.value }
    private var rule = 0L
    private lateinit var channel: Channel

    @Before
    fun setUp() = runBlocking<Unit> {
        val db = graph.database
        db.sources().insert(Source(id = 1, name = "P", kind = SourceKind.M3U, url = "http://127.0.0.1:1/list"))
        db.epgFeeds().insert(EpgFeed(id = MINE, name = "Mine", url = "http://127.0.0.1:1/mine"))
        db.epgFeeds().insert(EpgFeed(id = FREE, name = "Free", url = "http://127.0.0.1:1/free", builtIn = true))
        db.channels().upsertAll(
            listOf(
                Channel(
                    sourceId = 1, streamId = "1", name = "Harbour One", displayName = "Harbour One", groupKey = "harbourone",
                    streamUrl = "http://127.0.0.1:1/1", logoUrl = null, categoryId = null, number = null, epgChannelId = "harbour",
                ),
            ),
        )
        channel = db.channels().bySourceStream(1, "1")!!
        // The free guide knows the channel by another name.
        db.channels().setMatchedEpgIds(listOf(channel.id to "Harbour.One"))
        channel = db.channels().byId(channel.id)!!
        rule = db.seriesRules().insert(
            SeriesRule(
                channelId = channel.id, channelName = "Harbour One", titleKey = RecurringRules.titleKey("Harbour Lights"),
                title = "Harbour Lights", createdAtMillis = 0,
            ),
        )
    }

    @After
    fun tearDown() {
        graph.settings.setRecordPadding(paddingAsBefore.first, paddingAsBefore.second)
        ServiceLocator.resetForTests()
    }

    private fun episode(guide: Long, start: Long, length: Long = HOUR, id: String = if (guide == MINE) "harbour" else "Harbour.One") =
        Programme(feedId = guide, epgChannelId = id, title = "Harbour Lights", startUtcMillis = start, endUtcMillis = start + length)

    /** The guides are refreshed, and this is all that is in them now. */
    private suspend fun guidesSay(vararg episodes: Programme) {
        val programmes = graph.database.programmes()
        listOf(MINE, FREE).forEach { programmes.deleteForFeed(it) }
        programmes.upsertAll(episodes.toList())
        graph.recordingEngine.rescanSeriesRules()
    }

    /** An hour from [start] on, as it was booked, and what has become of it. */
    private suspend fun recorded(start: Long, status: RecordingStatus) = recordings.insert(
        Recording(
            channelId = channel.id, sourceId = 1, channelName = "Harbour One", title = "Harbour Lights",
            filePath = "/nowhere/$start.ts", streamUrl = "http://127.0.0.1:1/1", userAgent = "Test/1",
            scheduledStartMillis = start - early, scheduledEndMillis = start + HOUR + late, status = status, seriesRuleId = rule,
        ),
    )

    private val early get() = graph.settings.recordPadStartMinutes.value * MINUTE
    private val late get() = graph.settings.recordPadEndMinutes.value * MINUTE

    /** What is going to be recorded: when each of the programmes begins, in minutes from tonight's time. */
    private suspend fun booked() = recordings.scheduled().map { (it.scheduledStartMillis + early - tonight) / MINUTE }

    private suspend fun all() = recordings.all().map { it.status }

    @Test
    fun `a guide that is refreshed in the middle of an episode doesn't record it a second time`() = runBlocking<Unit> {
        recorded(now - 20 * MINUTE, RecordingStatus.RECORDING)
        guidesSay(episode(MINE, now - 20 * MINUTE))
        assertThat(all()).containsExactly(RecordingStatus.RECORDING)
        // Nor if it now has it a little later, or if another one does.
        guidesSay(episode(MINE, now - 15 * MINUTE), episode(FREE, now - 25 * MINUTE))
        assertThat(all()).containsExactly(RecordingStatus.RECORDING)
        guidesSay(episode(MINE, now + 5 * MINUTE))
        assertThat(all()).containsExactly(RecordingStatus.RECORDING)
    }

    @Test
    fun `nor does it begin one again that was stopped`() = runBlocking<Unit> {
        recorded(now - 20 * MINUTE, RecordingStatus.COMPLETED)
        guidesSay(episode(MINE, now - 20 * MINUTE))
        assertThat(all()).containsExactly(RecordingStatus.COMPLETED)
    }

    @Test
    fun `the rest of one that failed, and of one that nobody knew of, is recorded`() = runBlocking<Unit> {
        recorded(now - 20 * MINUTE, RecordingStatus.FAILED)
        guidesSay(episode(MINE, now - 20 * MINUTE))
        assertThat(all()).containsExactly(RecordingStatus.FAILED, RecordingStatus.RECORDING)
        guidesSay(episode(MINE, now - 20 * MINUTE))
        assertThat(all()).containsExactly(RecordingStatus.FAILED, RecordingStatus.RECORDING)
    }

    @Test
    fun `whoever asks for a series again gets the episode that is on, once`() = runBlocking<Unit> {
        val on = episode(MINE, now - 20 * MINUTE)
        val tomorrow = episode(MINE, tonight + DAY)
        repeat(2) {
            assertThat(graph.recordingEngine.recordSeries(channel, on, listOf(on, tomorrow))).isEqualTo(rule)
            assertThat(all()).containsExactly(RecordingStatus.RECORDING, RecordingStatus.SCHEDULED)
        }
        recordings.setStatus(recordings.active().single().id, RecordingStatus.COMPLETED)
        graph.recordingEngine.recordSeries(channel, on, listOf(on, tomorrow))
        assertThat(all()).containsExactly(RecordingStatus.COMPLETED, RecordingStatus.RECORDING, RecordingStatus.SCHEDULED)
    }

    @Test
    fun `two guides that are some minutes apart make one recording`() = runBlocking<Unit> {
        guidesSay(episode(MINE, tonight), episode(FREE, tonight + 5 * MINUTE))
        assertThat(booked()).containsExactly(0L)
        // Also when both know the channel by the same name.
        guidesSay(episode(MINE, tonight), episode(FREE, tonight + 5 * MINUTE, id = "harbour"))
        assertThat(booked()).containsExactly(0L)
    }

    @Test
    fun `and so do two short episodes in one of them that are a long one in the other`() = runBlocking<Unit> {
        val half = HOUR / 2
        guidesSay(episode(MINE, tonight, half), episode(MINE, tonight + half, half), episode(FREE, tonight))
        assertThat(booked()).containsExactly(0L, 30L)
    }

    @Test
    fun `a guide that reaches further books what the first one doesn't know yet`() = runBlocking<Unit> {
        guidesSay(episode(MINE, tonight), *Array(4) { episode(FREE, tonight + it * DAY + 5 * MINUTE) })
        assertThat(booked()).containsExactly(0L, 1445L, 2885L, 4325L).inOrder()

        // The next day the first guide has another one, and that is the time it goes by from then on.
        guidesSay(episode(MINE, tonight), episode(MINE, tonight + DAY), *Array(4) { episode(FREE, tonight + it * DAY + 5 * MINUTE) })
        assertThat(booked()).containsExactly(0L, 1440L, 2885L, 4325L).inOrder()
    }

    @Test
    fun `a booking moves with the guide`() = runBlocking<Unit> {
        guidesSay(episode(MINE, tonight), episode(MINE, tonight + DAY))
        guidesSay(episode(MINE, tonight + 10 * MINUTE), episode(MINE, tonight + DAY))
        assertThat(booked()).containsExactly(10L, 1440L).inOrder()
        // What the guide doesn't have for the moment stays as it is.
        guidesSay(episode(MINE, tonight + DAY))
        assertThat(booked()).containsExactly(10L, 1440L).inOrder()
        // At another time of the day it is another airing.
        guidesSay(episode(MINE, tonight + 3 * HOUR))
        assertThat(booked()).containsExactly(10L, 180L, 1440L).inOrder()
    }

    @Test
    fun `a booking follows the padding`() = runBlocking<Unit> {
        guidesSay(episode(MINE, tonight))
        graph.settings.setRecordPadding(startMinutes = 10, endMinutes = 20)
        guidesSay(episode(MINE, tonight))
        val booking = recordings.scheduled().single()
        assertThat(booking.scheduledStartMillis).isEqualTo(tonight - 10 * MINUTE)
        assertThat(booking.scheduledEndMillis).isEqualTo(tonight + HOUR + 20 * MINUTE)
    }

    @Test
    fun `episodes one after the other are all recorded, however long the padding`() = runBlocking<Unit> {
        for (length in listOf(10L, 30L)) for ((before, after) in listOf(0 to 0, 1 to 5, 10 to 10, 30 to 60)) {
            recordings.all().forEach { recordings.delete(it.id) }
            graph.settings.setRecordPadding(before, after)
            fun evening(episodes: Int) = Array(episodes) { episode(MINE, tonight + it * length * MINUTE, length * MINUTE) }
            guidesSay(*evening(3))
            assertThat(booked()).containsExactly(0L, length, 2 * length).inOrder()

            // The first one is being recorded, and the guide learns of another.
            recordings.setStatus(recordings.scheduled().first().id, RecordingStatus.RECORDING)
            guidesSay(*evening(4))
            assertThat(booked()).containsExactly(length, 2 * length, 3 * length).inOrder()

            // It is over.
            recordings.setStatus(recordings.active().single().id, RecordingStatus.COMPLETED)
            guidesSay(*evening(5).drop(1).toTypedArray())
            assertThat(booked()).containsExactly(length, 2 * length, 3 * length, 4 * length).inOrder()
            assertThat(recordings.all()).hasSize(5)
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
        const val MINE = 1L
        const val FREE = 2L
    }
}
