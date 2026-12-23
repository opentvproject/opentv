/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.app.Application
import app.opentv.data.repo.TitleIdentity
import app.opentv.player.WatchEvent
import app.opentv.player.WatchEvent.Kind
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What Trakt is told while something plays, and what comes after. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TraktScrobblerTest {
    private lateinit var rig: TraktRig
    private val trakt get() = rig.trakt
    private val lookedUp = CopyOnWriteArrayList<String>()
    private val syncs = CopyOnWriteArrayList<Pair<Long, Long>>()
    private lateinit var scrobbler: TraktScrobbler

    @Before
    fun setUp() {
        rig = TraktRig(RuntimeEnvironment.getApplication())
        rig.signIn()
        scrobbler = scrobbler { lookedUp += it; rig.catalog.identify(it) }
    }

    private fun scrobbler(identify: suspend (String) -> TitleIdentity?) = TraktScrobbler(
        rig.accounts, rig.session, rig.sync, identify,
        identifyStored = { rig.catalog.identifyStored(listOf(it))[it] },
        syncSoon = { profile, inMillis -> syncs += profile to inMillis },
        now = { rig.now },
    )

    @After
    fun tearDown() = rig.close()

    private suspend fun tell(kind: Kind, key: String, position: Long = 0, duration: Long = 100_000, profileId: Long = 1) =
        scrobbler.onWatch(WatchEvent(kind, key, profileId, "s", position, duration))

    private val said get() = trakt.requests.filter { it.path.startsWith("/scrobble/") }.map { it.path.substringAfterLast('/') to it.body }

    @Test
    fun `a film from start to end`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021, tmdb = 438631)
        val dune = rig.film("4K - Dune (2021)", tmdb = "438631", imdb = "tt1160419")
        tell(Kind.START, dune)
        tell(Kind.PROGRESS, dune, 10_000)
        tell(Kind.PAUSE, dune, 33_333)
        tell(Kind.RESUME, dune, 33_333)
        tell(Kind.STOP, dune, 99_000)

        val movie = """"movie":{"title":"Dune","year":2021,"ids":{"imdb":"tt1160419","tmdb":438631}}"""
        assertThat(said).containsExactly(
            "start" to """{"progress":0.0,$movie}""",
            "pause" to """{"progress":33.33,$movie}""",
            "start" to """{"progress":33.33,$movie}""",
            "stop" to """{"progress":99.0,$movie}""",
        ).inOrder()
        assertThat(film.viewings[""]).hasSize(1)
        // The name was worked out once.
        assertThat(lookedUp).hasSize(1)
        // And the rest is left to a sync, a little later.
        assertThat(syncs).containsExactly(1L to 10_000L)
        assertThat(rig.store.read(1).told[dune]).isEqualTo(TraktMemory.Told(rig.seconds, rig.now))
    }

    @Test
    fun `an episode goes by its show, season and number`() = runBlocking<Unit> {
        trakt.show("Dark", 2017)
        rig.show("d", "EN - Dark", 2017, imdb = "tt5753856")
        val episode = rig.episode("d", 2, 5)
        tell(Kind.START, episode, 50_000)
        assertThat(said.single().second).isEqualTo(
            """{"progress":50.0,"show":{"title":"Dark","year":2017,"ids":{"imdb":"tt5753856"}},"episode":{"season":2,"number":5}}""",
        )
    }

    @Test
    fun `a title without numbers goes by name and year, and one without either isn't told at all`() = runBlocking<Unit> {
        tell(Kind.START, rig.film("Dune (2021)"))
        assertThat(said.single().second).isEqualTo("""{"progress":0.0,"movie":{"title":"Dune","year":2021,"ids":{}}}""")
        tell(Kind.START, rig.film("Dune"))
        tell(Kind.STOP, "movie:99999", 99_000)
        assertThat(said).hasSize(1)
    }

    @Test
    fun `live television, recordings and other profiles are nobody's business`() = runBlocking<Unit> {
        val dune = rig.film("Dune (2021)")
        tell(Kind.START, "rec:5")
        tell(Kind.START, "live:5")
        tell(Kind.START, "https://provider.example/user/password/5.ts")
        tell(Kind.START, dune, profileId = 2)
        tell(Kind.STOP, dune, 99_000, profileId = 2)
        tell(Kind.MARKED_WATCHED, dune, profileId = 2)
        assertThat(trakt.requests).isEmpty()
        assertThat(lookedUp).isEmpty()
        assertThat(syncs).isEmpty()
    }

    @Test
    fun `nothing is told while sending is off`() = runBlocking<Unit> {
        rig.signIn { it.copy(send = false) }
        val dune = rig.film("Dune (2021)")
        tell(Kind.START, dune)
        tell(Kind.STOP, dune, 99_000)
        assertThat(trakt.requests).isEmpty()
        assertThat(syncs).isEmpty()
    }

    @Test
    fun `80 percent makes a viewing, and a hair less doesn't`() = runBlocking<Unit> {
        trakt.film("Dune", 2021)
        val dune = rig.film("Dune (2021)")
        tell(Kind.STOP, dune, 79_999)
        assertThat(said.last().second).startsWith("""{"progress":79.99,""")
        assertThat(syncs).isEmpty()
        assertThat(rig.store.read(1).told).isEmpty()

        tell(Kind.STOP, dune, 80_000)
        assertThat(syncs).hasSize(1)
        assertThat(rig.store.read(1).told.keys).containsExactly(dune)
    }

    @Test
    fun `a length nobody knows, and a position past the end`() = runBlocking<Unit> {
        val dune = rig.film("Dune (2021)")
        tell(Kind.START, dune, 5_000, duration = 0)
        tell(Kind.START, dune, 5_000, duration = -9_223_372_036_854_775_807)
        tell(Kind.PAUSE, dune, 120_000)
        assertThat(said.map { it.second.substringBefore(',') }).containsExactly("""{"progress":0.0""", """{"progress":0.0""", """{"progress":100.0""").inOrder()
    }

    @Test
    fun `leaving at once, and stopping twice, are not problems`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021)
        val dune = rig.film("Dune (2021)")
        tell(Kind.STOP, dune, 500) // 422
        tell(Kind.STOP, dune, 99_000)
        tell(Kind.STOP, dune, 99_000) // 409
        tell(Kind.STOP, rig.film("Our wedding (2019)"), 99_000) // 404
        assertThat(film.viewings[""]).hasSize(1)
        assertThat(rig.accounts[1]?.last).isNull()
        assertThat(rig.store.read(1).told.keys).containsExactly(dune)
        assertThat(syncs).hasSize(3)
    }

    @Test
    fun `without internet the end is still followed by a sync, and the page hears why`() = runBlocking<Unit> {
        trakt.film("Dune", 2021)
        val dune = rig.film("Dune (2021)")
        trakt.instead = { trakt.json(503) }
        for (kind in listOf(Kind.START, Kind.STOP)) {
            try {
                tell(kind, dune, 99_000)
                fail("the reporter has to hear of it")
            } catch (e: TraktException) {
                assertThat(e.problem).isEqualTo(TraktProblem.TROUBLE)
            }
        }
        assertThat(rig.accounts[1]?.last).isEqualTo(TraktResult(rig.now, problem = TraktProblem.TROUBLE, code = 503))
        assertThat(syncs).hasSize(1)

        // Which then sends it, with the time it was watched.
        val end = rig.now
        rig.played(dune, percent = 99)
        rig.now += 86_400_000
        trakt.instead = { null }
        rig.sync.sync(1)
        assertThat(trakt.titles.single().viewings[""]).containsExactly(end / 1_000)
    }

    @Test
    fun `a full account is said to be full`() = runBlocking<Unit> {
        trakt.instead = { trakt.json(420) }
        runCatching { tell(Kind.START, rig.film("Dune (2021)")) }
        assertThat(rig.accounts[1]?.last?.problem).isEqualTo(TraktProblem.ACCOUNT_FULL)
    }

    @Test
    fun `a viewing told while it played is there once, whatever the sync finds`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021)
        val dune = rig.film("Dune (2021)")
        tell(Kind.START, dune)
        tell(Kind.STOP, dune, 97_000)
        rig.played(dune, percent = 97)
        rig.sync.sync(1)
        rig.now += 86_400_000
        rig.sync.sync(1)
        assertThat(film.viewings[""]).hasSize(1)
        assertThat(rig.record(dune)?.positionMillis).isEqualTo(97 * 60_000L)
    }

    @Test
    fun `a tick by hand is followed by a sync, and one taken off is remembered`() = runBlocking<Unit> {
        trakt.film("Dune", 2021)
        val dune = rig.film("Dune (2021)")
        rig.ticked(dune)
        tell(Kind.MARKED_WATCHED, dune)
        assertThat(syncs).containsExactly(1L to 5_000L)
        rig.sync.sync(1)

        rig.now += 3_600_000
        rig.db.positions().delete(1, dune)
        tell(Kind.MARKED_UNWATCHED, dune)
        assertThat(syncs).hasSize(2)
        val memory = rig.store.read(1)
        assertThat(memory.removals.keys).containsExactly(dune)
        assertThat(memory.known[dune]).isEqualTo(rig.seconds)
        // Nothing yet: the viewer may want it back.
        assertThat(trakt.asked("/sync/history/remove")).isEmpty()
    }

    @Test
    fun `a tick taken off counts here even when Trakt mustn't or can't hear of it`() = runBlocking<Unit> {
        val dune = rig.film("Dune (2021)")
        rig.accounts.change(1) { it?.copy(tokens = null) }
        tell(Kind.MARKED_UNWATCHED, dune)
        assertThat(rig.store.read(1).known).containsKey(dune)
        assertThat(rig.store.read(1).removals).containsKey(dune)

        rig.accounts.change(1) { it?.copy(send = false) }
        val heat = rig.film("Heat (1995)")
        tell(Kind.MARKED_UNWATCHED, heat)
        assertThat(rig.store.read(1).known).containsKey(heat)
        assertThat(rig.store.read(1).removals).doesNotContainKey(heat)
        assertThat(trakt.requests).isEmpty()
    }
}
