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
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Profile
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.repo.CatalogRepository.SyncResult
import app.opentv.data.repo.VodFailure
import app.opentv.data.repo.server.ServerWatchListener
import app.opentv.player.WatchEvent
import app.opentv.server.JellyfinTestServers.Companion.TOKEN
import app.opentv.server.JellyfinTestServers.Companion.USER
import app.opentv.server.JellyfinTestServers.Companion.calls
import app.opentv.server.JellyfinTestServers.Companion.done
import app.opentv.server.JellyfinTestServers.Companion.json
import app.opentv.server.JellyfinTestServers.Companion.last
import app.opentv.server.JellyfinTestServers.Companion.list
import app.opentv.server.JellyfinTestServers.Companion.sent
import app.opentv.server.JellyfinTestServers.Companion.status
import app.opentv.server.JellyfinTestServers.Companion.value
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import java.time.Instant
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

/** A Jellyfin server's films, shows, channels and watched ticks, from the server into the app's own database and back. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ServerLibraryTest {

    @get:Rule
    val servers = JellyfinTestServers()

    private lateinit var db: OpenTvDatabase
    private lateinit var settings: AppSettings
    private lateinit var app: TestCatalog
    private lateinit var server: FakeHttpServer
    private lateinit var home: Source
    private var profile = 0L

    // ---- What is on the server. A test changes it as the user would on another device. ----

    private var films = listOf(film("f1"), film("f2"))
    private var shows = listOf(show("s1"), show("s2"))
    private var episodes = mapOf("s1" to listOf(episode("s1e1", 1), episode("s1e2", 2)), "s2" to listOf(episode("s2e1", 1)))
    private var resuming = emptyList<String>()
    private var channels: List<String>? = null
    private var refused = false
    private var offline = false

    private val watchedAt = "2026-12-20T20:00:00Z"

    private fun film(id: String, state: String = "") = """{"Name":"Film $id","Id":"$id","Type":"Movie","Container":"mkv","RunTimeTicks":36000000000$state}"""
    private fun show(id: String) = """{"Name":"Show $id","Id":"$id","Type":"Series"}"""
    private fun episode(id: String, number: Int, state: String = "") =
        """{"Name":"Ep $id","Id":"$id","Type":"Episode","ParentIndexNumber":1,"IndexNumber":$number,"Container":"mkv","RunTimeTicks":18000000000$state}"""
    private fun leftAt(minutes: Int) = ""","UserData":{"PlaybackPositionTicks":${minutes * 600_000_000L},"Played":false,"LastPlayedDate":"$watchedAt"}"""
    private val ticked = ""","UserData":{"PlaybackPositionTicks":0,"Played":true,"LastPlayedDate":"$watchedAt"}"""

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        settings = AppSettings.get(ApplicationProvider.getApplicationContext())
        app = TestCatalog(db, settings)
        server = servers.start { call, request ->
            when {
                offline -> status(500)
                refused -> status(401)
                call == "GET /UserViews" -> list(
                    """{"Name":"Films","Id":"lib-films","CollectionType":"movies","Type":"CollectionFolder"}""",
                    """{"Name":"Shows","Id":"lib-shows","CollectionType":"tvshows","Type":"CollectionFolder"}""",
                )
                call == "GET /Items" -> list(*(if (request.query["includeItemTypes"] == "Movie") films else shows).toTypedArray())
                call.startsWith("GET /Shows/") && call.endsWith("/Episodes") ->
                    list(*episodes.getValue(call.removePrefix("GET /Shows/").removeSuffix("/Episodes")).toTypedArray())
                call == "GET /UserItems/Resume" -> list(*resuming.map { """{"Id":"x-$it","SeriesId":"$it"}""" }.toTypedArray())
                call == "GET /Shows/NextUp" -> list()
                call == "GET /LiveTv/Channels" -> channels?.let { ids ->
                    list(*ids.map { """{"Name":"Channel $it","Id":"$it","Type":"TvChannel","ChannelType":"TV"}""" }.toTypedArray())
                }
                call.startsWith("POST /Sessions/") || call.contains("/UserPlayedItems/") -> done()
                else -> null
            }
        }
        profile = db.profiles().insert(Profile(name = "Alex"))
        settings.setActiveProfile(profile)
        val id = db.sources().insert(
            Source(name = "Attic", kind = SourceKind.JELLYFIN, url = server.url, authToken = TOKEN, serverUserId = USER),
        )
        home = db.sources().byId(id)!!
    }

    @After
    fun tearDown() {
        app.close()
        db.close()
    }

    private suspend fun sync() = app.repository.syncVod(home, nowUtcMillis = 1)!!

    private suspend fun filmId(streamId: String) = db.movies().all().first { it.streamId == streamId }.id
    private suspend fun position(key: String) = db.positions().forProfile(profile).firstOrNull { it.mediaKey == key }
    private suspend fun filmPosition(streamId: String) = position("movie:${filmId(streamId)}")

    // ---- The library ----

    @Test
    fun `films and shows are stored under the server's own libraries`() = runBlocking<Unit> {
        val report = sync()
        assertThat(listOf(report.movies, report.series)).containsExactly(null, null)
        assertThat(db.movies().all().map { it.name to it.categoryId }).containsExactly("Film f1" to "lib-films", "Film f2" to "lib-films")
        assertThat(db.series().all().map { it.name }).containsExactly("Show s1", "Show s2")
        assertThat(db.categories().allByKind(StreamKind.MOVIE).map { it.name }).containsExactly("Films")
        assertThat(db.categories().allByKind(StreamKind.SERIES).map { it.name }).containsExactly("Shows")
        // Nobody has opened a show, and nothing is under way, so no episodes were asked for.
        assertThat(server.calls().filter { it.endsWith("/Episodes") }).isEmpty()
    }

    @Test
    fun `what is gone from the server goes here, and the rest keeps its place`() = runBlocking<Unit> {
        sync()
        val kept = filmId("f2")
        db.movies().setFavourite(kept, true)
        films = listOf(film("f2"), film("f3"))
        shows = listOf(show("s2"))
        sync()
        assertThat(db.movies().all().map { it.streamId }).containsExactly("f2", "f3")
        assertThat(db.movies().byId(kept)!!.favourite).isTrue()
        assertThat(db.series().all().map { it.seriesId }).containsExactly("s2")
    }

    @Test
    fun `a server that can't be read leaves everything as it was`() = runBlocking<Unit> {
        sync()
        offline = true
        val report = sync()
        assertThat(report.movies?.kind).isEqualTo(VodFailure.Kind.SERVER)
        assertThat(report.series?.kind).isEqualTo(VodFailure.Kind.SERVER)
        assertThat(db.movies().count()).isEqualTo(2)
        assertThat(db.series().count()).isEqualTo(2)
    }

    @Test
    fun `a refused login is reported as one, until it is accepted again`() = runBlocking<Unit> {
        refused = true
        assertThat(sync().movies?.kind).isEqualTo(VodFailure.Kind.REFUSED)
        assertThat(app.servers.signedOut.value).containsExactly(home.id)
        refused = false
        sync()
        assertThat(app.servers.signedOut.value).isEmpty()
    }

    @Test
    fun `a library that is switched off isn't fetched`() = runBlocking<Unit> {
        home = home.copy(syncMovies = false)
        sync()
        assertThat(db.movies().count()).isEqualTo(0)
        assertThat(db.series().count()).isEqualTo(2)
    }

    @Test
    fun `opening a show fetches its episodes`() = runBlocking<Unit> {
        sync()
        app.repository.ensureEpisodes(home, "s1")
        assertThat(db.episodes().storedIds(home.id, "s1").map { it.itemId }).containsExactly("s1e1", "s1e2")
        assertThat(db.episodes().storedIds(home.id, "s2")).isEmpty()
    }

    // ---- Live TV ----

    @Test
    fun `channels are listed under the server's name, and go when its tuner does`() = runBlocking<Unit> {
        channels = listOf("c1", "c2")
        assertThat(app.repository.syncLive(home, 1)).isEqualTo(SyncResult.Success(2, 0, 0))
        assertThat(db.categories().allByKind(StreamKind.LIVE).map { it.name }).containsExactly("Attic")
        assertThat(db.channels().forSource(home.id).map { it.streamId to it.categoryId }).containsExactly("c1" to "live", "c2" to "live")

        offline = true
        assertThat(app.repository.syncLive(home, 2)).isInstanceOf(SyncResult.Failed::class.java)
        assertThat(db.channels().forSource(home.id)).hasSize(2)

        offline = false
        channels = null
        assertThat(app.repository.syncLive(home, 3)).isEqualTo(SyncResult.Success(0, 0, 0))
        assertThat(db.channels().forSource(home.id)).isEmpty()
        assertThat(db.categories().allByKind(StreamKind.LIVE)).isEmpty()
    }

    @Test
    fun `a full refresh loads films even where live TV fails`() = runBlocking<Unit> {
        channels = listOf("c1")
        val before = home
        home = home.copy(syncLive = true)
        assertThat(app.repository.sync(before, 1)).isEqualTo(SyncResult.Success(1, 0, 0))
        assertThat(db.movies().count()).isEqualTo(2)
    }

    // ---- Watched ----

    @Test
    fun `where the user left things on another device is where they carry on here`() = runBlocking<Unit> {
        films = listOf(film("f1", leftAt(minutes = 10)), film("f2", ticked))
        episodes = episodes + ("s2" to listOf(episode("s2e1", 1, leftAt(minutes = 5))))
        resuming = listOf("s2", "a show in no library")
        sync()

        val at = Instant.parse(watchedAt).toEpochMilli()
        assertThat(filmPosition("f1")).isEqualTo(PlaybackPosition(profile, "movie:${filmId("f1")}", 600_000, 3_600_000, at))
        assertThat(filmPosition("f2")!!.isFinished).isTrue()
        // "Continue watching" has the episode without the show having been opened.
        val episode = db.episodes().byEpisodeIds(home.id, listOf("s2e1")).single()
        assertThat(position("ep:${episode.id}")!!.positionMillis).isEqualTo(300_000)
        assertThat(server.calls().filter { it.endsWith("/Episodes") }).containsExactly("GET /Shows/s2/Episodes")
    }

    @Test
    fun `a tick that was taken away on another device goes here too`() = runBlocking<Unit> {
        films = listOf(film("f1", ticked), film("f2"))
        sync()
        // Watched here and nowhere else.
        db.positions().upsert(PlaybackPosition.watched(profile, "movie:${filmId("f2")}", 5))
        films = listOf(film("f1"), film("f2"))
        sync()
        assertThat(filmPosition("f1")).isNull()
        assertThat(filmPosition("f2")).isNotNull()
    }

    @Test
    fun `it is the profile that added the server whose watching counts`() = runBlocking<Unit> {
        sync()
        val sam = db.profiles().insert(Profile(name = "Sam"))
        settings.setActiveProfile(sam)
        films = listOf(film("f1", ticked), film("f2"))
        sync()
        assertThat(filmPosition("f1")).isNotNull()
        assertThat(db.positions().forProfile(sam)).isEmpty()

        // Once that profile is gone, the server goes to whoever is there.
        db.profiles().delete(profile)
        db.profiles().deletePositions(profile)
        sync()
        assertThat(db.positions().forProfile(sam)).hasSize(1)
    }

    // ---- Telling the server ----

    private val listener get() = ServerWatchListener(app.servers, app.library, app.notes)

    private fun event(kind: WatchEvent.Kind, key: String, minutes: Int = 0, by: Long = profile) =
        WatchEvent(kind, key, by, "session-1", minutes * 60_000L, 3_600_000)

    @Test
    fun `the server hears what is watched from it`() = runBlocking<Unit> {
        sync()
        val key = "movie:${filmId("f1")}"
        listener.onWatch(event(WatchEvent.Kind.START, key))
        listener.onWatch(event(WatchEvent.Kind.PAUSE, key, 3))
        listener.onWatch(event(WatchEvent.Kind.RESUME, key, 3))
        listener.onWatch(event(WatchEvent.Kind.STOP, key, 4))
        assertThat(server.calls().filter { it.startsWith("POST") }).containsExactly(
            "POST /Sessions/Playing", "POST /Sessions/Playing/Progress", "POST /Sessions/Playing/Progress", "POST /Sessions/Playing/Stopped",
        ).inOrder()
        val stopped = server.last("POST /Sessions/Playing/Stopped").sent
        assertThat(stopped.value("ItemId")).isEqualTo("f1")
        assertThat(stopped.value("PositionTicks")).isEqualTo("${4 * 600_000_000L}")
        assertThat(app.notes.of(home.id).untold).isEmpty()

        listener.onWatch(event(WatchEvent.Kind.MARKED_WATCHED, key))
        listener.onWatch(event(WatchEvent.Kind.MARKED_UNWATCHED, key))
        assertThat(server.calls().filter { "UserPlayedItems" in it })
            .containsExactly("POST /UserPlayedItems/f1", "DELETE /UserPlayedItems/f1").inOrder()
    }

    @Test
    fun `it hears nothing of other profiles, or of what comes from elsewhere`() = runBlocking<Unit> {
        sync()
        val provider = db.sources().insert(Source(name = "P", kind = SourceKind.XTREAM, url = "http://panel"))
        db.movies().upsertAll(listOf(db.movies().all().first().copy(id = 0, sourceId = provider, streamId = "p1")))
        val before = server.requests.size
        listener.onWatch(event(WatchEvent.Kind.STOP, "movie:${filmId("f1")}", by = profile + 1))
        listener.onWatch(event(WatchEvent.Kind.STOP, "movie:${filmId("p1")}"))
        listener.onWatch(event(WatchEvent.Kind.STOP, "movie:999"))
        listener.onWatch(event(WatchEvent.Kind.STOP, "file:/download.mkv"))
        assertThat(server.requests).hasSize(before)
    }

    @Test
    fun `what was watched while the server was off is told when it is back`() = runBlocking<Unit> {
        sync()
        app.repository.ensureEpisodes(home, "s1")
        val film = "movie:${filmId("f1")}"
        val episode = "ep:${db.episodes().byEpisodeIds(home.id, listOf("s1e2")).single().id}"
        offline = true
        db.positions().upsert(PlaybackPosition(profile, film, 1_200_000, 3_600_000, 90))
        runCatching { listener.onWatch(event(WatchEvent.Kind.STOP, film, 20)) }
        db.positions().upsert(PlaybackPosition.watched(profile, episode, 91))
        runCatching { listener.onWatch(event(WatchEvent.Kind.MARKED_WATCHED, episode)) }
        assertThat(app.notes.of(home.id).untold).containsExactly(film, episode)

        offline = false
        // The server still thinks it knows better about the film.
        films = listOf(film("f1", leftAt(minutes = 2)), film("f2"))
        sync()
        assertThat(server.last("POST /Sessions/Playing/Stopped").sent.value("PositionTicks")).isEqualTo("${20 * 600_000_000L}")
        assertThat("POST /UserPlayedItems/s1e2" in server.calls()).isTrue()
        assertThat(app.notes.of(home.id).untold).isEmpty()
        assertThat(position(film)!!.positionMillis).isEqualTo(1_200_000)
    }

    // ---- Playing ----

    @Test
    fun `a film from a server is asked about before it is played, and any other isn't`() = runBlocking<Unit> {
        sync()
        val key = "movie:${filmId("f1")}"
        val opened = app.servers.open(key)!!
        assertThat(opened.streamUrl).isEqualTo(db.movies().byId(filmId("f1"))!!.streamUrl)
        // This one has nothing to say about playing it, and that is no reason not to.
        assertThat(opened.playback.convertedUrl).isNull()
        assertThat(app.servers.open("movie:999")).isNull()

        refused = true
        val failed = runCatching { app.servers.open(key) }.exceptionOrNull()
        assertThat(failed).hasMessageThat().contains("To sign in again, go to Settings, then Providers")
    }

    @Test
    fun `removing a server ends its login and forgets its notes`() = runBlocking<Unit> {
        sync()
        app.library.profileOf(home)
        assertThat(app.notes.of(home.id).profileId).isEqualTo(profile)
        app.repository.deleteSource(home.id)
        withTimeout(10_000) { while ("POST /Sessions/Logout" !in server.calls()) delay(10) }
        assertThat(app.notes.of(home.id).profileId).isNull()
        assertThat(db.movies().count()).isEqualTo(0)
    }
}
