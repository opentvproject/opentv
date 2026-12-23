/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.HdHomeRunApi
import app.opentv.data.remote.server.JellyfinException
import app.opentv.data.remote.server.ServerLogin
import app.opentv.data.remote.server.ServerSignInException
import app.opentv.data.repo.server.HomeDevices
import app.opentv.server.JellyfinTestServers.Companion.TOKEN
import app.opentv.server.JellyfinTestServers.Companion.USER
import app.opentv.server.JellyfinTestServers.Companion.calls
import app.opentv.server.JellyfinTestServers.Companion.json
import app.opentv.server.JellyfinTestServers.Companion.sent
import app.opentv.server.JellyfinTestServers.Companion.status
import app.opentv.server.JellyfinTestServers.Companion.value
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** From a server that has let the user in, or an address that was typed on a phone, to a provider to save. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class HomeDevicesTest {

    @get:Rule
    val servers = JellyfinTestServers()

    private lateinit var db: OpenTvDatabase
    private lateinit var devices: HomeDevices

    private val login = ServerLogin(
        serverName = "Attic", serverId = "c0a80105", url = "http://192.168.1.5:8096",
        userId = USER, userName = "alex", token = TOKEN, accountToken = null,
    )

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        devices = HomeDevices(db.sources(), servers.api, HdHomeRunApi(OkHttpClient(), ask = { emptyFlow() }))
    }

    @After
    fun tearDown() = db.close()

    private val jellyfin = servers.start { call, request ->
        when (call) {
            "GET /System/Info/Public" -> json("""{"ServerName":"Attic","Version":"12.4.0","ProductName":"Jellyfin Server","Id":"c0a80105"}""")
            "POST /Users/AuthenticateByName" ->
                if (request.sent.value("Pw") == "secret") {
                    json("""{"User":{"Name":"alex","Id":"$USER"},"AccessToken":"$TOKEN","ServerId":"c0a80105"}""")
                } else {
                    status(401)
                }
            else -> null
        }
    }

    @Test
    fun `a new server is saved under its own name, without the password`() = runBlocking<Unit> {
        val source = devices.provider(SourceKind.JELLYFIN, login)
        assertThat(source).isEqualTo(
            Source(
                name = "Attic", kind = SourceKind.JELLYFIN, url = "http://192.168.1.5:8096", username = "alex",
                authToken = TOKEN, serverUserId = USER, serverId = "c0a80105",
            ),
        )
        assertThat(devices.provider(SourceKind.JELLYFIN, login, name = " Upstairs ").name).isEqualTo("Upstairs")
    }

    @Test
    fun `a server that is here already gets its new login instead of being added twice`() = runBlocking<Unit> {
        val known = devices.provider(SourceKind.JELLYFIN, login).copy(name = "Upstairs", syncSeries = false, authToken = "old")
        val id = db.sources().insert(known)
        val again = devices.provider(SourceKind.JELLYFIN, login.copy(url = "http://192.168.1.77:8096"))
        assertThat(again).isEqualTo(known.copy(id = id, url = "http://192.168.1.77:8096", authToken = TOKEN))
        // The same number on another kind of server is another server.
        assertThat(devices.provider(SourceKind.EMBY, login).id).isEqualTo(0)
    }

    @Test
    fun `a server that was installed afresh takes the place of the one it was`() = runBlocking<Unit> {
        val old = devices.provider(SourceKind.JELLYFIN, login).copy(id = 5, name = "Upstairs")
        val fresh = devices.provider(SourceKind.JELLYFIN, login.copy(serverId = "new"), replacing = old)
        assertThat(fresh).isEqualTo(old.copy(serverId = "new"))
        // What came from a phone has no name yet, and then the server's own will do.
        val sent = Source(name = "", kind = SourceKind.JELLYFIN, url = "192.168.1.5", username = "alex", password = "secret")
        assertThat(devices.provider(SourceKind.JELLYFIN, login, replacing = sent)).isEqualTo(devices.provider(SourceKind.JELLYFIN, login))
    }

    @Test
    fun `an address and a login from a phone are turned into a sign-in`() = runBlocking<Unit> {
        val typed = Source(name = "", kind = SourceKind.JELLYFIN, url = "127.0.0.1:${jellyfin.port}", username = " alex ", password = "secret")
        assertThat(devices.complete(typed)).isEqualTo(
            Source(
                name = "Attic", kind = SourceKind.JELLYFIN, url = jellyfin.url, username = "alex",
                authToken = TOKEN, serverUserId = USER, serverId = "c0a80105",
            ),
        )
        assertThrows(ServerSignInException::class.java) { runBlocking { devices.complete(typed.copy(password = "wrong")) } }
        val nobody = assertThrows(JellyfinException::class.java) { runBlocking { devices.complete(typed.copy(username = " ")) } }
        assertThat(nobody).hasMessageThat().contains("username")
    }

    @Test
    fun `a tuner needs no more than its address`() = runBlocking<Unit> {
        val tuner = servers.start { call, _ ->
            if (call == "GET /discover.json") json("""{"FriendlyName":"HDHomeRun FLEX","DeviceID":"10A1B2C3"}""") else null
        }
        val typed = Source(name = "", kind = SourceKind.HDHOMERUN, url = "127.0.0.1:${tuner.port}")
        val saved = Source(name = "HDHomeRun FLEX", kind = SourceKind.HDHOMERUN, url = tuner.url, serverId = "10A1B2C3")
        assertThat(devices.complete(typed)).isEqualTo(saved)
        assertThat(devices.check(typed)).isEqualTo("Found HDHomeRun FLEX.")
        val id = db.sources().insert(saved.copy(name = "Loft", url = "http://192.168.1.99"))
        assertThat(devices.complete(typed)).isEqualTo(saved.copy(id = id, name = "Loft"))
    }

    @Test
    fun `any other provider is left as it is`() = runBlocking<Unit> {
        val panel = Source(name = "P", kind = SourceKind.XTREAM, url = "panel.example", username = "u", password = "p")
        assertThat(devices.complete(panel)).isEqualTo(panel)
        assertThat(devices.check(panel)).isNull()
        // Nor is anyone signed in twice.
        val signedIn = devices.provider(SourceKind.JELLYFIN, login)
        assertThat(devices.complete(signedIn)).isEqualTo(signedIn)
    }

    @Test
    fun `a test looks at the address, and doesn't sign in`() = runBlocking<Unit> {
        val typed = Source(name = "", kind = SourceKind.JELLYFIN, url = jellyfin.url, username = "alex", password = "secret")
        assertThat(devices.check(typed)).startsWith("Found the server.")
        assertThat(jellyfin.calls().distinct()).containsExactly("GET /System/Info/Public")
    }
}
