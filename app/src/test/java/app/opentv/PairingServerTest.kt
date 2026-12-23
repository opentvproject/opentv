/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.pairing.PairingServer
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What somebody fills in on their phone, as it arrives on the television. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PairingServerTest {

    private val scope = CoroutineScope(Job())
    private val server = PairingServer(scope)
    private val http = OkHttpClient()

    @After
    fun tearDown() {
        server.stop()
        scope.cancel()
    }

    private fun session(): PairingServer.Session {
        server.start()
        val session = (server.state.value as? PairingServer.State.Listening)?.session
        // A machine without a network has no address to give a phone.
        assumeTrue(session != null)
        return session!!
    }

    /** Sends the form with [fields], and returns the page that comes back. */
    private fun send(vararg fields: Pair<String, String>, code: String? = null): String {
        val session = session()
        val form = FormBody.Builder().add("code", code ?: session.confirmCode)
        for ((name, value) in fields) form.add(name, value)
        val request = Request.Builder().url("http://127.0.0.1:${session.port}/submit").post(form.build()).build()
        return http.newCall(request).execute().use { it.body!!.string() }
    }

    private fun wrongCode() = if (session().confirmCode == "123456") "654321" else "123456"

    private fun open(path: String): Pair<Int, String> =
        http.newCall(Request.Builder().url("http://127.0.0.1:${session().port}$path").build()).execute()
            .use { it.code to it.body!!.string() }

    private fun received(): Source? = (server.state.value as? PairingServer.State.Received)?.draft

    /** Waits for the television to hear of it: the phone gets its page a moment before that. */
    private inline fun <reified S : PairingServer.State> comes(): S =
        runBlocking { withTimeout(5_000) { server.state.filterIsInstance<S>().first() } }

    private fun arrived(): Source = comes<PairingServer.State.Received>().draft

    @Test
    fun `a media server arrives with an address and a login, and no name`() {
        send("kind" to "jellyfin", "name" to "", "url" to " 192.168.1.5:8096 ", "username" to "alex", "password" to "p&ss word")
        assertThat(arrived()).isEqualTo(
            Source(name = "", kind = SourceKind.JELLYFIN, url = "192.168.1.5:8096", username = "alex", password = "p&ss word"),
        )
    }

    @Test
    fun `an Emby user may have no password, but has a name`() {
        assertThat(send("kind" to "emby", "url" to "192.168.1.5", "username" to "", "password" to "")).contains("fill in the username")
        assertThat(received()).isNull()
        send("kind" to "emby", "url" to "192.168.1.5", "username" to "alex", "password" to "")
        assertThat(arrived()).isEqualTo(Source(name = "", kind = SourceKind.EMBY, url = "192.168.1.5", username = "alex"))
    }

    @Test
    fun `a tuner is only an address`() {
        assertThat(send("kind" to "hdhomerun", "url" to "")).contains("fill in the server address")
        send("kind" to "hdhomerun", "name" to "Loft", "url" to "192.168.1.20")
        assertThat(arrived()).isEqualTo(Source(name = "Loft", kind = SourceKind.HDHOMERUN, url = "192.168.1.20"))
    }

    @Test
    fun `providers arrive as they always have`() {
        send("kind" to "xtream", "name" to "", "url" to "http://panel.example:8080", "username" to "u", "password" to "p", "epg" to "")
        assertThat(arrived()).isEqualTo(
            Source(name = "", kind = SourceKind.XTREAM, url = "http://panel.example:8080", username = "u", password = "p"),
        )
    }

    @Test
    fun `the address on the screen opens the form when it is typed by hand`() {
        val session = session()
        assertThat(session.shortUrl).isEqualTo("${session.host}:${session.port}")
        assertThat(session.url).isEqualTo("http://${session.shortUrl}/")
        val (status, page) = open("/")
        assertThat(status).isEqualTo(200)
        assertThat(page).contains("Code shown on the TV")
        // The code is what the phone has to prove, so the page can't be the one to tell it.
        assertThat(page).doesNotContain(session.confirmCode)
        assertThat(open("/favicon.ico").first).isEqualTo(404)
    }

    @Test
    fun `without the code nothing is taken, and after five tries it's over`() {
        val wrong = wrongCode()
        repeat(4) { i ->
            assertThat(send("kind" to "m3u", "url" to "http://x/list.m3u", code = wrong)).contains("${4 - i} attempts left")
            assertThat(server.state.value).isInstanceOf(PairingServer.State.Listening::class.java)
        }
        assertThat(send("kind" to "m3u", "url" to "http://x/list.m3u", code = wrong)).contains("Too many attempts")
        comes<PairingServer.State.Failed>()
        assertThat(received()).isNull()
    }

    @Test
    fun `a missing code is a wrong one`() {
        assertThat(send("kind" to "m3u", "url" to "http://x/list.m3u", code = "")).contains("4 attempts left")
        assertThat(received()).isNull()
    }

    @Test
    fun `a wrong digit doesn't cost what was typed`() {
        val page = send(
            "kind" to "emby", "name" to "Attic \"up\" <there>", "url" to "192.168.1.5", "username" to "alex", "password" to "p&ss",
            code = wrongCode(),
        )
        assertThat(page).contains("""value="emby" checked""")
        assertThat(page).doesNotContain("""value="xtream" checked""")
        assertThat(page).contains("""value="Attic &quot;up&quot; &lt;there&gt;"""")
        assertThat(page).contains("""value="192.168.1.5"""")
        assertThat(page).contains("""value="alex"""")
        assertThat(page).contains("""value="p&amp;ss"""")
        assertThat(open("/").second).contains("""value="xtream" checked""")
        assertThat(open("/").second).doesNotContain("alex")
    }

    @Test
    fun `a playlist address of any length arrives whole`() {
        val long = "http://panel.example/get.php?token=" + "abc%20d+".repeat(700)
        send("kind" to "m3u", "name" to "", "url" to long)
        assertThat(arrived().url).isEqualTo(long)
    }
}
