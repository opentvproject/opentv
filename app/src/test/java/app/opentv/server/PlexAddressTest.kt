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
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.server.PlexApi
import app.opentv.data.remote.server.ServerDevice
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A Plex server is at one address at home and at another away from home. The app has to keep up with that. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PlexAddressTest {

    private lateinit var db: OpenTvDatabase
    private lateinit var app: TestCatalog
    private var now = 1_000_000L

    /** The server at both its addresses, and plex.tv, which knows the one that works at the moment. */
    private lateinit var atHome: FakeHttpServer
    private lateinit var away: FakeHttpServer
    private lateinit var plexTv: FakeHttpServer
    private lateinit var current: FakeHttpServer
    private var token = "server-token"
    private var refusing = false

    private val id = "machine-1"

    private fun server() = FakeHttpServer { request ->
        when {
            request.path == "/identity" -> Response(200, """{"MediaContainer":{"machineIdentifier":"$id"}}""")
            refusing || request.headers["x-plex-token"] != token -> Response(401, "")
            request.path == "/library/sections" -> Response(
                200, """{"MediaContainer":{"size":1,"Directory":[{"key":"1","type":"movie","title":"Films","agent":"tv.plex.agents.movie"}]}}""",
            )
            request.path == "/library/sections/1/all" -> Response(
                200,
                """{"MediaContainer":{"size":1,"totalSize":1,"offset":0,"Metadata":[{"ratingKey":"9","title":"Long Tide","thumb":"/thumb/9",
                    "Media":[{"container":"mkv","Part":[{"key":"/library/parts/9/file.mkv"}]}]}]}}""",
            )
            else -> Response(404, "")
        }
    }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        atHome = server()
        away = server()
        current = atHome
        plexTv = FakeHttpServer {
            Response(
                200,
                """[{"name":"Home","product":"Plex Media Server","provides":"server","clientIdentifier":"$id","accessToken":"$token","owned":true,
                    "httpsRequired":false,"connections":[{"protocol":"http","address":"127.0.0.1","port":${current.port},"uri":"${current.url}",
                    "local":true,"relay":false,"IPv6":false}]}]""",
            )
        }
        val device = ServerDevice("Lounge", "device-1", "0.16.0")
        app = TestCatalog(
            db, AppSettings.get(ApplicationProvider.getApplicationContext()),
            plex = PlexApi(OkHttpClient(), device, plexTv = plexTv.url, plexClients = plexTv.url),
            clock = { now },
        )
    }

    @After
    fun tearDown() {
        app.close()
        db.close()
        listOf(atHome, away, plexTv).forEach { it.close() }
    }

    private suspend fun signedIn(): Source {
        val rowId = db.sources().insert(
            Source(name = "Home", kind = SourceKind.PLEX, url = atHome.url, authToken = token, accountToken = "account-token", serverId = id),
        )
        return db.sources().byId(rowId)!!
    }

    @Test
    fun `leaving the house moves everything that is stored to the server's other address`() = runBlocking<Unit> {
        val source = signedIn()
        app.repository.syncVod(source, 1)
        val film = db.movies().all().single()
        assertThat(film.streamUrl).isEqualTo("${atHome.url}/library/parts/9/file.mkv")

        atHome.close()
        current = away
        // Whoever asks still has the old address in hand.
        assertThat(app.servers.ask(source) { libraries(it) }).hasSize(1)

        assertThat(db.sources().byId(source.id)!!.url).isEqualTo(away.url)
        val moved = db.movies().all().single()
        assertThat(moved).isEqualTo(film.copy(streamUrl = "${away.url}/library/parts/9/file.mkv", posterUrl = "${away.url}/thumb/9"))
        assertThat(app.servers.title("movie:${film.id}")!!.streamUrl).isEqualTo(moved.streamUrl)

        // From here on it is asked at the new address straight away.
        val lookups = plexTv.requests.size
        app.servers.ask(source) { libraries(it) }
        assertThat(plexTv.requests).hasSize(lookups)
    }

    @Test
    fun `a new token is fetched the same way`() = runBlocking<Unit> {
        val source = signedIn()
        token = "newer-token"
        assertThat(app.servers.ask(source) { libraries(it) }).hasSize(1)
        assertThat(db.sources().byId(source.id)!!.authToken).isEqualTo("newer-token")
        assertThat(app.servers.signedOut.value).isEmpty()
    }

    @Test
    fun `a server that is off is looked for once a minute, not at every question`() = runBlocking<Unit> {
        val source = signedIn()
        atHome.close()
        repeat(3) {
            assertThat(runCatching { app.servers.ask(source) { libraries(it) } }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        }
        assertThat(plexTv.requests).hasSize(1)
        now += 61_000
        runCatching { app.servers.ask(source) { libraries(it) } }
        assertThat(plexTv.requests).hasSize(2)
    }

    @Test
    fun `another network is reason enough to look at once`() = runBlocking<Unit> {
        val source = signedIn()
        atHome.close()
        runCatching { app.servers.ask(source) { libraries(it) } }
        current = away
        app.servers.networkChanged()
        assertThat(db.sources().byId(source.id)!!.url).isEqualTo(away.url)
    }

    @Test
    fun `a login that is refused everywhere asks for a new one`() = runBlocking<Unit> {
        val source = signedIn()
        refusing = true
        assertThat(runCatching { app.servers.ask(source) { libraries(it) } }.isFailure).isTrue()
        assertThat(app.servers.signedOut.value).containsExactly(source.id)
    }
}
