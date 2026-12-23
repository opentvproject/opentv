/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.app.Application
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Keeping a sign-in alive, when a token lasts a week and can be swapped for a new one just once. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TraktSessionTest {
    private lateinit var rig: TraktRig
    private val trakt get() = rig.trakt

    @Before
    fun setUp() {
        rig = TraktRig(RuntimeEnvironment.getApplication())
        rig.signIn()
    }

    @After
    fun tearDown() = rig.close()

    private suspend fun ask(profileId: Long = 1) = rig.session.call(profileId) { userName(it) }

    private suspend fun problemOf(call: suspend () -> Any?): TraktProblem {
        try {
            call()
        } catch (e: TraktException) {
            return e.problem
        }
        fail("went through")
        throw IllegalStateException()
    }

    private val swaps get() = trakt.asked("/oauth/token").size

    /** As it would be found after the app has been closed. */
    private fun onDisk(profileId: Long = 1) = TraktAccounts(rig.context)[profileId]

    @Test
    fun `a token with time left on it is used as it is`() = runBlocking<Unit> {
        repeat(3) { assertThat(ask()).isEqualTo("ada") }
        assertThat(swaps).isEqualTo(0)
    }

    @Test
    fun `a token about to run out is swapped first, and the new pair kept`() = runBlocking<Unit> {
        rig.now += 600_000_000
        assertThat(ask()).isEqualTo("ada")
        assertThat(swaps).isEqualTo(1)
        assertThat(onDisk()?.tokens?.access).isEqualTo("access-2")
        assertThat(onDisk()?.tokens?.refresh).isEqualTo("refresh-2")

        // Good for a week, less an hour.
        rig.now += 604_800_000 - 3_600_001
        ask()
        assertThat(swaps).isEqualTo(1)
        rig.now += 1
        ask()
        assertThat(swaps).isEqualTo(2)
    }

    @Test
    fun `a token with a short life is not swapped at every turn`() {
        val kept = rig.session.keepable(TokenAnswer("a", "r", expiresInSeconds = 1_800))
        assertThat(kept.renewAtMillis - rig.now).isEqualTo(1_620_000)
    }

    @Test
    fun `two calls that find it run out swap it once`() = runBlocking<Unit> {
        rig.now += 700_000_000
        assertThat(List(5) { async { ask() } }.awaitAll()).isEqualTo(List(5) { "ada" })
        assertThat(swaps).isEqualTo(1)
    }

    @Test
    fun `two calls turned down at once swap it once, and are both made again`() = runBlocking<Unit> {
        trakt.access = "another"
        assertThat(List(5) { async { ask() } }.awaitAll()).isEqualTo(List(5) { "ada" })
        assertThat(swaps).isEqualTo(1)
        assertThat(onDisk()?.tokens?.access).isEqualTo("access-2")
    }

    @Test
    fun `the new pair is on disk before anything is done with it`() = runBlocking<Unit> {
        rig.now += 700_000_000
        var atFirstUse: String? = null
        trakt.instead = { request ->
            if (request.path == "/users/settings") atFirstUse = onDisk()?.tokens?.refresh
            null
        }
        ask()
        assertThat(atFirstUse).isEqualTo("refresh-2")
    }

    @Test
    fun `turned down for good, the viewer has to sign in again and nothing else is lost`() = runBlocking<Unit> {
        rig.accounts.change(1) { it?.copy(send = false, syncedAtMillis = 5) }
        trakt.access = "another"
        trakt.refresh = "refresh-7"
        assertThat(problemOf { ask() }).isEqualTo(TraktProblem.SIGN_IN_AGAIN)

        val account = onDisk()!!
        assertThat(account.tokens).isNull()
        assertThat(account.userName).isEqualTo("ada")
        assertThat(account.send).isFalse()
        assertThat(account.syncedAtMillis).isEqualTo(5)

        // And Trakt is not asked in vain from then on.
        val asked = trakt.requests.size
        assertThat(problemOf { ask() }).isEqualTo(TraktProblem.SIGN_IN_AGAIN)
        assertThat(trakt.requests).hasSize(asked)
    }

    @Test
    fun `trouble at Trakt does not sign anybody out`() = runBlocking<Unit> {
        rig.now += 700_000_000
        trakt.instead = { if (it.path == "/oauth/token") trakt.json(503) else null }
        assertThat(problemOf { ask() }).isEqualTo(TraktProblem.TROUBLE)
        assertThat(onDisk()?.tokens?.refresh).isEqualTo("refresh-1")

        trakt.instead = { null }
        assertThat(ask()).isEqualTo("ada")
    }

    @Test
    fun `a new token that is turned down too is not swapped again and again`() = runBlocking<Unit> {
        trakt.instead = { if (it.path == "/users/settings") trakt.json(401) else null }
        assertThat(problemOf { ask() }).isEqualTo(TraktProblem.SIGN_IN_AGAIN)
        assertThat(swaps).isEqualTo(1)
        assertThat(onDisk()?.tokens).isNotNull()
    }

    @Test
    fun `whoever asked for it may leave, but the new pair is kept`() = runBlocking<Unit> {
        rig.now += 700_000_000
        val asked = CountDownLatch(1)
        trakt.instead = {
            if (it.path == "/oauth/token") { asked.countDown(); Thread.sleep(300) }
            null
        }
        val asking = launch(Dispatchers.IO) { ask() }
        assertThat(asked.await(20, TimeUnit.SECONDS)).isTrue()
        asking.cancelAndJoin()
        assertThat(onDisk()?.tokens?.refresh).isEqualTo(trakt.refresh)
        assertThat(trakt.refresh).isEqualTo("refresh-2")
    }

    @Test
    fun `signing out while it is being swapped leaves nothing behind`() = runBlocking<Unit> {
        rig.now += 700_000_000
        trakt.instead = {
            if (it.path == "/oauth/token") rig.accounts.change(1) { null }
            null
        }
        assertThat(problemOf { ask() }).isEqualTo(TraktProblem.SIGN_IN_AGAIN)
        assertThat(onDisk()).isNull()
        assertThat(trakt.bodies("/oauth/revoke").single()["token"].toString()).isEqualTo("\"access-2\"")
    }

    @Test
    fun `each profile has its own`() = runBlocking<Unit> {
        assertThat(problemOf { ask(profileId = 2) }).isEqualTo(TraktProblem.SIGN_IN_AGAIN)
        rig.signIn(profileId = 2)
        assertThat(ask(profileId = 2)).isEqualTo("ada")
        rig.accounts.change(1) { null }
        assertThat(onDisk(1)).isNull()
        assertThat(onDisk(2)?.tokens?.access).isEqualTo("access-1")
    }

    @Test
    fun `an account doesn't give its tokens away when it is printed`() {
        val printed = rig.accounts[1].toString() + rig.accounts.all.value + rig.accounts[1]?.tokens
        assertThat(printed).contains("ada")
        assertThat(printed).doesNotContain("access-1")
        assertThat(printed).doesNotContain("refresh-1")
    }
}
