/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.trakt.TraktSignInState.AskingForCode
import app.opentv.trakt.TraktSignInState.Denied
import app.opentv.trakt.TraktSignInState.Failed
import app.opentv.trakt.TraktSignInState.GaveUp
import app.opentv.trakt.TraktSignInState.ShowCode
import app.opentv.trakt.TraktSignInState.SignedIn
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test

/** From the code on the screen to being signed in, and every way that can end. */
class TraktSignInTest {
    /** What Trakt answers each time it is asked whether the code has been typed in. The last one stays. */
    private var answers = listOf<Response>()
    private var codeAnswer: (Int) -> Response = { Response(200, code(it)) }
    private val codes = AtomicInteger()
    private val polls = AtomicInteger()
    private val kept = CopyOnWriteArrayList<TokenAnswer>()
    private val server = FakeHttpServer {
        if (it.path == "/oauth/device/code") codeAnswer(codes.incrementAndGet())
        else answers[minOf(polls.getAndIncrement(), answers.lastIndex)]
    }
    private val client = TraktClient(OkHttpClient(), TraktConfig("id", server.url, server.url), postGapMillis = 0)

    /** A code that lasts [seconds] by a clock that jumps a second with every look at it. */
    private fun code(number: Int, seconds: Int = 600) =
        """{"device_code":"device-$number","user_code":"CODE$number","verification_url":"https://trakt.tv/activate/","expires_in":$seconds,"interval":1}"""

    private val yes = Response(200, """{"access_token":"a","expires_in":604800,"refresh_token":"r"}""")
    private var clock = 0L

    private fun signIn() = TraktSignIn(client, signedIn = { kept += it }, elapsed = { clock }).run()

    private fun run(vararg polls: Response): List<TraktSignInState> = runBlocking {
        answers = polls.toList()
        signIn().toList()
    }

    @After
    fun tearDown() = server.close()

    @Test
    fun `shows the code and the address until the viewer has typed it in`() {
        val states = run(Response(400), Response(400, "not even JSON"), yes)
        assertThat(states).containsExactly(
            AskingForCode,
            ShowCode("CODE1", "https://trakt.tv/activate", "https://trakt.tv/activate/CODE1", endsAtElapsedMillis = 600_000),
            SignedIn,
        ).inOrder()
        assertThat(kept.single().access).isEqualTo("a")
        assertThat(polls.get()).isEqualTo(3)
        // The code that collects the tokens is not the one on the screen, and stays in here.
        assertThat(states.toString()).doesNotContain("device-1")
    }

    @Test
    fun `a no is a no`() {
        assertThat(run(Response(400), Response(418)).last()).isEqualTo(Denied)
        assertThat(kept).isEmpty()
        assertThat(codes.get()).isEqualTo(1)
    }

    @Test
    fun `a code that is no good any more is replaced by itself`() {
        val states = run(Response(410), Response(404), Response(409), yes)
        assertThat(states.filterIsInstance<ShowCode>().map { it.code }).containsExactly("CODE1", "CODE2", "CODE3", "CODE4").inOrder()
        assertThat(states.last()).isEqualTo(SignedIn)
    }

    @Test
    fun `a code is replaced when its time is up, and after an hour nobody seems to be there`() {
        codeAnswer = { Response(200, code(it, seconds = 1)) }
        val states = run(Response(400))
        assertThat(states.filterIsInstance<ShowCode>()).hasSize(6)
        assertThat(states.last()).isEqualTo(GaveUp)
        assertThat(polls.get()).isEqualTo(0)
    }

    @Test
    fun `the Wi-Fi may drop and Trakt may stumble while the code is still good`() {
        assertThat(run(Response(503), Response(502), yes).last()).isEqualTo(SignedIn)
        assertThat(codes.get()).isEqualTo(1)
    }

    @Test
    fun `asked to slow down, it does`() {
        val before = System.nanoTime()
        assertThat(run(Response(429), yes).last()).isEqualTo(SignedIn)
        // One second, and then six.
        assertThat((System.nanoTime() - before) / 1_000_000).isAtLeast(6_900)
        assertThat(polls.get()).isEqualTo(2)
    }

    @Test
    fun `no code, and the reason why`() {
        codeAnswer = { Response(403) }
        assertThat(run()).containsExactly(AskingForCode, Failed(TraktProblem.APP_REFUSED, 403)).inOrder()
        codeAnswer = { Response(500) }
        assertThat(run().last()).isEqualTo(Failed(TraktProblem.TROUBLE, 500))
        codeAnswer = { Response(200, "<html>") }
        assertThat(run().last()).isEqualTo(Failed(TraktProblem.UNEXPECTED, 200))
    }

    @Test
    fun `an app Trakt no longer accepts doesn't keep asking`() {
        assertThat(run(Response(403)).last()).isEqualTo(Failed(TraktProblem.APP_REFUSED, 403))
        assertThat(polls.get()).isEqualTo(1)
    }

    @Test
    fun `leaving the page just as Trakt says yes still counts`() = runBlocking<Unit> {
        val asked = CountDownLatch(1)
        val slow = FakeHttpServer {
            if (it.path == "/oauth/device/code") Response(200, code(1)) else { asked.countDown(); Thread.sleep(300); yes }
        }
        val client = TraktClient(OkHttpClient(), TraktConfig("id", slow.url, slow.url), postGapMillis = 0)
        val page = launch(Dispatchers.IO) {
            TraktSignIn(client, signedIn = { kept += it }, elapsed = { clock }).run().collect {}
        }
        assertThat(asked.await(20, TimeUnit.SECONDS)).isTrue()
        page.cancelAndJoin()
        assertThat(kept).hasSize(1)
        slow.close()
    }
}
