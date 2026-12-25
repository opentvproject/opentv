/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.os.Looper
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Programme
import app.opentv.data.model.SeriesRule
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.recording.RecurringRules
import app.opentv.testing.FakeHttpServer
import app.opentv.ui.EpgViewModel
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What pressing something in Settings → TV guide sets off in the rest of the app. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class EpgViewModelTest {

    private val app = RuntimeEnvironment.getApplication()
    private val graph get() = ServiceLocator.get(app)
    private val hour = 3_600_000L
    private val tonight = System.currentTimeMillis() + 5 * hour
    private val downloads = AtomicInteger()
    private val server = FakeHttpServer { downloads.incrementAndGet(); FakeHttpServer.Response(200, guide()) }

    @After
    fun tearDown() {
        server.close()
        ServiceLocator.resetForTests()
    }

    private fun guide(): String {
        val time = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        return """<tv><channel id="harbour"><display-name>Harbour One</display-name></channel>
            <programme channel="harbour" start="${time.format(Date(tonight))}" stop="${time.format(Date(tonight + hour))}">
            <title>Harbour Lights</title></programme></tv>"""
    }

    /** Lets everything run that waits for the main thread, until [done]. */
    private fun eventually(done: suspend () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (runBlocking { done() }) return
            assertWithMessage("in time").that(System.nanoTime()).isLessThan(end)
            Thread.sleep(10)
        }
    }

    /** A channel whose series is to be recorded, and the guide it goes by. */
    private suspend fun seriesOn(feed: EpgFeed): EpgFeed {
        val db = graph.database
        val source = db.sources().insert(Source(name = "P", kind = SourceKind.M3U, url = "http://127.0.0.1:1/list"))
        db.channels().upsertAll(
            listOf(
                Channel(
                    sourceId = source, streamId = "1", name = "Harbour One", displayName = "Harbour One", groupKey = "harbourone",
                    streamUrl = "http://127.0.0.1:1/1", logoUrl = null, categoryId = null, number = null, epgChannelId = "harbour",
                ),
            ),
        )
        val channel = db.channels().bySourceStream(source, "1")!!
        db.seriesRules().insert(
            SeriesRule(
                channelId = channel.id, channelName = "Harbour One", titleKey = RecurringRules.titleKey("Harbour Lights"),
                title = "Harbour Lights", createdAtMillis = 0,
            ),
        )
        // The provider's own guide would only fail to download.
        db.epgFeeds().insert(EpgFeed(name = "P (provider guide)", providerSourceId = source, enabled = false))
        return feed.copy(id = db.epgFeeds().insert(feed))
    }

    private suspend fun booked() = graph.database.recordings().scheduled().map { it.title }

    @Test
    fun `a guide switched back on is shown from disk, and its series are booked`() = runBlocking<Unit> {
        val feed = seriesOn(EpgFeed(name = "Free", url = server.url, enabled = false, lastSyncMillis = System.currentTimeMillis()))
        graph.database.programmes().upsertAll(
            listOf(
                Programme(
                    feedId = feed.id, epgChannelId = "harbour", title = "Harbour Lights",
                    startUtcMillis = tonight, endUtcMillis = tonight + hour,
                ),
            ),
        )
        graph.recordingEngine.rescanSeriesRules()
        assertThat(booked()).isEmpty()

        EpgViewModel(app).setEnabled(feed, true)
        eventually { booked() == listOf("Harbour Lights") }
        assertThat(downloads.get()).isEqualTo(0)
    }

    @Test
    fun `a guide with nothing on disk is downloaded, and its series are booked`() = runBlocking<Unit> {
        val feed = seriesOn(EpgFeed(name = "Free", url = server.url, enabled = false))
        EpgViewModel(app).setEnabled(feed, true)
        eventually { booked() == listOf("Harbour Lights") }
        assertThat(downloads.get()).isEqualTo(1)
    }

    @Test
    fun `what an old copy still lists is booked, though its download fails`() = runBlocking<Unit> {
        val feed = seriesOn(EpgFeed(name = "Free", url = "http://127.0.0.1:1/g", enabled = false, lastSyncMillis = 1))
        graph.database.programmes().upsertAll(
            listOf(
                Programme(
                    feedId = feed.id, epgChannelId = "harbour", title = "Harbour Lights",
                    startUtcMillis = tonight, endUtcMillis = tonight + hour,
                ),
            ),
        )
        EpgViewModel(app).setEnabled(feed, true)
        eventually { graph.database.epgFeeds().byId(feed.id)!!.lastFailed }
        eventually { booked() == listOf("Harbour Lights") }
    }
}
