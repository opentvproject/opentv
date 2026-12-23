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
import app.opentv.data.remote.Nearby
import app.opentv.data.remote.server.PlexApi
import app.opentv.data.remote.server.ServerDevice
import app.opentv.data.repo.server.HomeDevices
import app.opentv.server.JellyfinTestServers.Companion.TOKEN
import app.opentv.server.JellyfinTestServers.Companion.USER
import app.opentv.server.JellyfinTestServers.Companion.calls
import app.opentv.server.JellyfinTestServers.Companion.json
import app.opentv.server.JellyfinTestServers.Companion.sent
import app.opentv.server.JellyfinTestServers.Companion.status
import app.opentv.server.JellyfinTestServers.Companion.value
import app.opentv.testing.FakeHttpServer
import app.opentv.ui.onboarding.SignIn
import app.opentv.ui.onboarding.SignIn.Step
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Adding a server or a tuner, from the first question to a provider that can be saved. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SignInTest {

    @get:Rule
    val servers = JellyfinTestServers()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var db: OpenTvDatabase
    private lateinit var signIn: SignIn
    private var onNetwork: Flow<Nearby> = emptyFlow()

    // ---- plex.tv and two Plex servers ----

    private var codes = 0

    /** Set once somebody has typed the code at plex.tv. */
    @Volatile private var typed = false
    @Volatile private var plexTvIsDown = false
    @Volatile private var codeRunsOut = false

    /** What plex.tv answers when it is asked for the servers, if not with the servers. */
    @Volatile private var noList: Int? = null
    private var plexServers = listOf("machine-1")

    private val plexServer1 = servers.start { call, _ -> if (call == "GET /identity") identity("machine-1") else null }
    private val plexServer2 = servers.start { call, _ -> if (call == "GET /identity") identity("machine-2") else null }

    private fun identity(id: String) = json("""{"MediaContainer":{"size":0,"machineIdentifier":"$id","version":"1.42.2"}}""")

    private fun resource(id: String): String {
        val server = if (id == "machine-1") plexServer1 else plexServer2
        return """{"name":"${if (id == "machine-1") "Attic" else "Robin's"}","clientIdentifier":"$id","provides":"server",
            "accessToken":"token-of-$id","owned":${id == "machine-1"},"httpsRequired":false,"connections":[
            {"protocol":"http","address":"127.0.0.1","port":${server.port},"uri":"${server.url}","local":true,"relay":false,"IPv6":false}]}"""
    }

    private val plexTv = servers.start { call, _ ->
        fun pin(token: String?) = """{"id":$codes,"code":"CODE$codes","expiresIn":900,"authToken":${token?.let { "\"$it\"" }}}"""
        when {
            call == "POST /api/v2/pins" -> {
                codes++
                FakeHttpServer.Response(201, pin(null))
            }
            call.startsWith("GET /api/v2/pins/") -> when {
                plexTvIsDown -> status(502)
                codeRunsOut -> status(404)
                else -> json(pin("account-token".takeIf { typed }))
            }
            call == "GET /api/v2/resources" && noList != null -> status(noList!!)
            call == "GET /api/v2/resources" -> json(plexServers.joinToString(",", "[", "]") { resource(it) })
            call == "GET /api/v2/user" -> json("""{"id":55512,"username":"robin_k","friendlyName":"Robin"}""")
            else -> null
        }
    }

    // ---- A Jellyfin server ----

    @Volatile private var approved = false
    private var offersCode = true
    private val jellyfin = servers.start { call, request ->
        val login = """{"User":{"Name":"alex","Id":"$USER"},"AccessToken":"$TOKEN","ServerId":"c0a80105"}"""
        when (call) {
            "GET /System/Info/Public" -> json("""{"ServerName":"Attic","Version":"12.4.0","ProductName":"Jellyfin Server","Id":"c0a80105"}""")
            "GET /QuickConnect/Enabled" -> json("$offersCode")
            "POST /QuickConnect/Initiate" -> json("""{"Authenticated":false,"Secret":"s3cr3t","Code":"482913"}""")
            "GET /QuickConnect/Connect" -> json("""{"Authenticated":$approved,"Secret":"s3cr3t","Code":"482913"}""")
            "POST /Users/AuthenticateWithQuickConnect" -> if (approved) json(login) else status(401)
            "POST /Users/AuthenticateByName" -> if (request.sent.value("Pw") == "secret") json(login) else status(401)
            else -> null
        }
    }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        val http = OkHttpClient()
        val plex = PlexApi(http, ServerDevice(name = "Lounge", id = "device-1", appVersion = "0.16.0"), plexTv = plexTv.url, plexClients = plexTv.url)
        val tuners = HdHomeRunApi(http, ask = { emptyFlow() })
        signIn = SignIn(
            scope, plex, servers.api, tuners, HomeDevices(db.sources(), servers.api, tuners),
            nearby = { onNetwork }, askEveryMillis = 20,
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private suspend fun until(condition: (SignIn.State) -> Boolean): SignIn.State = withTimeout(10_000) { signIn.state.first(condition) }

    /** Waits for the step of this kind, and for [condition] to be true of it. */
    private suspend inline fun <reified T : Step> step(crossinline condition: (T) -> Boolean = { true }): T =
        until { state -> (state.step as? T)?.let(condition) == true }.step as T

    private val attic by lazy { Nearby("c0a80105", "Attic", jellyfin.url) }

    // ---- Plex ----

    @Test
    fun `with one server, typing the code is all there is to do`() = runBlocking<Unit> {
        signIn.begin(SourceKind.PLEX)
        assertThat(step<Step.Code>().code).isEqualTo("CODE1")
        typed = true
        assertThat(step<Step.Done>().source).isEqualTo(
            Source(
                name = "Attic", kind = SourceKind.PLEX, url = plexServer1.url, username = "Robin", authToken = "token-of-machine-1",
                accountToken = "account-token", serverUserId = "55512", serverId = "machine-1",
            ),
        )
        assertThat(signIn.handOver()).isTrue()
        assertThat(signIn.handOver()).isFalse()
    }

    @Test
    fun `with more than one, the user says which`() = runBlocking<Unit> {
        plexServers = listOf("machine-1", "machine-2")
        typed = true
        signIn.begin(SourceKind.PLEX)
        val which = step<Step.Which>()
        assertThat(which.servers.map { it.name to it.owned }).containsExactly("Attic" to true, "Robin's" to false).inOrder()
        signIn.choose(which.servers.last())
        assertThat(step<Step.Done>().source.let { it.name to it.authToken }).isEqualTo("Robin's" to "token-of-machine-2")
    }

    @Test
    fun `signing in again goes back to the server it was`() = runBlocking<Unit> {
        plexServers = listOf("machine-1", "machine-2")
        typed = true
        val saved = Source(id = 3, name = "Robin", kind = SourceKind.PLEX, url = "http://127.0.0.1:9", authToken = "old", serverId = "machine-2")
        db.sources().insert(saved)
        signIn.begin(SourceKind.PLEX, saved)
        val source = step<Step.Done>().source
        assertThat(source.id).isEqualTo(3)
        assertThat(source.name).isEqualTo("Robin")
        assertThat(source.url).isEqualTo(plexServer2.url)
        assertThat(source.authToken).isEqualTo("token-of-machine-2")
    }

    @Test
    fun `a code that runs out is replaced, but not for ever`() = runBlocking<Unit> {
        codeRunsOut = true
        signIn.begin(SourceKind.PLEX)
        val stuck = until { it.step == Step.Stuck }
        assertThat(codes).isEqualTo(3)
        assertThat(stuck.error).isNotEmpty()

        codeRunsOut = false
        typed = true
        signIn.retry()
        step<Step.Done>()
        assertThat(codes).isEqualTo(4)
    }

    @Test
    fun `losing the connection for a moment doesn't lose the code`() = runBlocking<Unit> {
        plexTvIsDown = true
        signIn.begin(SourceKind.PLEX)
        step<Step.Code>()
        while (plexTv.calls().count { it.startsWith("GET /api/v2/pins/") } < 4) delay(10)
        assertThat(signIn.state.value).isEqualTo(SignIn.State(Step.Code("CODE1")))
        typed = true
        plexTvIsDown = false
        step<Step.Done>()
        assertThat(codes).isEqualTo(1)
    }

    @Test
    fun `an account without a server is told so, and another can be used`() = runBlocking<Unit> {
        plexServers = emptyList()
        typed = true
        signIn.begin(SourceKind.PLEX)
        assertThat(until { it.step == Step.Stuck }.error).contains("no server")
        assertThat(codes).isEqualTo(1)

        plexServers = listOf("machine-1")
        signIn.retry()
        step<Step.Done>()
        assertThat(codes).isEqualTo(2)
    }

    @Test
    fun `a code that was typed is good for the next try too`() = runBlocking<Unit> {
        typed = true
        noList = 502
        signIn.begin(SourceKind.PLEX)
        assertThat(until { it.step == Step.Stuck }.error).isNotEmpty()

        noList = null
        signIn.retry()
        step<Step.Done>()
        assertThat(codes).isEqualTo(1)
    }

    @Test
    fun `an account that plex tv no longer knows is asked for again`() = runBlocking<Unit> {
        typed = true
        noList = 401
        signIn.begin(SourceKind.PLEX)
        until { it.step == Step.Stuck }

        noList = null
        signIn.retry()
        step<Step.Done>()
        assertThat(codes).isEqualTo(2)
    }

    @Test
    fun `nobody is asked about a code after the screen has gone`() = runBlocking<Unit> {
        signIn.begin(SourceKind.PLEX)
        step<Step.Code>()
        while (plexTv.calls().size < 4) delay(10)
        signIn.stop()
        delay(200)
        val asked = plexTv.calls().size
        delay(200)
        assertThat(plexTv.calls()).hasSize(asked)
    }

    // ---- Jellyfin ----

    @Test
    fun `a server on the network takes a name and a password`() = runBlocking<Unit> {
        onNetwork = listOf(attic).asFlow()
        signIn.begin(SourceKind.JELLYFIN)
        signIn.pick(step<Step.Where> { !it.looking }.found.single())
        assertThat(step<Step.Who>()).isEqualTo(Step.Who(jellyfin.url, offersCode = true))

        signIn.signIn("alex", "wrong")
        val refused = until { it.error != null }
        assertThat(refused.step).isEqualTo(Step.Who(jellyfin.url, offersCode = true, username = "alex"))

        signIn.signIn("alex", "secret")
        assertThat(step<Step.Done>().source).isEqualTo(
            Source(
                name = "Attic", kind = SourceKind.JELLYFIN, url = jellyfin.url, username = "alex",
                authToken = TOKEN, serverUserId = USER, serverId = "c0a80105",
            ),
        )
    }

    @Test
    fun `servers are listed as they answer, and one can be typed meanwhile`() = runBlocking<Unit> {
        onNetwork = flow {
            emit(attic)
            delay(60_000)
        }
        signIn.begin(SourceKind.JELLYFIN)
        val where = step<Step.Where> { it.found.isNotEmpty() }
        assertThat(where).isEqualTo(Step.Where(found = listOf(attic), looking = true))
        offersCode = false
        signIn.reach("127.0.0.1:${jellyfin.port}")
        assertThat(step<Step.Who>()).isEqualTo(Step.Who(jellyfin.url, offersCode = false))
    }

    @Test
    fun `a server that gives an address nobody can use is reached where it answered from`() = runBlocking<Unit> {
        signIn.begin(SourceKind.JELLYFIN)
        signIn.pick(attic.copy(address = "http://127.0.0.1:9", answeredFrom = jellyfin.url))
        assertThat(step<Step.Who>().address).isEqualTo(jellyfin.url)
    }

    @Test
    fun `an address without a server leads back to the question, with what was typed`() = runBlocking<Unit> {
        signIn.begin(SourceKind.JELLYFIN)
        signIn.reach("127.0.0.1:9")
        val back = until { it.error != null }
        assertThat((back.step as Step.Where).typed).isEqualTo("127.0.0.1:9")
    }

    @Test
    fun `a code takes the place of the password`() = runBlocking<Unit> {
        signIn.begin(SourceKind.JELLYFIN)
        signIn.reach(jellyfin.url)
        step<Step.Who>()
        signIn.useCode()
        assertThat(step<Step.Code>().code).isEqualTo("482913")
        // Changing one's mind is allowed.
        signIn.usePassword()
        assertThat(signIn.state.value.step).isEqualTo(Step.Who(jellyfin.url, offersCode = true))
        signIn.useCode()
        step<Step.Code>()
        approved = true
        assertThat(step<Step.Done>().source.authToken).isEqualTo(TOKEN)
    }

    @Test
    fun `signing in again starts at the server, with the name filled in`() = runBlocking<Unit> {
        val saved = Source(id = 4, name = "Upstairs", kind = SourceKind.JELLYFIN, url = jellyfin.url, username = "alex", serverId = "c0a80105")
        db.sources().insert(saved)
        signIn.begin(SourceKind.JELLYFIN, saved)
        assertThat(step<Step.Who>()).isEqualTo(Step.Who(jellyfin.url, offersCode = true, username = "alex"))
        signIn.signIn("alex", "secret")
        assertThat(step<Step.Done>().source.let { it.id to it.name }).isEqualTo(4L to "Upstairs")

        // One that isn't there any more is looked for.
        onNetwork = listOf(attic).asFlow()
        signIn.begin(SourceKind.JELLYFIN, saved.copy(url = "http://127.0.0.1:9"))
        val where = until { (it.step as? Step.Where)?.looking == false }
        assertThat(where.error).isNotEmpty()
        assertThat((where.step as Step.Where).typed).isEqualTo("http://127.0.0.1:9")
        assertThat((where.step as Step.Where).found).containsExactly(attic)
    }

    // ---- A tuner ----

    @Test
    fun `a tuner has nobody to sign in as`() = runBlocking<Unit> {
        val tuner = servers.start { call, _ -> if (call == "GET /discover.json") json("""{"FriendlyName":"Loft","DeviceID":"10A1B2C3"}""") else null }
        onNetwork = listOf(Nearby("10A1B2C3", "Loft", tuner.url)).asFlow()
        signIn.begin(SourceKind.HDHOMERUN)
        signIn.pick(step<Step.Where> { it.found.isNotEmpty() }.found.single())
        assertThat(step<Step.Done>().source)
            .isEqualTo(Source(name = "Loft", kind = SourceKind.HDHOMERUN, url = tuner.url, serverId = "10A1B2C3"))
    }
}
