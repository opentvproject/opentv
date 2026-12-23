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
import app.opentv.data.model.Channel
import app.opentv.data.model.Download
import app.opentv.data.model.DownloadStatus
import app.opentv.data.model.Movie
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.SkipKind
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.server.ServerSkip
import app.opentv.data.repo.server.ServerNotes
import app.opentv.player.StreamsInUse
import app.opentv.server.JellyfinTestServers.Companion.TOKEN
import app.opentv.server.JellyfinTestServers.Companion.USER
import app.opentv.server.JellyfinTestServers.Companion.calls
import app.opentv.server.JellyfinTestServers.Companion.channel
import app.opentv.server.JellyfinTestServers.Companion.done
import app.opentv.server.JellyfinTestServers.Companion.json
import app.opentv.server.JellyfinTestServers.Companion.status
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the player, the recorder and other apps are given for something on a media server. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class MediaServersTest {

    @get:Rule
    val servers = JellyfinTestServers()

    private lateinit var db: OpenTvDatabase
    private lateinit var app: TestCatalog
    private lateinit var server: FakeHttpServer
    private lateinit var home: Source

    /** How many times a channel has been opened, which is part of the address it is given. */
    private var tuned = 0
    private var busy = false
    private var silent = false
    private var refuses = false

    private val converted = "/videos/f1/master.m3u8?PlaySessionId=play-film&ApiKey=$TOKEN"

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        app = TestCatalog(db, AppSettings.get(ApplicationProvider.getApplicationContext()))
        server = servers.start { call, _ ->
            when {
                busy -> status(500)
                refuses -> status(401)
                call == "POST /Items/c1/PlaybackInfo" -> {
                    tuned++
                    json(
                        """{"MediaSources":[{"Id":"src-1","Container":"ts","SupportsDirectStream":true,"LiveStreamId":"tuner_$tuned"}],
                            "PlaySessionId":"play-$tuned"}""",
                    )
                }
                call == "POST /Items/f1/PlaybackInfo" -> {
                    if (silent) Thread.sleep(20_000)
                    json("""{"MediaSources":[{"Id":"f1","Container":"mkv","TranscodingUrl":"$converted"}],"PlaySessionId":"play-film"}""")
                }
                call == "GET /MediaSegments/f1" -> json("""{"Items":[{"Type":"Intro","StartTicks":100000000,"EndTicks":700000000}]}""")
                call == "POST /LiveStreams/Close" -> done()
                else -> null
            }
        }
        val id = db.sources().insert(
            Source(name = "Attic", kind = SourceKind.JELLYFIN, url = server.url, authToken = TOKEN, serverUserId = USER, serverId = "abc"),
        )
        home = db.sources().byId(id)!!
    }

    @After
    fun tearDown() {
        StreamsInUse.set(this, null)
        app.close()
        db.close()
    }

    private suspend fun film(url: String = "${server.url}/Videos/f1/stream.mkv?static=true&mediaSourceId=f1"): String {
        db.movies().upsertAll(
            listOf(
                Movie(
                    sourceId = home.id, streamId = "f1", name = "Harbour Film", categoryId = null, posterUrl = null, rating = null,
                    year = null, plot = null, durationSeconds = 6000, containerExtension = "mkv", streamUrl = url,
                ),
            ),
        )
        return "movie:${db.movies().all().single { it.streamId == "f1" }.id}"
    }

    private suspend fun saved(channel: Channel = channel("c1").copy(sourceId = home.id, streamUrl = "${server.url}/LiveTv/Channels/c1")): Channel {
        db.channels().upsertAll(listOf(channel))
        return db.channels().forSource(home.id).single()
    }

    private suspend fun until(condition: suspend () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(20) }

    // ---- Signing in again ----

    @Test
    fun `a server that turns the login down is marked until the user has signed in again`() = runBlocking<Unit> {
        refuses = true
        assertThat(runCatching { app.repository.served(saved(), home)!!.open(converted = false, afresh = false) }.isFailure).isTrue()
        assertThat(app.servers.signedOut.value).containsExactly(home.id)

        // Another name is not another login.
        app.repository.sourceEdited(home, home.copy(name = "Upstairs"))
        assertThat(app.servers.signedOut.value).containsExactly(home.id)
        app.repository.sourceEdited(home, home.copy(authToken = "newer"))
        assertThat(app.servers.signedOut.value).isEmpty()
    }

    @Test
    fun `the mark is still there after the app was closed`() = runBlocking<Unit> {
        refuses = true
        assertThat(runCatching { app.servers.ask(home) { playback(it, "f1") } }.isFailure).isTrue()
        val later = app.startServers()
        until { later.signedOut.value == setOf(home.id) }

        refuses = false
        later.ask(home) { playback(it, "f1") }
        assertThat(later.signedOut.value).isEmpty()
        val evenLater = app.startServers()
        delay(300)
        assertThat(evenLater.signedOut.value).isEmpty()
    }

    @Test
    fun `what one person has watched isn't held against the next`() = runBlocking<Unit> {
        val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
        val note = ServerNotes.Note(profileId = 2, played = setOf("movie:1"), untold = setOf("movie:2"), open = setOf("http://open"))
        app.notes.change(home.id) { note }
        settings.setVodSyncedAtMillis(home.id, 99)
        app.repository.sourceEdited(home, home.copy(authToken = "newer"))
        assertThat(app.notes.of(home.id)).isEqualTo(note)
        assertThat(settings.vodSyncedAtMillis(home.id)).isEqualTo(99)

        app.repository.sourceEdited(home, home.copy(authToken = "theirs", serverUserId = "someone-else"))
        assertThat(app.notes.of(home.id)).isEqualTo(ServerNotes.Note(open = setOf("http://open")))
        assertThat(settings.vodSyncedAtMillis(home.id)).isEqualTo(0)
    }

    // ---- Live TV ----

    @Test
    fun `a channel on screen and being recorded takes one tuner`() = runBlocking<Unit> {
        val channel = saved()
        val watching = app.repository.served(channel, home)!!
        val url = watching.open(converted = false, afresh = false)!!.url
        StreamsInUse.set(this@MediaServersTest, url)
        val recording = app.repository.served(
            Recording(
                sourceId = home.id, channelId = 99, channelName = "BBC One", title = "News", filePath = "/x.ts",
                streamUrl = channel.streamUrl, status = RecordingStatus.SCHEDULED,
            ),
        )!!
        assertThat(recording.open(converted = false, afresh = false)!!.url).isEqualTo(url)
        assertThat(tuned).isEqualTo(1)

        // The stream breaks off. Whoever notices first has it opened again, for both.
        val again = recording.open(converted = false, afresh = true)!!.url
        assertThat(again).isNotEqualTo(url)
        assertThat(watching.open(converted = false, afresh = true)!!.url).isEqualTo(again)
        assertThat(tuned).isEqualTo(2)
    }

    @Test
    fun `a recording of a channel the server no longer has says so`() = runBlocking<Unit> {
        val gone = Recording(
            sourceId = home.id, channelId = 1, channelName = "BBC One", title = "News", filePath = "/x.ts",
            streamUrl = "${server.url}/LiveTv/Channels/gone", status = RecordingStatus.SCHEDULED,
        )
        assertThat(runCatching { app.repository.served(gone) }.exceptionOrNull())
            .hasMessageThat().isEqualTo("Attic doesn't have this channel any more.")
        // An ordinary provider's address plays as it is.
        val panel = db.sources().insert(Source(name = "P", kind = SourceKind.XTREAM, url = "http://panel"))
        assertThat(app.repository.served(gone.copy(sourceId = panel, streamUrl = "http://panel/live/u/p/1.ts"))).isNull()
    }

    @Test
    fun `why a channel won't open is said in the server's name`() = runBlocking<Unit> {
        val stream = app.repository.served(saved(), home)!!
        busy = true
        assertThat(runCatching { stream.open(converted = false, afresh = false) }.exceptionOrNull())
            .hasMessageThat().isEqualTo("Attic couldn't open BBC One. Its tuners may all be in use.")
    }

    @Test
    fun `what the app left open when it was killed is closed before anything else is opened`() = runBlocking<Unit> {
        val url = app.repository.served(saved(), home)!!.open(converted = false, afresh = false)!!.url
        StreamsInUse.set(this@MediaServersTest, url)
        until { app.notes.of(home.id).open == setOf(url) }
        val note = app.notes.of(home.id)

        // The next run of the app, with the note the last one left.
        TestCatalog(db, AppSettings.get(ApplicationProvider.getApplicationContext())).use { later ->
            later.notes.change(home.id) { note }
            later.repository.served(saved(), home)!!.open(converted = false, afresh = false)
            assertThat(server.calls()).containsExactly(
                "POST /Items/c1/PlaybackInfo", "POST /LiveStreams/Close", "POST /Items/c1/PlaybackInfo",
            ).inOrder()
            assertThat(server.requests[1].query).containsExactly("liveStreamId", "tuner_1")
            until { later.notes.of(home.id).open.single().contains("tuner_2") }

            // Only once: what is open now is this run's own.
            later.servers.closeLeftOpen()
            assertThat(server.calls().count { it == "POST /LiveStreams/Close" }).isEqualTo(1)
        }
    }

    // ---- Films and episodes ----

    @Test
    fun `a film plays from its own file, and brings its skip times`() = runBlocking<Unit> {
        val key = film()
        val stream = app.servers.stream(key, "${server.url}/Videos/f1/stream.mkv?static=true&mediaSourceId=f1")!!
        assertThat(stream.open(converted = false, afresh = false)!!.url)
            .isEqualTo("${server.url}/Videos/f1/stream.mkv?static=true&mediaSourceId=f1")
        assertThat(stream.playback.value.skips).containsExactly(ServerSkip(SkipKind.INTRO, 10_000, 70_000))
        assertThat(stream.open(converted = true, afresh = false)!!.url)
            .isEqualTo("${server.url}/videos/f1/master.m3u8?PlaySessionId=play-film")
        // Both answers came from asking once. Another viewing asks for itself.
        assertThat(server.calls().count { it == "POST /Items/f1/PlaybackInfo" }).isEqualTo(1)
        stream.anew().open(converted = false, afresh = false)
        assertThat(server.calls().count { it == "POST /Items/f1/PlaybackInfo" }).isEqualTo(2)
    }

    @Test
    fun `a server that is slow to answer doesn't hold the film up for long`() = runBlocking<Unit> {
        val key = film()
        silent = true
        val began = System.nanoTime()
        val url = app.servers.stream(key, "${server.url}/Videos/f1/stream.mkv")!!.open(converted = false, afresh = false)!!.url
        assertThat(url).contains("/Videos/f1/stream.mkv")
        assertThat((System.nanoTime() - began) / 1_000_000).isLessThan(10_000L)
    }

    @Test
    fun `a downloaded copy, or a film's stream from somewhere else, is played without the server`() = runBlocking<Unit> {
        val key = film()
        for (url in listOf("file:///data/f1.mkv", "smb://nas/f1.mkv", "http://elsewhere/stream.mkv", "content://x/1")) {
            assertThat(app.servers.stream(key, url)).isNull()
        }
        // The server has moved since the page was opened. It is the same film.
        assertThat(app.servers.stream(key, "https://10-0-0-2.plex.direct:32400/Videos/f1/stream.mkv")).isNotNull()
    }

    @Test
    fun `another app is given the login, for this server's addresses only`() = runBlocking<Unit> {
        assertThat(app.servers.withLogin("${server.url}/Videos/f1/stream.mkv?static=true"))
            .isEqualTo("${server.url}/Videos/f1/stream.mkv?static=true&ApiKey=$TOKEN")
        for (url in listOf("http://elsewhere/film.mkv", "smb://nas/f1.mkv", "stalker://1/2", "not an address")) {
            assertThat(app.servers.withLogin(url)).isEqualTo(url)
        }
    }

    @Test
    fun `everything saved from a server goes with it when it moves`() = runBlocking<Unit> {
        val key = film()
        val channel = saved()
        db.recordings().insert(
            Recording(
                sourceId = home.id, channelId = channel.id, channelName = "BBC One", title = "News", filePath = "/x.ts",
                streamUrl = channel.streamUrl, status = RecordingStatus.SCHEDULED,
            ),
        )
        val download = db.downloads().insert(
            Download(
                sourceId = home.id, mediaKey = key, title = "Harbour Film", filePath = "/f1.mkv",
                streamUrl = "${server.url}/Videos/f1/stream.mkv", status = DownloadStatus.QUEUED,
            ),
        )
        app.servers.moved(home, home.copy(url = "https://away.example/jf", authToken = "new"))
        assertThat(db.sources().byId(home.id)!!.authToken).isEqualTo("new")
        assertThat(db.channels().forSource(home.id).single().streamUrl).isEqualTo("https://away.example/jf/LiveTv/Channels/c1")
        assertThat(db.recordings().scheduled().single().streamUrl).isEqualTo("https://away.example/jf/LiveTv/Channels/c1")
        assertThat(db.downloads().byId(download)!!.streamUrl).isEqualTo("https://away.example/jf/Videos/f1/stream.mkv")
        assertThat(app.servers.title(key)!!.streamUrl).startsWith("https://away.example/jf/Videos/f1/stream.mkv")
    }

    @Test
    fun `downloads are asked for where the server checks who may have one`() {
        val api = app.servers.api(SourceKind.JELLYFIN)
        assertThat(api.downloadUrl(home, "${server.url}/Videos/f1/stream.mkv?static=true")).isEqualTo("${server.url}/Items/f1/Download")
        assertThat(app.servers.api(SourceKind.PLEX).downloadUrl(home.copy(kind = SourceKind.PLEX), "http://nas:32400/library/parts/9/1/file.mkv"))
            .isEqualTo("http://nas:32400/library/parts/9/1/file.mkv?download=1")
    }
}
