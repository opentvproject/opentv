/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.portal

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Movie
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.PortalTitle
import app.opentv.data.repo.VodFailure
import app.opentv.data.repo.VodSyncReport
import app.opentv.portal.FakePortal.Sort
import app.opentv.portal.FakePortal.Title
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Films and shows on a Stalker portal: read a page at a time, and kept from one time to the next. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PortalLibraryTest {

    private lateinit var db: OpenTvDatabase
    private lateinit var app: TestCatalog
    private val portal = FakePortal(Sort.OLD)
    private var now = TimeUnit.DAYS.toMillis(20_000)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        app = TestCatalog(db, AppSettings.get(ApplicationProvider.getApplicationContext()), clock = { now })
        runBlocking { db.sources().insert(portal.source) }
    }

    @After
    fun tearDown() {
        app.close()
        db.close()
        portal.close()
    }

    private val lost = Title(20, "Lost Harbour", "2", seasons = linkedMapOf(1 to 3, 2 to 2, 0 to 1))

    private fun films(ids: IntRange, category: String = "1") = ids.reversed().map { Title(it, "Film $it", category) }

    private fun sync(forMillis: Long = Long.MAX_VALUE, source: app.opentv.data.model.Source = portal.source): VodSyncReport = runBlocking {
        portal.forgetWhatWasAsked()
        app.repository.syncVod(source, now, forMillis)!!
    }

    private fun stored(): List<Movie> = runBlocking { db.movies().all() }
    private fun shows() = runBlocking { db.series().all() }
    private fun categories(kind: StreamKind) = runBlocking { db.categories().allByKind(kind).map { it.name } }

    private fun episodes(seriesId: String = "20") = runBlocking {
        app.repository.ensureEpisodes(portal.source, seriesId)
        db.episodes().observeForSeries(5, seriesId).first()
    }

    private fun link(address: String) = runBlocking { app.repository.served(address)!!.open(converted = false, afresh = false)!! }

    private fun whyNot(address: String) = runBlocking {
        runCatching { app.repository.served(address)!!.open(converted = false, afresh = false) }.exceptionOrNull()?.message
    }

    // ---- What is on it ----

    @Test
    fun `a film comes with what the portal says about it`() {
        portal.titles += Title(
            7, "The Lighthouse / Der Leuchtturm", "1",
            more = mapOf(
                "o_name" to "Der Leuchtturm", "description" to "A keeper.", "year" to "2021-05-01", "rating_imdb" to "7.4", "director" to "A. Keeper",
                "actors" to "B. Light", "genres_str" to "Drama", "screenshot_uri" to "/screenshots/7.jpg", "tmdb_id" to 99,
            ),
        )
        assertThat(sync()).isEqualTo(VodSyncReport(null, null))
        val film = stored().single()
        assertThat(film.name).isEqualTo("The Lighthouse")
        assertThat(film.streamId).isEqualTo("7")
        assertThat(listOf(film.plot, film.director, film.cast, film.genre, film.tmdbId)).containsExactly("A keeper.", "A. Keeper", "B. Light", "Drama", "99").inOrder()
        assertThat(film.year).isEqualTo(2021)
        assertThat(film.rating).isEqualTo(7.4)
        assertThat(film.durationSeconds).isEqualTo(95 * 60)
        assertThat(film.posterUrl).isEqualTo("${portal.url}/screenshots/7.jpg")
        assertThat(film.addedMillis).isGreaterThan(0)
    }

    @Test
    fun `only categories with something in them are listed, films and shows apart`() {
        for (sort in Sort.entries) {
            portal.sort = sort
            portal.titles.clear()
            portal.titles += films(1..3) + lost
            runBlocking { app.repository.deleteSource(5); db.sources().insert(portal.source) }
            assertThat(sync()).isEqualTo(VodSyncReport(null, null))
            assertThat(stored().map { it.name }).containsExactly("Film 1", "Film 2", "Film 3")
            assertThat(shows().map { it.name }).containsExactly("Lost Harbour")
            assertThat(categories(StreamKind.MOVIE)).containsExactly("Action")
            assertThat(categories(StreamKind.SERIES)).containsExactly("Drama")
        }
    }

    @Test
    fun `an old portal says how many episodes there are, and gives one by its number`() {
        portal.titles += films(1..30) + lost
        sync()
        assertThat(runBlocking { db.episodes().all() }.map { it.season to it.episodeNumber }).containsExactly(1 to 1, 1 to 2, 1 to 3, 1 to 4, 1 to 5, 1 to 6)
        // One more has been added since. The show isn't on the first page, so it is looked for by its name.
        portal.titles[portal.titles.indexOf(lost)] = Title(20, "Lost Harbour", "2", seasons = mapOf(1 to 7))
        val found = episodes()
        assertThat(found.map { it.episodeNumber }).isEqualTo((1..7).toList())
        assertThat(link(found[4].streamUrl).url).isEqualTo("http://cdn//media/20mpg/5?play=1")
    }

    @Test
    fun `a newer portal is gone through season by season, down to the file`() {
        portal.sort = Sort.NEW
        portal.titles += films(1..2) + lost
        sync()
        val found = episodes()
        assertThat(found.map { it.season to it.episodeNumber }).containsExactly(0 to 1, 1 to 1, 1 to 2, 1 to 3, 2 to 1, 2 to 2).inOrder()
        assertThat(found[2].title).isEqualTo("Part 2")
        // The sharpest file that isn't more than Full HD, and the number of the episode with it.
        assertThat(link(found[2].streamUrl).url).isEqualTo("http://cdn//media/file_2001021mpg/2?play=1")
    }

    @Test
    fun `a panel has its shows in a list of their own, and episodes by number`() {
        portal.sort = Sort.PANEL
        portal.titles += films(1..2) + lost
        sync()
        val found = episodes()
        assertThat(found.map { it.season to it.episodeNumber }).containsExactly(0 to 1, 1 to 1, 1 to 2, 1 to 3, 2 to 1, 2 to 2).inOrder()
        assertThat(link(found[5].streamUrl).url).isEqualTo("http://cdn/series_id20season_num2typeseries/2?play=1")
        val film = stored().first { it.streamId == "2" }
        assertThat(film.containerExtension).isEqualTo("mkv")
        assertThat(link(film.streamUrl).url).isEqualTo("http://cdn/typemoviestream_id2target_containermkv/0?play=2")
    }

    @Test
    fun `a film that is kept as files is played from the best of them`() {
        portal.sort = Sort.NEW
        portal.titles += listOf(Title(3, "In files", "1", more = mapOf("has_files" to "3")), Title(4, "In one", "1"))
        sync()
        val (inFiles, inOne) = stored().sortedBy { it.streamId }
        assertThat(link(inFiles.streamUrl).url).isEqualTo("http://cdn//media/file_31mpg/0?play=1")
        assertThat(link(inOne.streamUrl).url).isEqualTo("http://cdn//media/4mpg/0?play=2")
    }

    @Test
    fun `only what is switched on is fetched`() {
        portal.titles += films(1..3) + lost
        sync(source = portal.source.copy(syncSeries = false))
        assertThat(stored()).hasSize(3)
        assertThat(shows()).isEmpty()
        // The list was read without the shows, so it is read again for them.
        sync()
        assertThat(shows()).hasSize(1)
        portal.titles.add(0, Title(40, "New", "1"))
        sync(source = portal.source.copy(syncMovies = false))
        assertThat(stored()).hasSize(3)
        assertThat(sync(source = portal.source.copy(syncMovies = false, syncSeries = false))).isEqualTo(VodSyncReport(null, null))
        assertThat(portal.asked).isEmpty()
        sync()
        assertThat(stored()).hasSize(4)
    }

    @Test
    fun `a portal with only channels has nothing, and isn't asked over and over`() {
        assertThat(sync()).isEqualTo(VodSyncReport(null, null))
        assertThat(stored()).isEmpty()
        // A silent answer can also be a token that has run out, hence a second one for each question.
        assertThat(portal.handshakes).isAtMost(3)
        assertThat(app.portals.isUnfinished(5)).isFalse()
        // It has some now.
        portal.titles += films(1..3) + lost
        assertThat(sync()).isEqualTo(VodSyncReport(null, null))
        assertThat(stored()).hasSize(3)
        // And its films are gone all of a sudden: that is a portal in trouble.
        portal.titles.clear()
        assertThat(sync().movies!!.kind).isEqualTo(VodFailure.Kind.SERVER)
        assertThat(stored()).hasSize(3)
    }

    // ---- A page at a time ----

    @Test
    fun `everything is read once, and after that only what is new`() {
        portal.titles += films(1..100)
        sync()
        assertThat(stored()).hasSize(100)
        assertThat(portal.pagesAsked).containsExactlyElementsIn(1..8)
        now += TimeUnit.DAYS.toMillis(1)
        sync()
        assertThat(portal.pagesAsked).containsExactly(1)
        portal.titles.addAll(0, films(101..120, category = "2"))
        sync()
        assertThat(stored()).hasSize(120)
        // The second is where it meets what it knows, the third only shows that. They are fetched three at a time.
        assertThat(portal.pagesAsked.max()).isAtMost(4)
        assertThat(categories(StreamKind.MOVIE)).containsExactly("Action", "Drama")
    }

    @Test
    fun `after a week everything is read again, for what is gone or has changed`() {
        portal.titles += films(1..30) + lost
        sync()
        val kept = stored().first { it.streamId == "7" }
        runBlocking { db.movies().setFavourite(kept.id, true) }
        portal.titles.removeAll { it.id in 3..5 }
        portal.titles[portal.titles.indexOfFirst { it.id == 7 }] = Title(7, "Film 7 again", "2")
        sync()
        assertThat(stored()).hasSize(30)
        now += TimeUnit.DAYS.toMillis(8)
        sync()
        assertThat(stored().map { it.streamId }).containsNoneOf("3", "4", "5")
        assertThat(stored()).hasSize(27)
        val now7 = stored().first { it.streamId == "7" }
        assertThat(listOf(now7.id, now7.name, now7.categoryId, now7.favourite)).containsExactly(kept.id, "Film 7 again", "2", true).inOrder()
        assertThat(shows()).hasSize(1)
    }

    @Test
    fun `a list that comes back cut short takes nothing away`() {
        portal.titles += films(1..60)
        sync()
        now += TimeUnit.DAYS.toMillis(8)
        portal.titles.removeAll { it.id > 10 }
        sync()
        assertThat(stored()).hasSize(60)
    }

    @Test
    fun `a reading that breaks off keeps what it has, and goes on from there`() {
        portal.titles += films(1..200)
        portal.brokenPages = (4..15).toSet()
        val report = sync()
        assertThat(report.movies!!.kind).isEqualTo(VodFailure.Kind.SERVER)
        assertThat(report.canStampFresh).isFalse()
        assertThat(stored()).hasSize(3 * 14)
        assertThat(app.portals.isUnfinished(5)).isTrue()
        portal.brokenPages = emptySet()
        assertThat(sync().movies).isNull()
        assertThat(app.portals.isUnfinished(5)).isFalse()
        assertThat(stored()).hasSize(200)
        assertThat(portal.pagesAsked).containsExactlyElementsIn(listOf(1) + (3..15))
        // That was the whole of it.
        sync()
        assertThat(portal.pagesAsked).containsExactly(1)
    }

    @Test
    fun `one page that can't be had doesn't hold up the rest`() {
        portal.titles += films(1..100)
        portal.brokenPages = setOf(3)
        assertThat(sync().movies).isNull()
        assertThat(stored()).hasSize(100 - 14)
        // Nothing is taken for gone that may only have been on that page.
        now += TimeUnit.DAYS.toMillis(8)
        portal.brokenPages = emptySet()
        sync()
        portal.brokenPages = setOf(5)
        now += TimeUnit.DAYS.toMillis(8)
        sync()
        assertThat(stored()).hasSize(100)
    }

    @Test
    fun `what isn't read in the time there is comes the next time`() {
        portal.titles += films(1..100)
        assertThat(app.portals.isUnfinished(5)).isTrue()
        assertThat(sync(forMillis = 0)).isEqualTo(VodSyncReport(null, null))
        assertThat(stored()).isEmpty()
        assertThat(app.portals.isUnfinished(5)).isTrue()
        sync()
        assertThat(stored()).hasSize(100)
    }

    @Test
    fun `a panel that only has a first page is asked for that of every category`() {
        portal.sort = Sort.PANEL
        portal.samePage = true
        portal.titles += (1..20).map { Title(it, "Show $it", if (it <= 5) "1" else "2", seasons = mapOf(1 to 2)) } + films(50..51)
        assertThat(sync()).isEqualTo(VodSyncReport(null, null))
        assertThat(shows()).hasSize(5 + 14)
        assertThat(categories(StreamKind.SERIES)).containsExactly("Action", "Drama")
        sync()
        assertThat(shows()).hasSize(5 + 14)
    }

    @Test
    fun `a portal that isn't there is a matter of the network, and takes nothing away`() {
        portal.titles += films(1..3)
        sync()
        portal.close()
        val report = sync()
        assertThat(report.movies!!.kind).isEqualTo(VodFailure.Kind.NETWORK)
        assertThat(report.series!!.kind).isEqualTo(VodFailure.Kind.NETWORK)
        assertThat(stored()).hasSize(3)
    }

    @Test
    fun `a portal that is removed is forgotten`() {
        portal.titles += films(1..3)
        sync()
        assertThat(app.portalNotes.of(5).films.next).isEqualTo(0)
        runBlocking { app.repository.deleteSource(5) }
        assertThat(app.portalNotes.of(5).films.next).isEqualTo(1)
        assertThat(stored()).isEmpty()
    }

    @Test
    fun `another portal in its place is read from the start, and the old one's titles go`() {
        portal.titles += films(1..40)
        sync()
        portal.forgetWhatWasAsked()
        FakePortal(Sort.PANEL).use { other ->
            other.titles += films(1..3) + lost
            val moved = portal.source.copy(url = other.url)
            runBlocking {
                db.sources().update(moved)
                app.repository.sourceEdited(portal.source, moved)
                app.repository.syncVod(moved, now)
            }
            assertThat(portal.asked).isEmpty()
            assertThat(stored().map { it.streamId }).containsExactly("1", "2", "3")
            assertThat(link(stored().first { it.streamId == "3" }.streamUrl).url).contains("stream_id3")
            assertThat(shows()).hasSize(1)
        }
    }

    // ---- A link for a viewing ----

    @Test
    fun `a portal that gives no link for a film has said why`() {
        portal.titles += films(1..1) + lost
        sync()
        val film = stored().single().streamUrl
        portal.refusal = "limit"
        assertThat(whyNot(film)).contains("as many devices as it allows")
        portal.refusal = "access_denied"
        assertThat(whyNot(film)).contains("doesn't include this film")
        assertThat(whyNot(episodes().first().streamUrl)).contains("doesn't include this episode")
        portal.refusal = "nothing_to_play"
        assertThat(whyNot(film)).contains("no stream for this film")
    }

    @Test
    fun `an advertisement is not the film, and subtitle files come with it`() {
        portal.titles += films(1..1)
        sync()
        portal.advert = true
        portal.subtitles = true
        val opened = link(stored().single().streamUrl)
        assertThat(opened.url).startsWith("http://cdn/")
        assertThat(opened.subtitles.map { Triple(it.url, it.mimeType, it.language) }).containsExactly(Triple("http://cdn/one.srt", "application/x-subrip", "en"))
    }

    /** The list has the address itself. The portal is asked all the same, as it may have to let the viewer in there. */
    @Test
    fun `a title on another server is played from there unless the portal says no`() {
        portal.titles += Title(8, "Elsewhere", "1", more = mapOf("cmd" to "ffmpeg http://other/films/8.mkv"))
        portal.titles += Title(9, "Show elsewhere", "1", seasons = mapOf(1 to 12), more = mapOf("cmd" to "http://other/shows/9/s01e01.mkv"))
        sync()
        val film = stored().single().streamUrl
        val tenth = episodes("9")[9].streamUrl
        assertThat(link(film).url).isEqualTo("http://cdn//media/8mpg/0?play=1")
        portal.refusal = "nothing_to_play"
        assertThat(link(film).url).isEqualTo("http://other/films/8.mkv")
        assertThat(link(tenth).url).isEqualTo("http://other/shows/9/s01e10.mkv")
        portal.refusal = "access_denied"
        assertThat(whyNot(film)).contains("doesn't include this film")
    }

    @Test
    fun `the address a title is stored under says all there is to ask for`() {
        val titles = listOf(
            PortalTitle(5, "2301", cmd = "/media/2301.mpg"),
            PortalTitle(5, "7:2", cmd = FakePortal.packed("""{"series_id":7}""") + "+/=", number = 12),
            PortalTitle(5, "x y&z?", number = 1, seasonId = "3", episodeId = "44", inFiles = true),
            PortalTitle(12, "1"),
        )
        for (title in titles) assertThat(PortalTitle.of(title.address)).isEqualTo(title)
        // A channel's, a server's and a downloaded copy's are something else.
        for (other in listOf("stalker://5/77", "http://host/vod/5", "file:///films/5.mkv", "", "stalker://x/vod/5")) assertThat(PortalTitle.of(other)).isNull()
    }
}
