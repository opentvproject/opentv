/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.app.Application
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What gets a tick here, what goes to Trakt, and what is left alone. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TraktSyncTest {
    private lateinit var rig: TraktRig
    private val trakt get() = rig.trakt
    private val hour = 3_600_000L

    @Before
    fun setUp() {
        rig = TraktRig(RuntimeEnvironment.getApplication())
        rig.signIn()
    }

    @After
    fun tearDown() = rig.close()

    private suspend fun sync(profileId: Long = 1): TraktResult {
        rig.sync.sync(profileId)
        return rig.accounts[profileId]!!.last!!
    }

    private suspend fun isTicked(key: String, profileId: Long = 1) = rig.record(key, profileId)?.isFinished == true

    private fun later(millis: Long = hour) { rig.now += millis }

    // ---- From Trakt to here -------------------------------------------------------------------

    @Test
    fun `what was watched elsewhere gets a tick, with the time it was watched`() = runBlocking<Unit> {
        trakt.film("Dune", 2021, tmdb = 438631).watched("", rig.seconds - 5_000)
        trakt.film("Heat", 1995)
        trakt.show("Dark", 2017, imdb = "tt5753856").watched("1x1", rig.seconds - 900).watched("1x3", rig.seconds - 800)
        val dune = rig.film("4K - Dune (2021)", tmdb = "438631")
        val heat = rig.film("Heat (1995)")
        rig.show("d", "Dark", 2017, imdb = "tt5753856")
        val episodes = (1..3).map { rig.episode("d", 1, it) }

        val result = sync()

        assertThat(rig.record(dune)).isEqualTo(PlaybackPosition.watched(1, dune, (rig.seconds - 5_000) * 1_000))
        assertThat(isTicked(heat)).isFalse()
        assertThat(episodes.map { isTicked(it) }).containsExactly(true, false, true).inOrder()
        assertThat(result).isEqualTo(TraktResult(rig.now, sent = 0, broughtIn = 3))
        assertThat(trakt.requests.none { it.path == "/sync/history" }).isTrue()

        // Nothing has changed, so nothing happens.
        later()
        assertThat(sync()).isEqualTo(TraktResult(rig.now, sent = 0, broughtIn = 0))
    }

    @Test
    fun `every copy of a film gets the tick, and it counts as one`() = runBlocking<Unit> {
        trakt.film("Dune", 2021, tmdb = 438631).watched("", rig.seconds - 5_000)
        val other = rig.db.sources().insert(Source(name = "T", kind = SourceKind.JELLYFIN, url = "http://127.0.0.1:1/y"))
        val copies = listOf(rig.film("4K - Dune", 2021), rig.film("Dune", tmdb = "438631"), rig.film("Dune (2021)", source = other))
        assertThat(sync().broughtIn).isEqualTo(1)
        for (copy in copies) assertThat(isTicked(copy)).isTrue()
    }

    @Test
    fun `a title that is only like it is left alone`() = runBlocking<Unit> {
        trakt.film("Dune", 2021, tmdb = 438631).watched("", rig.seconds - 5_000)
        trakt.show("The Office", 2005).watched("1x1", rig.seconds - 5_000)
        val others = listOf(rig.film("Dune (1984)"), rig.film("Dune"), rig.film("Dune (2020)"), rig.film("Dune World (2021)"), rig.film("Dune", 2021, tmdb = "1"))
        rig.show("uk", "The Office", 2001)
        val episode = rig.episode("uk", 1, 1)
        assertThat(sync().broughtIn).isEqualTo(0)
        for (key in others + episode) assertThat(rig.record(key)).isNull()
    }

    @Test
    fun `a film and a show with the same number are not mixed up`() = runBlocking<Unit> {
        trakt.film("A film", 2000, tmdb = 7).watched("", rig.seconds - 5_000)
        rig.show("s", "A show", 2000, tmdb = "7")
        val episode = rig.episode("s", 1, 1)
        sync()
        assertThat(rig.record(episode)).isNull()
    }

    @Test
    fun `someone watching it again keeps their place`() = runBlocking<Unit> {
        trakt.film("Dune", 2021).watched("", rig.seconds - 86_400)
        val dune = rig.film("Dune (2021)")
        rig.played(dune, percent = 40)
        val before = rig.record(dune)

        sync()
        assertThat(rig.record(dune)).isEqualTo(before)
        later()
        sync()
        assertThat(rig.record(dune)).isEqualTo(before)
    }

    @Test
    fun `what was started here and finished elsewhere gets a tick`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021)
        val dune = rig.film("Dune (2021)")
        rig.played(dune, percent = 40)
        later()
        film.watched("", rig.seconds)
        later()
        assertThat(sync().broughtIn).isEqualTo(1)
        assertThat(isTicked(dune)).isTrue()
    }

    @Test
    fun `a finished viewing here is not replaced by a plain tick`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021)
        val dune = rig.film("Dune (2021)")
        rig.played(dune, percent = 97)
        val before = rig.record(dune)
        later()
        film.watched("", rig.seconds)
        assertThat(sync()).isEqualTo(TraktResult(rig.now, sent = 0, broughtIn = 0))
        assertThat(rig.record(dune)).isEqualTo(before)
    }

    @Test
    fun `a tick taken off here stays off, until it is watched elsewhere once more`() = runBlocking<Unit> {
        rig.signIn { it.copy(send = false) }
        val film = trakt.film("Dune", 2021).watched("", rig.seconds - 5_000)
        val dune = rig.film("Dune (2021)")
        sync()
        assertThat(isTicked(dune)).isTrue()

        rig.untick(dune)
        later()
        assertThat(sync().broughtIn).isEqualTo(0)
        assertThat(rig.record(dune)).isNull()

        film.watched("", rig.seconds)
        later()
        assertThat(sync().broughtIn).isEqualTo(1)
        assertThat(isTicked(dune)).isTrue()
    }

    @Test
    fun `history cleared in My View does not come back, and stays at Trakt`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021).watched("", rig.seconds - 5_000)
        val dune = rig.film("Dune (2021)")
        sync()
        rig.db.positions().deleteForProfile(1)
        later()
        assertThat(sync()).isEqualTo(TraktResult(rig.now))
        assertThat(rig.record(dune)).isNull()
        assertThat(film.viewings[""]).hasSize(1)
    }

    @Test
    fun `episodes get their ticks when they are stored, without asking Trakt again`() = runBlocking<Unit> {
        trakt.show("Dark", 2017).watched("1x1", rig.seconds - 900).watched("2x1", rig.seconds - 800)
        rig.show("d", "Dark", 2017)
        sync()
        val asked = trakt.requests.size

        val episodes = listOf(rig.episode("d", 1, 1), rig.episode("d", 1, 2), rig.episode("d", 2, 1))
        rig.sync.episodesStored(rig.source, "d")
        assertThat(episodes.map { isTicked(it) }).containsExactly(true, false, true).inOrder()
        assertThat(trakt.requests).hasSize(asked)

        // The page is opened again, and stores them again.
        rig.untick(episodes[0])
        rig.sync.episodesStored(rig.source, "d")
        assertThat(isTicked(episodes[0])).isFalse()
    }

    /** A provider's list often has no year. It comes with the details, once the page is open. */
    @Test
    fun `episodes get their ticks when the show turns out to be on the list`() = runBlocking<Unit> {
        trakt.show("Dark", 2017).watched("1x1", rig.seconds - 900)
        rig.show("d", "Dark")
        val episode = rig.episode("d", 1, 1)
        sync()
        rig.sync.episodesStored(rig.source, "d")
        assertThat(isTicked(episode)).isFalse()

        val row = rig.db.series().byProviderId(rig.source, "d")!!
        rig.db.series().upsertAll(listOf(row.copy(year = 2017)))
        rig.sync.episodesStored(rig.source, "d")
        assertThat(isTicked(episode)).isTrue()
    }

    @Test
    fun `a show being watched all over again starts without ticks`() = runBlocking<Unit> {
        trakt.show("Dark", 2017).watched("1x1", rig.seconds - 900).watched("1x2", rig.seconds - 100).resetAt = rig.seconds - 500
        rig.show("d", "Dark", 2017)
        val first = rig.episode("d", 1, 1)
        val second = rig.episode("d", 1, 2)
        sync()
        assertThat(isTicked(first)).isFalse()
        assertThat(isTicked(second)).isTrue()
    }

    @Test
    fun `nothing comes in while that is switched off, and it is made up for later`() = runBlocking<Unit> {
        rig.signIn { it.copy(bringIn = false) }
        trakt.film("Dune", 2021).watched("", rig.seconds - 5_000)
        trakt.show("Dark", 2017).watched("1x1", rig.seconds - 900)
        val dune = rig.film("Dune (2021)")
        rig.show("d", "Dark", 2017)
        val episode = rig.episode("d", 1, 1)
        sync()
        rig.sync.episodesStored(rig.source, "d")
        assertThat(rig.record(dune)).isNull()
        assertThat(rig.record(episode)).isNull()

        rig.accounts.change(1) { it?.copy(bringIn = true) }
        assertThat(sync().broughtIn).isEqualTo(2)
    }

    @Test
    fun `a viewing dated in the future does not get ahead of everything else`() = runBlocking<Unit> {
        trakt.film("Dune", 2021).watched("", rig.seconds + 86_400 * 365)
        val dune = rig.film("Dune (2021)")
        sync()
        assertThat(rig.record(dune)?.updatedAtMillis).isEqualTo(rig.now)
    }

    @Test
    fun `titles of a provider that is switched off are not touched`() = runBlocking<Unit> {
        trakt.film("Dune", 2021).watched("", rig.seconds - 5_000)
        val off = rig.db.sources().insert(Source(name = "T", kind = SourceKind.M3U, url = "http://127.0.0.1:1/y", enabled = false))
        val dune = rig.film("Dune (2021)", source = off)
        sync()
        assertThat(rig.record(dune)).isNull()
    }

    // ---- From here to Trakt -------------------------------------------------------------------

    @Test
    fun `what was finished here and Trakt lacks is sent, with the time it was finished`() = runBlocking<Unit> {
        val dune = trakt.film("Dune", 2021, tmdb = 438631)
        val dark = trakt.show("Dark", 2017)
        rig.show("d", "Dark", 2017)
        rig.played(rig.film("Dune", tmdb = "438631"), percent = 97, at = rig.now - 9 * hour)
        rig.ticked(rig.episode("d", 1, 1), at = rig.now - 2 * hour)
        rig.ticked(rig.episode("d", 2, 4), at = rig.now - hour)
        rig.played(rig.episode("d", 2, 5), percent = 60)

        assertThat(sync()).isEqualTo(TraktResult(rig.now, sent = 3, broughtIn = 0))

        assertThat(dune.viewings).containsExactly("", listOf(rig.seconds - 9 * 3_600))
        assertThat(dark.viewings).containsExactly("1x1", listOf(rig.seconds - 2 * 3_600), "2x4", listOf(rig.seconds - 3_600))
        assertThat(trakt.asked("/sync/history")).hasSize(1)

        // Once only.
        later()
        assertThat(sync()).isEqualTo(TraktResult(rig.now))
        assertThat(trakt.asked("/sync/history")).hasSize(1)
    }

    /** A TV box without a clock of its own thinks it is 1970 until it has been online. */
    @Test
    fun `what was watched before the device was told the date goes without one`() = runBlocking<Unit> {
        val dune = trakt.film("Dune", 2021)
        val dark = trakt.show("Dark", 2017)
        rig.ticked(rig.film("Dune (2021)"), at = 90_000)
        rig.show("d", "Dark (2017)")
        rig.ticked(rig.episode("d", 1, 1), at = 0)
        rig.ticked(rig.episode("d", 1, 2), at = rig.now + 86_400_000)
        assertThat(sync().sent).isEqualTo(3)
        val sent = trakt.bodies("/sync/history").single().toString()
        assertThat(Regex(""""watched_at":"unknown"""").findAll(sent).toList()).hasSize(2)
        assertThat(dune.viewings).containsExactly("", listOf(0L))
        assertThat(dark.viewings).containsExactly("1x1", listOf(0L), "1x2", listOf(rig.seconds))
        later()
        assertThat(sync()).isEqualTo(TraktResult(rig.now))
    }

    @Test
    fun `what Trakt has already is not sent, even if it is newer here`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021).watched("", rig.seconds - 86_400)
        val show = trakt.show("Dark", 2017).watched("1x1", rig.seconds - 86_400)
        rig.played(rig.film("Dune (2021)"), percent = 100)
        rig.show("d", "Dark (2017)")
        rig.ticked(rig.episode("d", 1, 1))
        assertThat(sync().sent).isEqualTo(0)
        assertThat(film.viewings[""]).hasSize(1)
        assertThat(show.viewings["1x1"]).hasSize(1)
    }

    /** The provider says 2021 and Trakt 2020: most likely the same film, and then this would count it twice. */
    @Test
    fun `what Trakt probably has is not sent`() = runBlocking<Unit> {
        trakt.film("Dune", 2020).watched("", rig.seconds - 86_400)
        trakt.film("Dune", 2021)
        trakt.show("Dark", 2018).watched("1x1", rig.seconds - 86_400)
        val dark = trakt.show("Dark", 2017)
        rig.ticked(rig.film("Dune (2021)"))
        rig.show("d", "Dark", 2017)
        rig.ticked(rig.episode("d", 1, 1))
        rig.ticked(rig.episode("d", 1, 2))
        assertThat(sync().sent).isEqualTo(1)
        // The other Dark doesn't have the second episode, whichever of them it is.
        assertThat(dark.viewings.keys).containsExactly("1x2")
    }

    @Test
    fun `a film ticked in several copies is sent once`() = runBlocking<Unit> {
        val dune = trakt.film("Dune", 2021, tmdb = 438631, imdb = "tt1160419")
        val heat = trakt.film("Heat", 1995, tmdb = 949)
        rig.ticked(rig.film("Dune", 2021), at = rig.now - hour)
        rig.ticked(rig.film("Dune: Part One", 2021, tmdb = "438631"), at = rig.now - 3 * hour)
        rig.ticked(rig.film("Dune", 2021, tmdb = "438631", imdb = "tt1160419"), at = rig.now - 2 * hour)
        rig.ticked(rig.film("Duna", 2021, imdb = "tt1160419"))
        rig.ticked(rig.film("Heat", 1995, tmdb = "949"))

        assertThat(sync().sent).isEqualTo(2)
        assertThat(dune.viewings[""]).containsExactly(rig.seconds)
        assertThat(heat.viewings[""]).hasSize(1)
        later()
        assertThat(sync().sent).isEqualTo(0)
    }

    @Test
    fun `two films of the same name and year are both sent if their numbers differ`() = runBlocking<Unit> {
        val one = trakt.film("The Kitchen", 2023, tmdb = 1)
        val two = trakt.film("The Kitchen", 2023, tmdb = 2)
        rig.ticked(rig.film("The Kitchen", 2023, tmdb = "1"))
        rig.ticked(rig.film("The Kitchen", 2023, tmdb = "2"))
        assertThat(sync().sent).isEqualTo(2)
        assertThat(listOf(one, two).map { it.viewings[""]?.size }).containsExactly(1, 1)
    }

    /** To Trakt, a show without episodes means all of them. */
    @Test
    fun `an episode without a proper number is never sent`() = runBlocking<Unit> {
        trakt.show("Dark", 2017)
        rig.show("d", "Dark", 2017)
        rig.ticked(rig.episode("d", 1, 0))
        rig.ticked(rig.episode("d", -1, 3))
        rig.ticked(rig.episode("d", 0, 2))
        sync()
        val shows = trakt.bodies("/sync/history").single().getValue("shows").jsonArray
        assertThat(shows.single().jsonObject["seasons"].toString()).startsWith("""[{"number":0,"episodes":[{"number":2,""")
    }

    @Test
    fun `too little to go on is not sent, but is once more is known`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021)
        val dune = rig.film("Dune")
        rig.ticked(dune)
        rig.ticked("movie:99999")
        rig.ticked("rec:5")
        assertThat(sync().sent).isEqualTo(0)
        assertThat(trakt.asked("/sync/history")).isEmpty()

        val row = rig.db.movies().byId(dune.substringAfter(':').toLong())!!
        rig.db.movies().upsertAll(listOf(row.copy(year = 2021)))
        assertThat(sync().sent).isEqualTo(1)
        assertThat(film.viewings[""]).hasSize(1)
    }

    @Test
    fun `a title Trakt doesn't know is not sent over and over`() = runBlocking<Unit> {
        rig.ticked(rig.film("Our wedding (2019)"))
        assertThat(sync().sent).isEqualTo(0)
        later()
        sync()
        assertThat(trakt.asked("/sync/history")).hasSize(1)
    }

    @Test
    fun `a long history goes in parts, and a part that got through is not sent again`() = runBlocking<Unit> {
        val films = List(250) { trakt.film("Film $it", 2000) }
        for (film in films) rig.ticked(rig.film("${film.name} (2000)"))
        var parts = 0
        trakt.instead = { if (it.path == "/sync/history" && ++parts == 3) trakt.json(500) else null }

        assertThat(sync().problem).isEqualTo(TraktProblem.TROUBLE)
        assertThat(films.count { it.viewings.isNotEmpty() }).isEqualTo(200)
        // The list is slow to catch up, which must not matter.
        trakt.instead = { if (it.path == "/sync/watched/movies") trakt.json(200, "[]") else null }
        assertThat(sync().sent).isEqualTo(50)
        assertThat(films.map { it.viewings[""]?.size }.toSet()).containsExactly(1)
        assertThat(trakt.asked("/sync/history").map { it.body.split("watched_at").size - 1 }).containsExactly(100, 100, 50, 50).inOrder()
    }

    @Test
    fun `nothing is sent while that is switched off, nor when it is switched on again`() = runBlocking<Unit> {
        rig.signIn { it.copy(send = false) }
        val dune = trakt.film("Dune", 2021)
        val heat = trakt.film("Heat", 1995).watched("", rig.seconds - 5_000)
        rig.ticked(rig.film("Dune (2021)"))
        val heatHere = rig.film("Heat (1995)")
        sync()
        assertThat(isTicked(heatHere)).isTrue()
        rig.untick(heatHere)
        sync()
        assertThat(trakt.requests.map { it.method }.toSet()).containsExactly("GET")

        rig.sync.passOverWhatIsFinished(1)
        rig.accounts.change(1) { it?.copy(send = true) }
        val after = rig.film("Alien (1979)")
        val alien = trakt.film("Alien", 1979)
        rig.ticked(after)
        assertThat(sync().sent).isEqualTo(1)
        assertThat(alien.viewings).isNotEmpty()
        assertThat(dune.viewings).isEmpty()
        assertThat(heat.viewings[""]).hasSize(1)
    }

    @Test
    fun `with both switched off Trakt is left alone`() = runBlocking<Unit> {
        rig.signIn { it.copy(send = false, bringIn = false) }
        rig.sync.sync(1)
        assertThat(trakt.requests).isEmpty()
        assertThat(rig.accounts[1]?.last).isNull()
    }

    // ---- Ticks put on and taken off by hand ---------------------------------------------------

    @Test
    fun `taking a tick off takes it out of the history, and putting it on adds it`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021, tmdb = 438631).watched("", rig.seconds - 86_400).watched("", rig.seconds - 5_000)
        val show = trakt.show("Dark", 2017).watched("1x1", rig.seconds - 900).watched("1x2", rig.seconds - 800)
        val dune = rig.film("Dune (2021)")
        rig.show("d", "Dark", 2017)
        val episode = rig.episode("d", 1, 1)
        rig.episode("d", 1, 2)
        sync()

        rig.untick(dune)
        rig.untick(episode)
        sync()
        assertThat(film.viewings).isEmpty()
        assertThat(show.viewings.keys).containsExactly("1x2")
        assertThat(isTicked(dune)).isFalse()
        assertThat(isTicked(episode)).isFalse()
        // By Trakt's own number, as it was found on its list. And the episode, not the show.
        assertThat(trakt.asked("/sync/history/remove").single().body).isEqualTo(
            """{"movies":[{"title":"Dune","year":2021,"ids":{"trakt":1000,"tmdb":438631}}],""" +
                """"shows":[{"title":"Dark","year":2017,"ids":{"trakt":1001},"seasons":[{"number":1,"episodes":[{"number":1}]}]}]}""",
        )

        later()
        rig.ticked(dune)
        rig.sync.marked(1, dune, watched = true)
        sync()
        assertThat(film.viewings[""]).containsExactly(rig.seconds)
        assertThat(trakt.asked("/sync/history/remove")).hasSize(1)
    }

    @Test
    fun `a slip of the finger leaves the history as it was`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021).watched("", rig.seconds - 86_400)
        val dune = rig.film("Dune (2021)")
        sync()
        rig.untick(dune)
        rig.ticked(dune)
        rig.sync.marked(1, dune, watched = true)
        sync()
        assertThat(film.viewings[""]).containsExactly(rig.seconds - 86_400)
        assertThat(trakt.requests.none { it.method == "POST" }).isTrue()
    }

    @Test
    fun `a tick taken off without internet is passed on later`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021).watched("", rig.seconds - 86_400)
        val dune = rig.film("Dune (2021)")
        sync()
        rig.untick(dune)
        trakt.instead = { trakt.json(503) }
        assertThat(sync().problem).isEqualTo(TraktProblem.TROUBLE)

        // Even after the app has been closed.
        val reopened = TraktStore(rig.folder) { true }
        assertThat(reopened.read(1).removals.keys).containsExactly(dune)

        trakt.instead = { null }
        assertThat(sync().problem).isNull()
        assertThat(film.viewings).isEmpty()
        assertThat(rig.record(dune)).isNull()
    }

    @Test
    fun `the list may be slow to forget what was taken off`() = runBlocking<Unit> {
        trakt.film("Dune", 2021).watched("", rig.seconds - 5_000)
        val dune = rig.film("Dune (2021)")
        sync()
        rig.untick(dune)
        trakt.instead = { if (it.path == "/sync/history/remove") trakt.json(200, "{}") else null }
        sync()
        assertThat(rig.record(dune)).isNull()
        sync()
        assertThat(rig.record(dune)).isNull()
        assertThat(trakt.asked("/sync/history/remove")).hasSize(1)
    }

    // ---- Together with what was told while playing --------------------------------------------

    @Test
    fun `stopped at 85 percent, the place is kept although Trakt counts it as watched`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021)
        val dune = rig.film("Dune (2021)")
        val otherCopy = rig.film("4K - Dune (2021)")
        rig.played(dune, percent = 85)
        val before = rig.record(dune)
        film.watched("", rig.seconds + 20)
        rig.sync.told(1, dune, rig.seconds + 20)
        later(30_000)
        sync()
        later(24 * hour)
        assertThat(sync()).isEqualTo(TraktResult(rig.now))
        assertThat(rig.record(dune)).isEqualTo(before)
        assertThat(rig.record(otherCopy)).isNull()

        // Until it really is watched elsewhere.
        film.watched("", rig.seconds)
        assertThat(sync().broughtIn).isEqualTo(1)
        assertThat(isTicked(dune)).isTrue()
    }

    @Test
    fun `and also when a media server told Trakt, or this device's clock is slow`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021)
        val dune = rig.film("Dune (2021)")
        rig.played(dune, percent = 85)
        // Nothing was told from here, but the time says enough.
        film.watched("", rig.seconds + 60)
        later()
        sync()
        assertThat(isTicked(dune)).isFalse()

        // Three hours slow: Trakt's time looks much later than the record, but it is the one Trakt gave for it.
        val heat = trakt.film("Heat", 1995).watched("", rig.seconds + 3 * 3_600)
        val heatHere = rig.film("Heat (1995)")
        rig.played(heatHere, percent = 85)
        rig.sync.told(1, heatHere, heat.viewings[""]!!.single())
        sync()
        assertThat(isTicked(heatHere)).isFalse()
    }

    @Test
    fun `what Trakt took while it was playing is not sent, whatever Trakt calls it`() = runBlocking<Unit> {
        // The provider's name for it is good enough for Trakt, but isn't the one on Trakt's list.
        val film = trakt.film("All Quiet on the Western Front", 2022).apply { nameElsewhere = "Im Westen nichts Neues" }
        val here = rig.film("Im Westen nichts Neues (2022)")
        rig.played(here, percent = 97)
        film.watched("", rig.seconds)
        rig.sync.told(1, here, rig.seconds)
        assertThat(sync().sent).isEqualTo(0)
        later(30 * 24 * hour)
        assertThat(sync().sent).isEqualTo(0)
        assertThat(film.viewings[""]).hasSize(1)
    }

    @Test
    fun `what a media server has told Trakt already is not sent`() = runBlocking<Unit> {
        val server = rig.db.sources().insert(Source(name = "P", kind = SourceKind.PLEX, url = "http://127.0.0.1:1/p"))
        val film = trakt.film("Dune", 2021, tmdb = 438631).watched("", rig.seconds - 3)
        val heat = trakt.film("Heat", 1995, tmdb = 949)
        rig.played(rig.film("Dune", 2021, tmdb = "438631", source = server), percent = 99)
        rig.played(rig.film("Heat", 1995, tmdb = "949", source = server), percent = 99)
        assertThat(sync().sent).isEqualTo(1)
        assertThat(film.viewings[""]).hasSize(1)
        assertThat(heat.viewings[""]).hasSize(1)
    }

    // ---- When and for whom --------------------------------------------------------------------

    @Test
    fun `one that is recent enough will do`() = runBlocking<Unit> {
        sync()
        val asked = trakt.requests.size
        rig.now += 29 * 60_000
        rig.sync.sync(1, ifOlderThanMillis = 30 * 60_000)
        assertThat(trakt.requests).hasSize(asked)
        rig.now += 2 * 60_000
        rig.sync.sync(1, ifOlderThanMillis = 30 * 60_000)
        assertThat(trakt.requests.size).isGreaterThan(asked)

        // A box that has just been switched on, and has yet to be told the date.
        val before = trakt.requests.size
        rig.now = 5_000
        rig.sync.sync(1, ifOlderThanMillis = 30 * 60_000)
        assertThat(trakt.requests.size).isGreaterThan(before)
    }

    @Test
    fun `one that failed doesn't count as recent, and says why it failed`() = runBlocking<Unit> {
        trakt.instead = { trakt.json(if (it.path == "/oauth/token") 200 else 420) }
        assertThat(sync()).isEqualTo(TraktResult(rig.now, problem = TraktProblem.ACCOUNT_FULL, code = 420))
        assertThat(rig.accounts[1]?.syncedAtMillis).isEqualTo(0)
        trakt.instead = { null }
        rig.sync.sync(1, ifOlderThanMillis = 30 * 60_000)
        assertThat(rig.accounts[1]?.last).isEqualTo(TraktResult(rig.now))
    }

    @Test
    fun `a list that can't be read changes nothing on either side`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021).watched("", rig.seconds - 5_000)
        val dune = rig.film("Dune (2021)")
        val heat = rig.film("Heat (1995)")
        rig.ticked(heat)
        trakt.instead = { if (it.path == "/sync/watched/shows") trakt.json(200, "<html>") else null }
        assertThat(sync().problem).isEqualTo(TraktProblem.UNEXPECTED)
        assertThat(rig.record(dune)).isNull()
        assertThat(film.viewings[""]).hasSize(1)
        assertThat(trakt.asked("/sync/history")).isEmpty()
    }

    @Test
    fun `asked for by several at once, they go one after another`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021)
        rig.ticked(rig.film("Dune (2021)"))
        List(4) { async(Dispatchers.IO) { rig.sync.sync(1) } }.awaitAll()
        assertThat(film.viewings[""]).hasSize(1)
        assertThat(trakt.asked("/sync/history")).hasSize(1)
    }

    @Test
    fun `each profile's ticks are its own`() = runBlocking<Unit> {
        rig.signIn(profileId = 2)
        trakt.film("Dune", 2021).watched("", rig.seconds - 5_000)
        val heat = trakt.film("Heat", 1995)
        val dune = rig.film("Dune (2021)")
        rig.ticked(rig.film("Heat (1995)"), profileId = 3)
        sync(profileId = 2)
        assertThat(isTicked(dune, profileId = 2)).isTrue()
        assertThat(rig.record(dune, profileId = 1)).isNull()
        assertThat(heat.viewings).isEmpty()

        // Nobody is signed in there, so nothing happens at all.
        val asked = trakt.requests.size
        rig.sync.sync(3)
        assertThat(trakt.requests).hasSize(asked)
        assertThat(rig.accounts[3]).isNull()
    }

    @Test
    fun `signing in as the same person goes on where it was left`() = runBlocking<Unit> {
        trakt.film("Dune", 2021).watched("", rig.seconds - 5_000)
        val dune = rig.film("Dune (2021)")
        sync()
        rig.db.positions().deleteForProfile(1)
        rig.sync.signedIn(1, TraktTokens(trakt.access, trakt.refresh, Long.MAX_VALUE))
        assertThat(rig.accounts[1]?.userName).isNull()
        assertThat(sync().broughtIn).isEqualTo(0)
        assertThat(rig.accounts[1]?.userName).isEqualTo("ada")
        assertThat(rig.record(dune)).isNull()
    }

    @Test
    fun `signing in as somebody else starts from nothing`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021)
        val dune = rig.film("Dune (2021)")
        rig.ticked(dune)
        assertThat(sync().sent).isEqualTo(1)

        film.viewings.clear()
        trakt.userName = "grace"
        rig.sync.signedIn(1, TraktTokens(trakt.access, trakt.refresh, Long.MAX_VALUE))
        assertThat(sync().sent).isEqualTo(1)
        assertThat(rig.accounts[1]?.userName).isEqualTo("grace")
        assertThat(film.viewings[""]).hasSize(1)
    }

    @Test
    fun `signing out in the middle of it stops it and leaves nothing behind`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021)
        rig.ticked(rig.film("Dune (2021)"))
        trakt.instead = {
            if (it.path == "/sync/watched/shows") {
                rig.accounts.change(1) { null }
                runBlocking { rig.store.forget(1) }
            }
            null
        }
        rig.sync.sync(1)
        assertThat(film.viewings).isEmpty()
        assertThat(rig.accounts[1]).isNull()
        assertThat(rig.folder.listFiles().orEmpty().toList()).isEmpty()
    }

    @Test
    fun `what is remembered survives the app being closed, and a broken file is no disaster`() = runBlocking<Unit> {
        trakt.film("Dune", 2021).watched("", rig.seconds - 5_000)
        val dune = rig.film("Dune (2021)")
        sync()
        val reopened = TraktStore(rig.folder) { true }.read(1)
        assertThat(reopened.known).containsExactly(dune, rig.seconds - 5_000)
        assertThat(reopened.watched.films.single().media.title).isEqualTo("Dune")

        rig.folder.listFiles()!!.single().writeText("""{"known":{"movie:1":""")
        val broken = TraktStore(rig.folder) { true }.read(1)
        assertThat(broken.known).isEmpty()
        assertThat(broken.watched.films).isEmpty()
    }
}
