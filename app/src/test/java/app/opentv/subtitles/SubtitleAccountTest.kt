/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SubtitleAccountTest {
    private var password = "right"
    private var tokens = 0
    private var good = setOf<String>()
    private val server = FakeHttpServer { request ->
        val token = request.headers["authorization"]?.removePrefix("Bearer ")
        when (request.path) {
            "/login" -> if ("\"$password\"" in request.body) {
                val given = "token-${++tokens}"
                good = setOf(given)
                Response(200, """{"token":"$given","base_url":"api.opensubtitles.com"}""")
            } else {
                Response(401, """{"message":"Error, invalid username/password"}""")
            }
            "/logout" -> Response(200, "{}").also { good = good - token.orEmpty() }
            else -> if (token == null || token in good) Response(200, """{"link":"http://x/","remaining":4}""") else Response(401, "{}")
        }
    }
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val client = OpenSubtitlesClient(OkHttpClient(), OpenSubtitlesConfig("key", "${server.url}/".toHttpUrl())) { }
    private var now = 1_000_000L

    /** Also what the next run of the app has. */
    private fun account() = SubtitleAccount(context, client) { now }
    private val account = account()

    @After fun close() = server.close()

    private fun logins() = server.requests.count { it.path == "/login" }
    private fun lastToken() = server.requests.last().headers["authorization"]
    private suspend fun SubtitleAccount.download() = asViewer { client.ticket(1, it) }

    @Test fun `a sign-in is kept`() = runBlocking<Unit> {
        assertThat(account.viewer.value).isNull()
        account.signIn(" ada ", "right")

        assertThat(account.viewer.value).isEqualTo(SubtitleViewer("ada", mustSignInAgain = false))
        val nextRun = account()
        assertThat(nextRun.viewer.value).isEqualTo(SubtitleViewer("ada", mustSignInAgain = false))
        nextRun.download()
        assertThat(lastToken()).isEqualTo("Bearer token-1")
        assertThat(logins()).isEqualTo(1)
    }

    @Test fun `without an account nobody is asked for one`() = runBlocking<Unit> {
        account.download()
        assertThat(lastToken()).isNull()
        assertThat(logins()).isEqualTo(0)
    }

    @Test fun `a wrong password changes nothing`() = runBlocking<Unit> {
        account.signIn("ada", "right")
        val problem = runCatching { account.signIn("bob", "wrong") }.exceptionOrNull() as SubtitleException
        assertThat(problem.problem).isEqualTo(SubtitleProblem.WRONG_LOGIN)
        assertThat(account.viewer.value?.userName).isEqualTo("ada")
    }

    @Test fun `a token is renewed after a day`() = runBlocking<Unit> {
        account.signIn("ada", "right")
        now += 22 * 3_600_000L
        account.download()
        assertThat(lastToken()).isEqualTo("Bearer token-1")
        now += 2 * 3_600_000L
        assertThat(account.passInHand()).isNull()
        account.download()
        assertThat(lastToken()).isEqualTo("Bearer token-2")
        assertThat(logins()).isEqualTo(2)
    }

    @Test fun `a token turned down before its time is renewed once`() = runBlocking<Unit> {
        account.signIn("ada", "right")
        good = emptySet()
        account.download()
        assertThat(lastToken()).isEqualTo("Bearer token-2")
        assertThat(logins()).isEqualTo(2)
    }

    @Test fun `when the password was changed there, downloads go on without the account`() = runBlocking<Unit> {
        account.signIn("ada", "right")
        password = "changed"
        good = emptySet()
        account.download()

        assertThat(lastToken()).isNull()
        assertThat(account.viewer.value).isEqualTo(SubtitleViewer("ada", mustSignInAgain = true))
        // And the one that doesn't work isn't tried again, now or after a restart.
        account.download()
        account().download()
        assertThat(logins()).isEqualTo(2)

        account.signIn("ada", "changed")
        assertThat(account.viewer.value).isEqualTo(SubtitleViewer("ada", mustSignInAgain = false))
    }

    @Test fun `signing out is told there and forgotten here`() = runBlocking<Unit> {
        account.signIn("ada", "right")
        account.signOut()
        assertThat(account.viewer.value).isNull()
        assertThat(server.requests.last().method).isEqualTo("DELETE")
        assertThat(good).isEmpty()
        assertThat(context.getSharedPreferences(SubtitleAccount.FILE, 0).all).isEmpty()
    }

    @Test fun `signing in as somebody else signs the first one out`() = runBlocking<Unit> {
        account.signIn("ada", "right")
        account.signIn("bob", "right")
        assertThat(server.requests.map { it.path }).containsExactly("/login", "/login", "/logout").inOrder()
        assertThat(server.requests.last().headers["authorization"]).isEqualTo("Bearer token-1")
        assertThat(account.viewer.value?.userName).isEqualTo("bob")
    }

    /** A backup and the device sync carry the app's settings, and nothing from any other file. */
    @Test fun `the password stays out of the settings`() = runBlocking<Unit> {
        // Nothing that could be in there by chance: "ada" was, once, in the random number that a device goes by.
        password = "correct horse"
        account.signIn("ada lovelace", password)
        assertThat(account.viewer.value?.userName).isEqualTo("ada lovelace")
        val settings = AppSettings.get(context).rawPreferences().toString()
        assertThat(settings).doesNotContain("ada lovelace")
        assertThat(settings).doesNotContain("correct horse")
        assertThat(SubtitleAccount.FILE).isNotEqualTo("opentv_settings")
    }
}
