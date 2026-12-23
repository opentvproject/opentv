/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.HdHomeRunApi
import app.opentv.data.remote.LanBroadcast
import app.opentv.data.repo.CatalogRepository.SyncResult
import app.opentv.server.JellyfinTestServers.Companion.json
import app.opentv.server.JellyfinTestServers.Companion.page
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The channels of a tuner in the house, as the app keeps them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TunerCatalogTest {

    private val now = 1_800_000_000_000L
    private lateinit var db: OpenTvDatabase
    private lateinit var app: TestCatalog
    private var lineup = """[{"GuideNumber":"1","GuideName":"BBC ONE","URL":"http://127.0.0.1:5004/auto/v1"},
        {"GuideNumber":"7","GuideName":"Dave","URL":"http://127.0.0.1:5004/auto/v7"}]"""
    private val tuner = FakeHttpServer { request ->
        when (request.path) {
            "/discover.json" -> json("""{"FriendlyName":"HDHomeRun","DeviceID":"10A1B2C3"}""")
            "/lineup.json" -> json(lineup)
            else -> null!!
        }
    }

    /** The tuner answers a call over the network, unless a test has it out of reach. */
    private var audible = true

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        val http = OkHttpClient()
        app = TestCatalog(
            db, AppSettings.get(ApplicationProvider.getApplicationContext()),
            tuners = HdHomeRunApi(http, ask = { (if (audible) listOf(LanBroadcast.Answer("127.0.0.1", answer())) else emptyList()).asFlow() }),
        )
    }

    @After
    fun tearDown() {
        app.close()
        db.close()
        tuner.close()
    }

    private fun answer(): ByteArray {
        fun bytes(value: Int) = ByteBuffer.allocate(4).putInt(value).array()
        return HdHomeRunApi.Packets.pack(3, listOf(1 to bytes(1), 2 to bytes(0x10A1B2C3), 0x2A to tuner.url.toByteArray()))
    }

    private suspend fun save(url: String): Source {
        val id = db.sources().insert(Source(name = "Loft", kind = SourceKind.HDHOMERUN, url = url, serverId = "10A1B2C3"))
        return db.sources().byId(id)!!
    }

    /** Where nothing answers any more. "localhost" is this machine too, but by another name. */
    private fun oldAddress(): String = FakeHttpServer { null!! }.also { it.close() }.url.replace("127.0.0.1", "localhost")

    @Test
    fun `what it receives is one category, under the tuner's name`() = runBlocking<Unit> {
        val loft = save(tuner.url)
        assertThat(app.repository.syncLive(loft, now)).isEqualTo(SyncResult.Success(2, 0, 0))
        val category = db.categories().allByKind(StreamKind.LIVE).single()
        assertThat(category.name).isEqualTo("Loft")
        val channels = db.channels().forSource(loft.id)
        assertThat(channels.map { it.name }).containsExactly("BBC ONE", "Dave").inOrder()
        assertThat(channels.map { it.categoryId }.distinct()).containsExactly(category.id)

        // A new scan changes the list, not what the viewer has chosen.
        db.channels().setFavourite(channels.last().id, true)
        lineup = lineup.replace("Dave", "U&Dave").replace("\"1\"", "\"2\"")
        app.repository.syncLive(loft, now + 1)
        val later = db.channels().forSource(loft.id)
        assertThat(later.map { it.streamId }).containsExactly("2", "7")
        assertThat(later.single { it.streamId == "7" }.let { it.name to it.favourite }).isEqualTo("U&Dave" to true)
    }

    @Test
    fun `a tuner that was given another address is followed, and so is what was booked on it`() = runBlocking<Unit> {
        val loft = save(oldAddress())
        for (status in listOf(RecordingStatus.SCHEDULED, RecordingStatus.COMPLETED)) {
            db.recordings().insert(
                Recording(
                    sourceId = loft.id, channelId = 1, channelName = "BBC ONE", title = "News", filePath = "/$status",
                    streamUrl = "http://localhost:5004/auto/v1", status = status,
                ),
            )
        }
        assertThat(app.repository.syncLive(loft, now)).isEqualTo(SyncResult.Success(2, 0, 0))
        assertThat(db.sources().byId(loft.id)!!.url).isEqualTo(tuner.url)
        assertThat(db.recordings().all().associate { it.status to it.streamUrl }).containsExactly(
            RecordingStatus.SCHEDULED, "http://127.0.0.1:5004/auto/v1",
            RecordingStatus.COMPLETED, "http://localhost:5004/auto/v1",
        )
    }

    @Test
    fun `it is found again even when something else has its old address`() = runBlocking<Unit> {
        FakeHttpServer { page(200, "<html>A printer</html>") }.use { printer ->
            val loft = save(printer.url.replace("127.0.0.1", "localhost"))
            assertThat(app.repository.syncLive(loft, now)).isEqualTo(SyncResult.Success(2, 0, 0))
            assertThat(db.sources().byId(loft.id)!!.url).isEqualTo(tuner.url)
        }
    }

    @Test
    fun `one that can't be found keeps its channels, and the message says what to check`() = runBlocking<Unit> {
        val loft = save(tuner.url)
        app.repository.syncLive(loft, now)
        audible = false
        val lost = loft.copy(url = oldAddress())
        val failure = app.repository.syncLive(lost, now) as SyncResult.Failed
        assertThat(failure.reason).startsWith("Loft didn't answer. Check that the tuner is on")
        assertThat(db.channels().forSource(loft.id)).hasSize(2)
    }

    @Test
    fun `one that has never looked for channels says how to have it do so`() = runBlocking<Unit> {
        lineup = "[]"
        val failure = app.repository.syncLive(save(tuner.url), now) as SyncResult.Failed
        assertThat(failure.reason).isEqualTo("Loft has no channels yet. Open ${tuner.url} in a browser and let it scan for them.")
    }
}
