/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.work

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.workDataOf
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Programme
import app.opentv.player.StreamsInUse
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** In Lite mode, the guide is not brought up to date over somebody's film. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class QuietTimeTest {
    private val graph get() = ServiceLocator.get(ApplicationProvider.getApplicationContext())
    private val player = Any()

    @Before
    fun setUp() {
        ServiceLocator.resetForTests()
        graph.settings.setLiteMode(true)
    }

    @After
    fun tearDown() {
        StreamsInUse.set(player, null)
        graph.settings.setLiteMode(false)
        ServiceLocator.resetForTests()
    }

    /** A guide that is switched on, with something in it until [hours] from now. */
    private fun guideFor(hours: Int, synced: Boolean = true) = runBlocking {
        val feed = graph.database.epgFeeds().insert(EpgFeed(name = "Mine", url = "http://127.0.0.1:9/guide.xml", lastSyncMillis = if (synced) 1L else 0L))
        val now = System.currentTimeMillis()
        graph.database.programmes().upsertAll(
            listOf(Programme(feedId = feed, epgChannelId = "harbour", startUtcMillis = now, endUtcMillis = now + hours * 3_600_000L, title = "News")),
        )
    }

    @Test
    fun `during playback an automatic update lets the viewer finish navigating without a retry`() = runTest {
        graph.settings.setLiteMode(false)
        guideFor(hours = 30)
        val recent = RecentInput { currentTime }
        play()
        QuietTime.await(graph, recent)
        recent.record()
        assertThat(SyncWorker.hadBetterWait(graph, 0, workDataOf(SyncWorker.KEY_BY_HAND to true), recent)).isFalse()
        assertThat(currentTime).isEqualTo(0)

        launch { delay(12_000); recent.record() }
        assertThat(SyncWorker.hadBetterWait(graph, 0, workDataOf(), recent)).isFalse()
        assertThat(currentTime).isEqualTo(12_000 + QuietTime.QUIET_MILLIS)
        QuietTime.await(graph, recent)
        assertThat(currentTime).isEqualTo(12_000 + QuietTime.QUIET_MILLIS)
    }

    @Test
    fun `a returning preview gets time to start before the first input arrives`() = runTest {
        graph.settings.setLiteMode(false)
        graph.settings.setAppMode(AppSettings.AppMode.TV)
        graph.settings.setGuidePreviewVideo(true)
        graph.settings.setResumeLastChannel(false)
        graph.settings.lastChannelId = 7L
        val recent = RecentInput { currentTime }
        QuietTime.await(graph, recent)
        assertThat(currentTime).isEqualTo(0)

        guideFor(hours = 30)
        assertThat(SyncWorker.hadBetterWait(graph, 0, workDataOf(), recent)).isFalse()
        assertThat(currentTime).isEqualTo(0)
        QuietTime.await(graph, recent)
        assertThat(currentTime).isEqualTo(QuietTime.QUIET_MILLIS)

        graph.settings.setGuidePreviewVideo(false)
        QuietTime.await(graph, recent)
        assertThat(currentTime).isEqualTo(QuietTime.QUIET_MILLIS)
    }

    @Test
    fun `even continuous input cannot hold up an update indefinitely`() = runTest {
        val recent = RecentInput { currentTime }
        play()
        recent.record()
        backgroundScope.launch {
            while (true) {
                delay(5_000)
                recent.record()
            }
        }
        recent.awaitPause()
        assertThat(currentTime).isEqualTo(RecentInput.MAX_WAIT_MILLIS)
    }

    @Test
    fun `no playback, no guide, a hidden guide, a short guide and a first download all start immediately`() = runTest {
        graph.settings.setLiteMode(false)
        val recent = RecentInput { currentTime }
        recent.record()
        play()
        QuietTime.await(graph, recent)
        guideFor(hours = 30)
        play(null)
        QuietTime.await(graph, recent)
        val id = graph.database.epgFeeds().enabled().single().id
        graph.database.epgFeeds().setEnabled(id, false)
        play()
        guideFor(hours = 1)
        QuietTime.await(graph, recent)
        graph.database.epgFeeds().setEnabled(id, true)
        guideFor(hours = 30, synced = false)
        QuietTime.await(graph, recent)
        assertThat(currentTime).isEqualTo(0)
    }

    private fun play(what: String? = "http://127.0.0.1:9/1") = StreamsInUse.set(player, what)

    @Test
    fun `an update waits while something plays, and in Lite mode only`() = runTest {
        guideFor(hours = 30)
        assertThat(QuietTime.isBusy(graph)).isFalse()
        play()
        assertThat(QuietTime.isBusy(graph)).isTrue()
        graph.settings.setLiteMode(false)
        assertThat(QuietTime.isBusy(graph)).isFalse()
    }

    @Test
    fun `a guide that is about to run out can't wait`() = runBlocking<Unit> {
        guideFor(hours = 3)
        play()
        assertThat(QuietTime.isBusy(graph)).isFalse()
    }

    @Test
    fun `without a guide there is none to run out`() = runBlocking<Unit> {
        play()
        assertThat(QuietTime.isBusy(graph)).isTrue()
    }

    @Test
    fun `the job in the background waits four times at most, and never for somebody who asked for it`() = runTest {
        guideFor(hours = 30)
        val none = workDataOf()
        assertThat(SyncWorker.hadBetterWait(graph, 0, none)).isFalse()
        play()
        assertThat(SyncWorker.hadBetterWait(graph, 0, none)).isTrue()
        assertThat(SyncWorker.hadBetterWait(graph, 3, none)).isTrue()
        assertThat(SyncWorker.hadBetterWait(graph, 4, none)).isFalse()
        assertThat(SyncWorker.hadBetterWait(graph, 0, workDataOf(SyncWorker.KEY_BY_HAND to true))).isFalse()
    }

    /** Lets what [QuietTime.await] asks the database come back, for which no virtual clock helps. */
    private fun TestScope.letItAsk(done: () -> Boolean = { false }) = repeat(40) {
        if (done()) return
        Thread.sleep(5)
        runCurrent()
    }

    @Test
    fun `a job that is due when the app opens lets the channel start first`() = runTest {
        guideFor(hours = 30)
        val waits = backgroundScope.async { SyncWorker.hadBetterWait(graph, 0, workDataOf()) }
        letItAsk()
        advanceTimeBy(QuietTime.QUIET_MILLIS - 1_000)
        assertThat(waits.isCompleted).isFalse()
        play()
        assertThat(waits.await()).isTrue()
    }

    @Test
    fun `the update at the start comes when nothing has played for a while`() = runTest {
        guideFor(hours = 30)
        play()
        var updated = false
        backgroundScope.launch { QuietTime.await(graph); updated = true }
        letItAsk()
        advanceTimeBy(600_000)
        assertThat(updated).isFalse()

        // On to the next channel: a moment with nothing playing is no rest.
        play(null)
        advanceTimeBy(QuietTime.QUIET_MILLIS - 1)
        play("http://127.0.0.1:9/2")
        advanceTimeBy(600_000)
        assertThat(updated).isFalse()

        play(null)
        advanceTimeBy(QuietTime.QUIET_MILLIS + 1)
        assertThat(updated).isTrue()
    }

    @Test
    fun `it comes after four hours all the same, or when Lite mode is switched off`() = runTest {
        guideFor(hours = 30)
        play()
        var updated = false
        backgroundScope.launch { QuietTime.await(graph); updated = true }
        letItAsk()
        advanceTimeBy(QuietTime.LONGEST_WAIT_MILLIS - 1_000)
        assertThat(updated).isFalse()
        advanceTimeBy(2_000)
        assertThat(updated).isTrue()

        updated = false
        backgroundScope.launch { QuietTime.await(graph); updated = true }
        letItAsk()
        graph.settings.setLiteMode(false)
        advanceTimeBy(QuietTime.QUIET_MILLIS + 1)
        assertThat(updated).isTrue()
    }

    @Test
    fun `it doesn't wait at all outside of Lite mode, or with an empty guide`() = runTest {
        play()
        guideFor(hours = 1)
        QuietTime.await(graph)
        assertThat(currentTime).isEqualTo(0)

        graph.settings.setLiteMode(false)
        guideFor(hours = 30)
        QuietTime.await(graph)
        assertThat(currentTime).isEqualTo(0)
    }
}
