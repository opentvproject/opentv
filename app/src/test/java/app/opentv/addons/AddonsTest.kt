/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.addons

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.model.AddonKind
import app.opentv.data.model.AddonTitle
import app.opentv.data.model.AddonVideo
import app.opentv.data.model.StremioAddon
import app.opentv.data.remote.AddonException
import app.opentv.data.remote.AddonProblem
import app.opentv.data.remote.StremioClient
import app.opentv.data.repo.Addons
import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What OpenTV makes of the Stremio add-ons somebody has set up. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class AddonsTest {

    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
    private val folder = Files.createTempDirectory("addons").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val opened = mutableListOf<FakeAddon>()

    /** How far the clock has been put forward. */
    private var later = 0L

    private val addons = anew()

    /** As after a restart of the app. */
    private fun anew() = Addons(settings, StremioClient(OkHttpClient()), folder, scope) { System.currentTimeMillis() + later }

    private fun fake(manifest: String, below: String = "") = FakeAddon(manifest, below).also { opened += it }

    /** Lists films, knows shows, and has streams for both. */
    private fun harbour() = fake(
        """{"id":"h","name":"Harbour","types":["movie","series"],"idPrefixes":["tt"],"resources":["catalog","meta","stream"],
            "catalogs":[{"type":"movie","id":"top","name":"Popular"}]}""",
    )

    private fun streams(name: String = "Quay") =
        fake("""{"id":"q","name":"$name","types":["movie","series"],"resources":["stream"],"idPrefixes":["tt"],"catalogs":[]}""")

    @Before
    fun nothingYet() = settings.stremioAddons.value.forEach { settings.removeStremioAddon(it.manifestUrl) }

    @After
    fun tidyUp() {
        nothingYet()
        scope.cancel()
        opened.forEach { it.close() }
        folder.deleteRecursively()
    }

    private val film = AddonTitle("movie", "tt1", "Nosferatu", years = "1922")
    private val show = AddonTitle("series", "tt9", "Tidewater")
    private fun part(season: Int, number: Int) = AddonVideo("tt9:$season:$number", "Part $number", season, number)

    private suspend fun until(what: String, met: suspend () -> Boolean) = try {
        withTimeout(5_000) { while (!met()) delay(5) }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Waited in vain: $what", e)
    }

    // ---- Setting up -----------------------------------------------------------------------------

    @Test
    fun `an add-on that is set up is kept, with what it has`() = runBlocking<Unit> {
        val harbour = harbour()
        val added = addons.add(harbour.address.removeSuffix("/manifest.json"))
        assertThat(added.name).isEqualTo("Harbour")
        until("it is listed") { addons.all.value.singleOrNull()?.lists(AddonKind.MOVIES)?.singleOrNull()?.name == "Popular" }
        assertThat(settings.stremioAddons.value).containsExactly(StremioAddon(harbour.address, "Harbour"))

        // The next time what it has is known without asking.
        harbour.failing = 500
        val restarted = anew()
        restarted.look()
        until("it is known again") { restarted.all.value.single().manifest?.offers("stream") == true }
        assertThat(harbour.requests).hasSize(1)

        addons.remove(harbour.address)
        until("it has gone") { addons.all.value.isEmpty() && folder.listFiles().orEmpty().isEmpty() }
    }

    @Test
    fun `one that has to be set up on its own page first is told about and not kept`() = runBlocking<Unit> {
        val setUp = fake("""{"id":"s","name":"Settings","types":["movie"],"resources":["stream"],"catalogs":[],"behaviorHints":{"configurationRequired":true}}""")
        assertThat(addons.add(setUp.address).manifest?.needsSetUp).isTrue()
        assertThat(settings.stremioAddons.value).isEmpty()
        assertThat(folder.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `an address with nothing behind it is not kept`() {
        val gone = harbour().also { it.failing = 404 }
        val e = assertThrows(AddonException::class.java) { runBlocking { addons.add(gone.address) } }
        assertThat(e.problem).isEqualTo(AddonProblem.REFUSED)
        assertThat(settings.stremioAddons.value).isEmpty()
    }

    @Test
    fun `it is asked again what it has after a day, and once a minute at most while it doesn't answer`() = runBlocking<Unit> {
        val harbour = harbour()
        addons.add(harbour.address)
        addons.look()
        assertThat(harbour.requests).hasSize(1)

        later = TimeUnit.HOURS.toMillis(25)
        harbour.failing = 503
        addons.look()
        assertThat(harbour.requests).hasSize(2)
        assertThat(addons.all.first { it.isNotEmpty() }.single().manifest).isNotNull()
        addons.look()
        assertThat(harbour.requests).hasSize(2)

        later += TimeUnit.MINUTES.toMillis(2)
        harbour.failing = 0
        harbour.answers["/manifest.json"] = """{"id":"h","name":"Harbour 2","types":["movie"],"resources":["catalog"],"catalogs":[{"type":"movie","id":"new","name":"New"}]}"""
        addons.look()
        until("the news is there") { addons.all.value.single().let { it.name == "Harbour 2" && it.lists(AddonKind.MOVIES).single().name == "New" } }
    }

    @Test
    fun `add-ons from an earlier version are asked what they have, all at once`() = runBlocking<Unit> {
        val one = harbour()
        val other = streams()
        settings.addStremioAddon(StremioAddon(one.address, "Harbour"))
        settings.addStremioAddon(StremioAddon(other.address, "Quay"))
        assertThat(addons.all.first { it.size == 2 }.map { it.manifest }).containsExactly(null, null)
        addons.look()
        until("both are known") { addons.all.value.all { it.manifest != null } }
    }

    // ---- What is on a title's page --------------------------------------------------------------

    @Test
    fun `another add-on tells about a title if the one with the list doesn't`() = runBlocking<Unit> {
        val lists = fake("""{"id":"l","name":"Lists","types":["movie"],"resources":["catalog"],"catalogs":[{"type":"movie","id":"a","name":"A"}]}""")
        val harbour = harbour()
        harbour.answers["/meta/movie/tt1.json"] = """{"meta":{"id":"tt1","type":"movie","name":"Nosferatu","description":"A count buys a house.","runtime":"94 min"}}"""
        addons.add(lists.address)
        addons.add(harbour.address)
        until("both are there") { addons.all.value.size == 2 }

        val details = addons.details(lists.address, film)
        assertThat(details.title.plot).isEqualTo("A count buys a house.")
        // What only the list said stays.
        assertThat(details.title.years).isEqualTo("1922")
        assertThat(details.isSeries).isFalse()
        assertThat(details.itself.id).isEqualTo("tt1")
        assertThat(lists.asked).isEmpty()

        assertThat(addons.known(lists.address, film)).isEqualTo(details)
        addons.details(lists.address, film)
        assertThat(harbour.asked).hasSize(1)
    }

    @Test
    fun `a film nobody knows more about can be watched all the same, a show without episodes can't`() = runBlocking<Unit> {
        val harbour = harbour()
        addons.add(harbour.address)
        until("it is there") { addons.all.value.size == 1 }
        harbour.failing = 500
        assertThat(addons.details(harbour.address, film).title).isEqualTo(film)
        val e = assertThrows(AddonException::class.java) { runBlocking { addons.details(harbour.address, show) } }
        assertThat(e.code).isEqualTo(500)
    }

    // ---- Streams --------------------------------------------------------------------------------

    @Test
    fun `all are asked at once, and nobody waits for the slow ones`() = runBlocking<Unit> {
        val slow = streams("Slow").also { it.waiting = CountDownLatch(1) }
        val quick = streams("Quick")
        val other = fake("""{"id":"o","name":"Other","types":["movie"],"resources":["stream"],"idPrefixes":["kitsu:"],"catalogs":[]}""")
        slow.answers["/stream/movie/tt1.json"] = """{"streams":[{"name":"S","url":"http://a/1.mkv"},{"name":"T","infoHash":"24c8802e2624e17d46cd555f364debd949f2c81e"}]}"""
        quick.answers["/stream/movie/tt1.json"] = """{"streams":[{"name":"Q","url":"http://a/2.mkv"}]}"""
        for (addon in listOf(slow, quick, other)) addons.add(addon.address)
        until("they are there") { addons.all.value.size == 3 }

        val video = AddonVideo("tt1", null)
        val some = addons.streams("movie", video).first { it.streams.isNotEmpty() }
        assertThat(some.streams.map { it.title }).containsExactly("Q")
        assertThat(some.done).isFalse()
        assertThat(some.asked).isEqualTo(2)

        slow.waiting!!.countDown()
        val all = addons.streams("movie", video).last()
        assertThat(all.done).isTrue()
        assertThat(all.streams.map { it.addonName }).containsExactly("Quick", "Slow")
        assertThat(all.elsewhere).isEqualTo(1)
        assertThat(all.problem).isNull()
        assertThat(other.asked).isEmpty()
    }

    @Test
    fun `one that fails doesn't take the streams of the others with it`() = runBlocking<Unit> {
        val broken = streams("Broken")
        val good = streams("Good")
        good.answers["/stream/movie/tt1.json"] = """{"streams":[{"name":"G","url":"http://a/2.mkv"}]}"""
        addons.add(broken.address)
        addons.add(good.address)
        until("they are there") { addons.all.value.size == 2 }
        broken.failing = 502
        val all = addons.streams("movie", AddonVideo("tt1", null)).last()
        assertThat(all.streams.map { it.title }).containsExactly("G")
        assertThat(all.problem?.code).isEqualTo(502)
    }

    @Test
    fun `without an add-on that has streams for it nobody is asked`() = runBlocking<Unit> {
        val nothing = addons.streams("movie", AddonVideo("tt1", null)).last()
        assertThat(nothing.done).isTrue()
        assertThat(nothing.asked).isEqualTo(0)
    }

    // ---- What was watched -----------------------------------------------------------------------

    private suspend fun tidewater(): FakeAddon {
        val harbour = harbour()
        val future = "2999-01-01T00:00:00.000Z"
        harbour.answers["/meta/series/tt9.json"] = """{"meta":{"id":"tt9","type":"series","name":"Tidewater","releaseInfo":"2019","videos":[
            {"id":"tt9:0:1","season":0,"episode":1,"title":"Making of","released":"2019-01-01T00:00:00.000Z"},
            {"id":"tt9:1:1","season":1,"episode":1,"title":"Fog","released":"2019-01-01T00:00:00.000Z"},
            {"id":"tt9:1:2","season":1,"episode":2,"title":"Slack Water","released":"2019-01-08T00:00:00.000Z"},
            {"id":"tt9:2:1","season":2,"episode":1,"title":"Not yet","released":"$future"}]}}"""
        for (number in 1..2) {
            harbour.answers["/stream/series/tt9%3A1%3A$number.json"] = """{"streams":[
                {"name":"4K","url":"http://a/$number-4k.mkv","behaviorHints":{"bingeGroup":"4k"}},
                {"name":"720p","url":"http://a/$number-720.mkv","behaviorHints":{"bingeGroup":"720"},"subtitles":[{"id":"1","url":"http://a/$number.srt","lang":"eng"}]}]}"""
        }
        addons.add(harbour.address)
        until("it is there") { addons.all.value.size == 1 }
        return harbour
    }

    @Test
    fun `what was started is known after a restart, and can be gone on with`() = runBlocking<Unit> {
        val harbour = tidewater()
        val stream = addons.streams("series", part(1, 1)).last().streams.first { it.title == "720p" }
        val seen = addons.starting(harbour.address, show, part(1, 1), stream)
        assertThat(seen.mediaKey).isEqualTo("stremio:series:tt9:1:1")
        assertThat(seen.label).isEqualTo("Tidewater · S1E1 · Part 1")

        val restarted = anew()
        assertThat(restarted.watched.first()).containsExactly(seen.mediaKey, seen)
        assertThat(restarted.watched(seen.mediaKey)?.title?.name).isEqualTo("Tidewater")
        // Its address is another one each time.
        assertThat(restarted.isTheOne(seen, stream.copy(url = "http://b/9.mkv"))).isTrue()
        assertThat(restarted.isTheOne(seen, stream.copy(title = "4K"))).isFalse()

        restarted.forgetAllBut(emptySet())
        assertThat(anew().watched.first()).isEmpty()
    }

    @Test
    fun `right after a start a show has its episodes, however late the pages hear of the add-on`() = runBlocking<Unit> {
        val harbour = tidewater()
        val stream = addons.streams("series", part(1, 1)).last().streams.first()
        val seen = addons.starting(harbour.address, show, part(1, 1), stream)

        // Nothing that is told to this one's pages ever gets there.
        val deaf = CoroutineScope(object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        })
        val restarted = Addons(settings, StremioClient(OkHttpClient()), folder, deaf)
        assertThat(restarted.following(seen.mediaKey)?.title).isEqualTo("Tidewater · S1E2 · Slack Water")
        assertThat(restarted.nameOf(harbour.address)).isEqualTo("Harbour")
        assertThat(restarted.streams("series", part(1, 1)).last().streams).isNotEmpty()
        deaf.cancel()
    }

    @Test
    fun `the next episode comes in the same quality, and what isn't out yet doesn't come`() = runBlocking<Unit> {
        val harbour = tidewater()
        val stream = addons.streams("series", part(1, 1)).last().streams.first { it.title == "720p" }
        val seen = addons.starting(harbour.address, show, part(1, 1), stream)

        val next = addons.following(seen.mediaKey)!!
        assertThat(next.mediaKey).isEqualTo("stremio:series:tt9:1:2")
        assertThat(next.title).isEqualTo("Tidewater · S1E2 · Slack Water")
        assertThat(next.address()).isEqualTo("http://a/2-720.mkv")
        val asked = harbour.asked.size
        next.address()
        assertThat(harbour.asked).hasSize(asked)

        assertThat(addons.following(next.mediaKey)).isNull()
        // Nor does a story go on with how it was made.
        addons.starting(harbour.address, film, AddonVideo("tt1", null), stream)
        assertThat(addons.following("stremio:movie:tt1")).isNull()
        assertThat(addons.following("ep:5")).isNull()
    }

    @Test
    fun `an address that has run out is replaced by a new one of the same kind`() = runBlocking<Unit> {
        val harbour = tidewater()
        val stream = addons.streams("series", part(1, 1)).last().streams.first { it.title == "720p" }
        val seen = addons.starting(harbour.address, show, part(1, 1), stream)
        val served = addons.served(seen.mediaKey, stream.url)!!
        val first = served.open(converted = false, afresh = false)!!
        assertThat(first.url).isEqualTo("http://a/1-720.mkv")
        assertThat(first.subtitles.map { it.url to it.language }).containsExactly("http://a/1.srt" to "eng")

        harbour.answers["/stream/series/tt9%3A1%3A1.json"] = """{"streams":[
            {"name":"4K","url":"http://b/4k.mkv","behaviorHints":{"bingeGroup":"4k"}},{"name":"720p","url":"http://b/720.mkv","behaviorHints":{"bingeGroup":"720"}}]}"""
        assertThat(served.open(converted = false, afresh = true)!!.url).isEqualTo("http://b/720.mkv")

        assertThat(addons.served("movie:5", "http://elsewhere/film.mkv")).isNull()
    }

    @Test
    fun `others are told which film or episode it is`() = runBlocking<Unit> {
        val harbour = tidewater()
        val stream = addons.streams("series", part(1, 1)).last().streams.first()
        val known = show.copy(id = "tt9100001")
        val episode = addons.identify(addons.starting(harbour.address, known, part(1, 1).copy(id = "tt9100001:1:1"), stream).mediaKey)!!
        assertThat(episode.isMovie).isFalse()
        assertThat(episode.imdbId).isEqualTo("tt9100001")
        assertThat(episode.season to episode.episode).isEqualTo(1 to 1)
        val movie = addons.identify(addons.starting(harbour.address, film, AddonVideo("tt1", null), stream).mediaKey)!!
        assertThat(movie.isMovie).isTrue()
        assertThat(movie.year).isEqualTo(1922)
        // Not every add-on goes by the numbers of IMDb.
        assertThat(movie.imdbId).isNull()
        assertThat(addons.identify("movie:7")).isNull()
    }

    @Test
    fun `ticking off an episode leaves what is known of its stream alone`() = runBlocking<Unit> {
        val harbour = tidewater()
        val stream = addons.streams("series", part(1, 1)).last().streams.first { it.title == "720p" }
        val seen = addons.starting(harbour.address, show, part(1, 1), stream)
        addons.note(harbour.address, show, part(1, 1))
        addons.note(harbour.address, show, part(1, 2))
        assertThat(addons.watched(seen.mediaKey)?.stream).isEqualTo("720p")
        assertThat(addons.watched("stremio:series:tt9:1:2")?.season).isEqualTo(1)
    }
}
