/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.app.Application
import app.opentv.data.model.PlaybackPosition
import app.opentv.player.WatchEvent
import app.opentv.player.WatchEvent.Kind
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** All of it put together, the way the settings page and the player use it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TraktTest {
    private lateinit var rig: TraktRig
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val trakt by lazy {
        Trakt(rig.context, rig.trakt.config, rig.http, rig.db, rig.catalog, scope, now = { rig.now }, postGapMillis = 0)
    }

    @Before
    fun setUp() {
        rig = TraktRig(RuntimeEnvironment.getApplication())
    }

    @After
    fun tearDown() {
        scope.cancel()
        rig.close()
    }

    private suspend fun status(wanted: (TraktStatus?) -> Boolean): TraktStatus? =
        withTimeout(20_000) { trakt.status(1).first(wanted) }

    private suspend fun eventually(done: suspend () -> Boolean) = withTimeout(20_000) { while (!done()) delay(10) }

    /** Syncs, and waits for how it went. */
    private suspend fun syncNow(): TraktResult {
        rig.now += 1_000
        trakt.syncSoon(1)
        return status { it?.last?.atMillis == rig.now }!!.last!!
    }

    private val lists get() = rig.trakt.asked("/sync/watched/movies").size

    @Test
    fun `from the code on the screen to the first ticks`() = runBlocking<Unit> {
        rig.trakt.film("Dune", 2021, tmdb = 438631).watched("", rig.seconds - 86_400)
        val dune = rig.film("Dune (2021)", tmdb = "438631")
        assertThat(trakt.status(1).first()).isNull()

        val states = trakt.signIn(1).onEach { if (it is TraktSignInState.ShowCode) rig.trakt.codeTyped = true }.toList()
        assertThat(states.map { it::class }).containsExactly(
            TraktSignInState.AskingForCode::class, TraktSignInState.ShowCode::class, TraktSignInState.SignedIn::class,
        ).inOrder()

        val status = status { it?.last != null }
        assertThat(status).isEqualTo(
            TraktStatus("ada", mustSignInAgain = false, send = true, bringIn = true, syncing = false, TraktResult(rig.now, broughtIn = 1)),
        )
        assertThat(rig.record(dune)?.isFinished).isTrue()
        // Nobody else is signed in by that.
        assertThat(trakt.status(2).first()).isNull()
    }

    @Test
    fun `signing out forgets the account here and at Trakt, and leaves the ticks`() = runBlocking<Unit> {
        rig.trakt.film("Dune", 2021).watched("", rig.seconds - 86_400)
        val dune = rig.film("Dune (2021)")
        rig.signIn()
        assertThat(syncNow().broughtIn).isEqualTo(1)
        assertThat(rig.folder.list()).isNotEmpty()

        trakt.signOut(1)
        assertThat(trakt.status(1).first()).isNull()
        eventually { rig.trakt.asked("/oauth/revoke").isNotEmpty() }
        assertThat(rig.trakt.bodies("/oauth/revoke").single().getValue("token").jsonPrimitive.content).isEqualTo("access-1")
        assertThat(rig.folder.list()).isEmpty()
        assertThat(TraktAccounts(rig.context)[1]).isNull()
        assertThat(rig.record(dune)?.isFinished).isTrue()

        // And that is the end of it.
        val before = rig.trakt.requests.size
        trakt.listener.onWatch(WatchEvent(Kind.START, dune, 1, "s", 0, 100_000))
        trakt.syncSoon(1)
        delay(100)
        assertThat(rig.trakt.requests).hasSize(before)
    }

    @Test
    fun `signing out works without the internet too`() = runBlocking<Unit> {
        rig.signIn()
        assertThat(trakt.status(1).first()).isNotNull()
        rig.trakt.close()
        trakt.signOut(1)
        assertThat(trakt.status(1).first()).isNull()
        assertThat(TraktAccounts(rig.context)[1]).isNull()
    }

    @Test
    fun `what is played is passed on, and the sync that follows finds nothing left to do`() = runBlocking<Unit> {
        val film = rig.trakt.film("Dune", 2021)
        val dune = rig.film("Dune (2021)")
        rig.signIn()
        trakt.listener.onWatch(WatchEvent(Kind.START, dune, 1, "s", 0, 100_000))
        trakt.listener.onWatch(WatchEvent(Kind.STOP, dune, 1, "s", 98_000, 100_000))
        rig.played(dune, percent = 98)
        assertThat(syncNow()).isEqualTo(TraktResult(rig.now))
        assertThat(film.viewings[""]).hasSize(1)
        assertThat(rig.record(dune)?.fraction).isWithin(0.001f).of(0.98f)
    }

    @Test
    fun `what was finished while sending was off is not sent when it is on again`() = runBlocking<Unit> {
        val before = rig.trakt.film("Before", 2001)
        val after = rig.trakt.film("After", 2002)
        rig.signIn()
        trakt.setSend(1, false)
        assertThat(trakt.status(1).first()?.send).isFalse()
        rig.played(rig.film("Before (2001)"), percent = 99)

        trakt.setSend(1, true)
        status { it?.send == true }
        rig.played(rig.film("After (2002)"), percent = 99)
        assertThat(syncNow().sent).isEqualTo(1)
        assertThat(before.viewings).isEmpty()
        assertThat(after.viewings).isNotEmpty()
    }

    @Test
    fun `the switches are kept`() = runBlocking<Unit> {
        rig.signIn()
        trakt.setSend(1, false)
        trakt.setBringIn(1, false)
        val kept = TraktAccounts(rig.context)[1]!!
        assertThat(kept.send).isFalse()
        assertThat(kept.bringIn).isFalse()
        assertThat(kept.tokens?.access).isEqualTo("access-1")
        // For somebody who isn't signed in there is nothing to switch.
        trakt.setSend(2, false)
        assertThat(trakt.status(2).first()).isNull()
    }

    @Test
    fun `several reasons to sync at once make for one sync`() = runBlocking<Unit> {
        rig.signIn()
        repeat(5) { trakt.syncSoon(1, inMillis = 150) }
        status { it?.last != null }
        delay(300)
        assertThat(lists).isEqualTo(1)
    }

    @Test
    fun `opening the app syncs when it has been half an hour`() = runTest {
        rig.signIn()
        trakt.appOpened()
        assertThat(lists).isEqualTo(1)
        rig.now += 29 * 60_000
        trakt.appOpened()
        assertThat(lists).isEqualTo(1)
        rig.now += 2 * 60_000
        trakt.appOpened()
        assertThat(lists).isEqualTo(2)

        // One that failed is no reason to wait.
        rig.now += 31 * 60_000
        rig.trakt.instead = { rig.trakt.json(502) }
        trakt.appOpened()
        rig.trakt.instead = { null }
        trakt.appOpened()
        assertThat(trakt.status(1).first()?.last).isEqualTo(TraktResult(rig.now))
    }

    @Test
    fun `opening the app does nothing for those who aren't signed in`() = runTest {
        trakt.appOpened()
        assertThat(rig.trakt.requests).isEmpty()
    }

    @Test
    fun `a show opened for the first time has its ticks`() = runBlocking<Unit> {
        rig.trakt.show("Dark", 2017).watched("1x1", rig.seconds - 86_400)
        rig.show("d", "Dark", 2017)
        rig.signIn()
        assertThat(syncNow().broughtIn).isEqualTo(0)
        val first = rig.episode("d", 1, 1)
        val second = rig.episode("d", 1, 2)
        trakt.episodesStored(rig.source, "d")
        eventually { rig.record(first) != null }
        assertThat(rig.record(first)).isEqualTo(PlaybackPosition.watched(1, first, rig.now - rig.now % 1_000 - 86_401_000))
        assertThat(rig.record(second)).isNull()
    }

    @Test
    fun `turned down for good, the page says so and the rest stays`() = runBlocking<Unit> {
        rig.signIn { it.copy(bringIn = false) }
        rig.trakt.renew() // Somebody else used the refresh token, or signed this app out on trakt.tv.
        trakt.syncSoon(1)
        val status = status { it?.mustSignInAgain == true }!!
        assertThat(status.userName).isEqualTo("ada")
        assertThat(status.bringIn).isFalse()
    }
}
