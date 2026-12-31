/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Movie
import app.opentv.data.model.Programme
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.parser.LanguageDetector
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.EpgRepository
import app.opentv.data.repo.PersonTitle
import app.opentv.data.repo.ViewerRules
import app.opentv.radio.RadioList
import app.opentv.radio.RadioSection
import app.opentv.sports.SportsGuide
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A language that the viewer has hidden is out of every list, and no list is the worse for it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class HideByLanguageTest {

    private val queries = CopyOnWriteArrayList<String>()
    private lateinit var db: OpenTvDatabase
    private lateinit var catalog: TestCatalog
    private val library get() = catalog.repository
    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
    private val now = 1_798_056_000_000L

    @Before
    fun setUp() = runBlocking<Unit> {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback({ sql, _ -> queries += sql }, Runnable::run).build()
        catalog = TestCatalog(db, settings)
        db.sources().insert(Source(id = 1, name = "Provider", kind = SourceKind.XTREAM, url = "http://1.example"))
    }

    @After
    fun tearDown() {
        while (settings.hiddenLanguages.value.isNotEmpty()) settings.setLanguageHidden(settings.hiddenLanguages.value.first(), false)
        settings.setHiddenCategories(emptySet())
        settings.setCategoriesOff(settings.offCategories.value, false)
        settings.setUserHiddenMovieCategories(emptySet())
        settings.sportsGuideMark = ""
        settings.sportsUntilMillis = 0
        settings.guideCache.edit().clear().commit()
        catalog.close()
        db.close()
    }

    private fun hide(vararg languages: String) = languages.forEach { settings.setLanguageHidden(it, true) }

    private fun film(n: Int, name: String, category: String = "c", genre: String? = "Drama", cast: String? = null, director: String? = null) = Movie(
        sourceId = 1, streamId = "m$n", name = name, streamUrl = "http://1.example/$n", categoryId = category, posterUrl = null, rating = 7.0,
        year = 2020, plot = null, durationSeconds = null, containerExtension = "mkv", genre = genre, cast = cast, director = director, addedMillis = n.toLong(),
    )

    private fun show(n: Int, name: String, category: String = "s", cast: String? = null) = Series(
        sourceId = 1, seriesId = "s$n", name = name, categoryId = category, posterUrl = null, rating = 7.0, year = 2020, plot = null,
        genre = "Drama", cast = cast, addedMillis = n.toLong(),
    )

    private fun channel(n: Int, name: String, category: String = "1", favourite: Boolean = false, guide: String? = null) = Channel(
        id = n.toLong(), sourceId = 1, streamId = "$n", name = name, streamUrl = "http://1.example/$n.ts", categoryId = category, logoUrl = null,
        epgChannelId = guide, number = n, favourite = favourite, groupKey = name.lowercase(), sortIndex = n,
    )

    private fun category(id: String, name: String, kind: StreamKind = StreamKind.LIVE) = Category(id = id, sourceId = 1, name = name, kind = kind)

    private suspend fun <T> Flow<Set<T>>.until(wanted: Set<T>) = withTimeout(20_000) { first { it == wanted } }

    @Test
    fun `it is out of every list of films and shows`() = runBlocking<Unit> {
        db.movies().upsertAll(
            listOf(
                film(1, "EN - Harbour", cast = "Demo Player", director = "Demo Director"), film(2, "FR - Le Port", cast = "Demo Player", director = "Demo Director"),
                film(3, "EN - Quay", cast = "Demo Player", director = "Demo Director"), film(4, "Port of Call", category = "f"), film(5, "Portside", genre = null),
            ),
        )
        db.series().upsertAll(listOf(show(1, "EN - Lights", cast = "Demo Player"), show(2, "FR - Lumières", cast = "Demo Player"), show(3, "EN - Lamps")))
        db.categories().upsertAll(listOf(category("f", "FRANCE", StreamKind.MOVIE)))
        val harbour = library.observeMovies().first().first { it.name == "EN - Harbour" }
        val lights = library.observeSeries().first().first { it.name == "EN - Lights" }
        hide("fr")

        val left = listOf("EN - Harbour", "EN - Quay", "Portside")
        assertThat(library.observeMovies().first().map { it.name }).containsExactlyElementsIn(left)
        assertThat(library.allMovies().map { it.name }).containsExactlyElementsIn(left)
        assertThat(library.searchMovies("port").first().map { it.name }).containsExactly("Portside")
        assertThat(library.moreLikeThis(harbour).map { it.name }).containsExactly("EN - Quay")
        assertThat(library.moreLikeThis(harbour.copy(genre = null)).map { it.name }).containsExactly("EN - Quay", "Portside")
        assertThat(library.moviesWithActor("Demo Player").map { it.name }).containsExactly("EN - Harbour", "EN - Quay")
        assertThat(library.moviesByDirector("Demo Director").map { it.name }).containsExactly("EN - Harbour", "EN - Quay")
        val person = library.titlesWithPerson("Demo Player").map { if (it is PersonTitle.MovieItem) it.movie.name else (it as PersonTitle.SeriesItem).series.name }
        assertThat(person).containsExactly("EN - Harbour", "EN - Quay", "EN - Lights")

        assertThat(library.observeSeries().first().map { it.name }).containsExactly("EN - Lights", "EN - Lamps")
        assertThat(library.moreLikeThisSeries(lights).map { it.name }).containsExactly("EN - Lamps")
        assertThat(library.seriesWithActor("Demo Player").map { it.name }).containsExactly("EN - Lights")
        assertThat(library.searchSeries("lu").first()).isEmpty()

        // Search has a box for what is hidden.
        assertThat(library.searchMovies("port", includeHiddenCategories = true).first().map { it.name }).containsExactly("FR - Le Port", "Port of Call", "Portside")
    }

    /** A provider that adds forty French films in one night. */
    @Test
    fun `older titles take the places of the newest ones`() = runBlocking<Unit> {
        db.movies().upsertAll((1..60).map { film(it, "EN - Harbour $it") } + (61..700).map { film(it, "FR - Port $it") })
        db.series().upsertAll((1..60).map { show(it, "EN - Lights $it") } + (61..700).map { show(it, "FR - Lumières $it") })
        assertThat(library.recentlyAddedMovies(limit = 30).first().first().name).isEqualTo("FR - Port 700")
        hide("fr")
        assertThat(library.recentlyAddedMovies(limit = 30).first().map { it.name }).containsExactlyElementsIn((60 downTo 31).map { "EN - Harbour $it" }).inOrder()
        assertThat(library.recentlyAddedSeries(limit = 30).first().map { it.name }).containsExactlyElementsIn((60 downTo 31).map { "EN - Lights $it" }).inOrder()
        assertThat(library.moreLikeThis(film(1, "EN - Harbour 1").copy(id = 1), limit = 20)).hasSize(20)
    }

    /** Search takes the best two hundred. They were taken first, and what was hidden left out afterwards. */
    @Test
    fun `hidden titles take no places in the search results`() = runBlocking<Unit> {
        db.movies().upsertAll((1..300).map { film(it, "FR - Port $it") } + film(900, "EN - Port of Zeal"))
        db.series().upsertAll((1..300).map { show(it, "FR - Port $it") } + show(900, "EN - Port of Zeal"))
        db.channels().upsertAll((1..300).map { channel(it, "FR| Port $it") } + channel(900, "UK| Port of Zeal"))
        hide("fr")
        assertThat(library.searchMovies("port").first().map { it.name }).containsExactly("EN - Port of Zeal")
        assertThat(library.searchSeries("port").first().map { it.name }).containsExactly("EN - Port of Zeal")
        assertThat(library.searchChannels("port").first().map { it.name }).containsExactly("UK| Port of Zeal")
        assertThat(library.searchChannels("port", includeHidden = true).first()).hasSize(200)
    }

    /** A word that thousands of titles have, most of them hidden, and those come first in the alphabet. */
    @Test
    fun `nor do they crowd out the visible ones of a common word`() = runBlocking<Unit> {
        db.movies().upsertAll((1..2_500).map { film(it, "DE - The Port $it") } + film(9_000, "EN - The Port"))
        db.series().upsertAll((1..2_500).map { show(it, "DE - The Port $it") } + show(9_000, "EN - The Port"))
        db.channels().upsertAll((1..2_500).map { channel(it, "DE| The Port $it") } + channel(9_000, "UK| The Port"))
        hide("de")
        assertThat(library.searchMovies("the").first().map { it.name }).containsExactly("EN - The Port")
        assertThat(library.searchSeries("the").first().map { it.name }).containsExactly("EN - The Port")
        assertThat(library.searchChannels("the").first().map { it.name }).containsExactly("UK| The Port")
    }

    /** One channel in several countries' copies is one line in the guide. What is hidden isn't offered as another quality of it. */
    @Test
    fun `copies in a hidden language are no copies to choose from`() = runBlocking<Unit> {
        db.sources().insert(Source(id = 2, name = "Second", kind = SourceKind.XTREAM, url = "http://2.example"))
        fun copy(n: Int, name: String, quality: String, rank: Int, source: Long = 1) =
            channel(n, name, favourite = true).copy(sourceId = source, groupKey = "harbour", qualityLabel = quality, qualityRank = rank)
        val harbour = copy(1, "UK| Harbour HD", "HD", 2)
        db.channels().upsertAll(
            listOf(
                harbour, copy(2, "DE| Harbour FHD", "FHD", 3), copy(3, "UK| Harbour SD", "SD", 1), copy(4, "DE| Harbour HD", "HD", 2),
                copy(5, "UK| Harbour HD", "HD", 2, source = 2), copy(6, "DE| Harbour FHD", "FHD", 3, source = 2),
                channel(7, "DE| Hafen", favourite = true),
            ),
        )
        assertThat(library.variants(harbour).map { it.qualityLabel }).containsExactly("FHD", "HD", "SD").inOrder()
        assertThat(library.recordSourceOptions(harbour).map { it.id }).containsExactly(2L, 6L).inOrder()
        assertThat(library.observeFavouriteChannels().first()).hasSize(7)
        hide("de")
        assertThat(library.variants(harbour).map { it.id }).containsExactly(1L, 3L).inOrder()
        assertThat(library.recordSourceOptions(harbour).map { it.id }).containsExactly(1L, 5L).inOrder()
        // Starred with all its copies, back then. What was starred for itself stays.
        assertThat(library.observeFavouriteChannels().first().map { it.id }).containsExactly(1L, 3L, 5L, 7L)
        // Somebody who watches a German one all the same can choose among its copies as before.
        assertThat(library.variants(copy(2, "DE| Harbour FHD", "FHD", 3)).map { it.qualityLabel }).containsExactly("FHD", "HD", "SD").inOrder()
        assertThat(listOf(1L, 2L, 7L).filter { library.mayList(it) }).containsExactly(1L, 7L)

        // Its star goes with that of the others. Else it would be left over among the favourites.
        library.setChannelFavourite(1, false)
        assertThat(library.observeFavouriteChannels().first().map { it.id }).containsExactly(3L, 5L, 7L)
        listOf(3L, 5L).forEach { library.setChannelFavourite(it, false) }
        assertThat(library.observeFavouriteChannels().first().map { it.id }).containsExactly(7L)
        settings.setLanguageHidden("de", false)
        assertThat(library.observeFavouriteChannels().first().map { it.id }).containsExactly(7L)
    }

    /** In the provider's own list every copy has a line of its own, and a star of its own. */
    @Test
    fun `without merging, every favourite stays`() = runBlocking<Unit> {
        settings.setPlaylistMode(AppSettings.PlaylistMode.ORIGINAL)
        try {
            db.channels().upsertAll(
                listOf(1 to "UK| Harbour", 2 to "DE| Harbour").map { (n, name) -> channel(n, name, favourite = true).copy(groupKey = "harbour") },
            )
            hide("de")
            assertThat(library.observeFavouriteChannels().first().map { it.id }).containsExactly(1L, 2L)
            library.setChannelFavourite(1, false)
            assertThat(library.observeFavouriteChannels().first().map { it.id }).containsExactly(2L)
        } finally {
            settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED)
        }
    }

    @Test
    fun `a film's other copies are offered without those in a hidden language`() = runBlocking<Unit> {
        val films = listOf(film(1, "EN - Harbour (HD)"), film(2, "DE - Harbour (4K)"), film(3, "EN - Harbour (SD)"))
        assertThat(library.copiesFor(films[0], films)).isEqualTo(films)
        hide("de")
        assertThat(library.copiesFor(films[0], films).map { it.streamId }).containsExactly("m1", "m3")
        assertThat(library.copiesFor(films[1], films)).isEqualTo(films)
    }

    /** The app can open with the last channel, and then the player has no list yet. */
    @Test
    fun `the next channel, from one in a hidden language, is the next favourite`() = runBlocking<Unit> {
        val hafen = channel(2, "DE| Hafen", favourite = true)
        db.channels().upsertAll(listOf(channel(1, "UK| Quay"), hafen, channel(3, "UK| Pier"), channel(4, "UK| Port", favourite = true)))
        assertThat(library.listedWith(hafen).map { it.id }).containsExactly(1L, 2L, 3L, 4L).inOrder()
        hide("de")
        assertThat(library.listedWith(hafen).map { it.id }).containsExactly(2L, 4L).inOrder()
        assertThat(library.listedWith(channel(1, "UK| Quay")).map { it.id }).containsExactly(1L, 3L, 4L).inOrder()
    }

    @Test
    fun `a category with nothing left in it goes, and comes back`() = runBlocking<Unit> {
        db.categories().upsertAll(
            listOf(
                category("1", "UK| News"), category("2", "FR| Infos"), category("3", "Mixed"), category("4", "Events"),
                category("20", "FR| Films", StreamKind.MOVIE), category("21", "Drama", StreamKind.MOVIE), category("22", "FR| Not loaded yet", StreamKind.MOVIE),
            ),
        )
        db.channels().upsertAll(
            listOf(channel(1, "Harbour News"), channel(2, "Infos du Port", "2"), channel(3, "Le Port", "2"), channel(4, "FR| Port", "3"), channel(5, "UK| Port", "3")),
        )
        db.movies().upsertAll(listOf(film(1, "Le Port", "20"), film(2, "Harbour", "21")))
        val channels = library.observeFilledCategories()
        channels.until(setOf("1|1", "1|2", "1|3"))

        hide("fr")
        channels.until(setOf("1|1", "1|3"))
        // One whose films nobody has asked for yet has to stay: how else would anybody ask for them?
        library.observeEmptiedCategories(StreamKind.MOVIE).until(setOf("1|20"))
        library.observeEmptiedCategories(StreamKind.SERIES).until(emptySet())

        settings.setLanguageHidden("fr", false)
        channels.until(setOf("1|1", "1|2", "1|3"))
        library.observeEmptiedCategories(StreamKind.MOVIE).until(emptySet())
    }

    @Test
    fun `a category that gets something to show is there again`() = runBlocking<Unit> {
        db.categories().upsertAll(listOf(category("1", "UK| News"), category("2", "Mixed")))
        db.channels().upsertAll(listOf(channel(1, "Harbour News"), channel(2, "FR| Port", "2")))
        hide("fr")
        val updates = library.observeFilledCategories().produceIn(this)
        try {
            assertThat(withTimeout(20_000) { updates.receive() }).containsExactly("1|1")
            db.channels().upsertAll(listOf(channel(3, "UK| Port", "2")))
            assertThat(withTimeout(20_000) { updates.receive() }).containsExactly("1|1", "1|2")
        } finally {
            updates.cancel()
        }
    }

    /** The way it is for nearly everybody. */
    @Test
    fun `the next start goes by the last answer, and looks into it afterwards`() = runBlocking<Unit> {
        db.categories().upsertAll(listOf(category("1", "News"), category("2", "Infos")))
        db.channels().upsertAll(listOf(channel(1, "EN - Quay"), channel(2, "FR - Le Port", "2")))
        hide("fr")
        assertThat(library.observeFilledCategories().first()).containsExactly("1|1")
        // This one comes while the app is closed.
        db.channels().upsertAll(listOf(channel(3, "EN - Pier", "2")))
        queries.clear()
        assertThat(library.observeFilledCategories().first()).containsExactly("1|1")
        assertThat(queries.filter { "sourceId, categoryId, name FROM" in it }).isEmpty()
        library.observeFilledCategories().until(setOf("1|1", "1|2"))
        assertThat(library.observeFilledCategories().first()).containsExactly("1|1", "1|2")
        // With other languages hidden it is of no use.
        hide("en")
        assertThat(library.observeFilledCategories().first()).isEmpty()
    }

    /** Back from a channel, or a film marked as a favourite: neither says anything new about the names. */
    @Test
    fun `names that are the same as last time are not gone through again`() = runBlocking<Unit> {
        db.categories().upsertAll(listOf(category("1", "UK| News"), category("2", "FR| Infos")))
        db.channels().upsertAll(listOf(channel(1, "Harbour News"), channel(2, "Infos du Port", "2")))
        hide("fr")
        val filled = library.observeFilledCategories()
        assertThat(filled.first()).containsExactly("1|1")
        fun readings() = queries.count { "sourceId, categoryId, name FROM channels" in it }
        queries.clear()
        for (star in listOf(true, false)) {
            val updates = filled.produceIn(this)
            try {
                assertThat(withTimeout(20_000) { updates.receive() }).containsExactly("1|1")
                db.channels().setFavourite(1, star)
                delay(3_000)
            } finally {
                updates.cancel()
            }
        }
        assertThat(readings()).isEqualTo(0)
        // A new name is a reason.
        db.channels().upsertAll(listOf(channel(3, "UK| Port", "2")))
        filled.until(setOf("1|1", "1|2"))
        assertThat(readings()).isEqualTo(1)
    }

    @Test
    fun `nothing more is read as long as no language is hidden`() = runBlocking<Unit> {
        db.categories().upsertAll(listOf(category("1", "FR| Infos")))
        db.channels().upsertAll(listOf(channel(1, "FR| Port")))
        db.movies().upsertAll(listOf(film(1, "FR - Le Port")))
        queries.clear()
        for (kind in StreamKind.entries) {
            assertThat(library.observeEmptiedCategories(kind).first()).isEmpty()
            assertThat(library.observeHiddenLanguages(kind).first()).isNull()
        }
        assertThat(library.mayList(1)).isTrue()
        assertThat(library.recentlyAddedMovies().first()).hasSize(1)
        assertThat(library.moviesWithActor("Nobody")).isEmpty()
        // The names of everything, or the categories. (Some queries for films look into the latter for what is hidden.)
        val names = Regex("""sourceId, categoryId, name FROM|^\s*SELECT [\w*, ]+ FROM categories""")
        assertThat(queries.filter { names.containsMatchIn(it) }).isEmpty()
    }

    @Test
    fun `a favourite stays among the favourites`() = runBlocking<Unit> {
        db.channels().upsertAll(listOf(channel(1, "FR| Port", favourite = true), channel(2, "FR| Phare"), channel(3, "UK| Harbour")))
        hide("fr")
        assertThat(library.observeFavouriteChannels().first().map { it.name }).containsExactly("FR| Port")
        assertThat(library.observeChannels().first().map { it.name }).containsExactly("UK| Harbour")
        // Whether the app may open with a channel goes by the same.
        assertThat(listOf(1L, 2L, 3L).filter { library.mayList(it) }).containsExactly(1L, 3L)
    }

    @Test
    fun `the page counts what can be listed and gives away nothing else`() = runBlocking<Unit> {
        db.categories().upsertAll(listOf(category("1", "News"), category("2", "Adults"), category("20", "Drama", StreamKind.MOVIE), category("21", "Late", StreamKind.MOVIE)))
        db.channels().upsertAll(
            listOf(channel(1, "FR| Port"), channel(2, "NO: Havn"), channel(3, "FR| Locked", "2"), channel(4, "DE| Hafen").copy(hidden = true), channel(5, "Harbour")),
        )
        db.movies().upsertAll(listOf(film(1, "FR - Le Port", "20"), film(2, "NO - Harbour", "20"), film(3, "IT| Porto", "21")))
        settings.setHiddenCategories(setOf("adults"))
        settings.setUserHiddenMovieCategories(setOf("1:21"))
        val stats = library.languageCensus()
        assertThat(stats.map { Triple(it.language, it.channels, it.movies) }).containsExactly(Triple("fr", 1, 1), Triple("no", 1, 0)).inOrder()
        assertThat(stats.flatMap { it.samples }).containsExactly("FR| Port", "FR - Le Port", "NO: Havn")

        // What is hidden is still counted: its switch is on this page.
        hide("fr")
        assertThat(library.languageCensus().first { it.language == "fr" }.total).isEqualTo(2)
    }

    @Test
    fun `it is out of Radio, but for the favourites`() = runBlocking<Unit> {
        val categories = listOf(category("1", "Music Radio"), category("2", "FR| Radios"))
        db.categories().upsertAll(categories)
        val stations = listOf(channel(1, "Harbour FM"), channel(2, "FR| Port FM", favourite = true), channel(3, "FR| Phare FM"), channel(4, "Radio du Port", "2"))
        hide("fr")
        val list = RadioList.of(stations, categories, ViewerRules(), merged = true, languages = library.observeHiddenLanguages(StreamKind.LIVE).first())
        assertThat(list.sections.map { it.kind to it.stations.map { station -> station.channel.name } }).containsExactly(
            RadioSection.Kind.FAVOURITES to listOf("FR| Port FM"), RadioSection.Kind.CATEGORY to listOf("Harbour FM"),
        ).inOrder()
        // The one that is only a favourite still has neighbours: itself.
        assertThat(list.neighboursOf(2).map { it.id }).containsExactly(2L)

        // One station with a copy in each language: the hidden one is out of it, though it has the star as well.
        val copies = listOf(channel(5, "UK| Quay FM", favourite = true), channel(6, "FR| Quay FM", favourite = true).copy(qualityRank = 5)).map { it.copy(groupKey = "quay fm") }
        val one = RadioList.of(copies, categories, ViewerRules(), merged = true, languages = library.observeHiddenLanguages(StreamKind.LIVE).first())
        assertThat(one.sections.flatMap { it.stations }.flatMap { it.copies }.map { it.id }.distinct()).containsExactly(5L)
    }

    @Test
    fun `it is out of Sports`() = runBlocking<Unit> {
        db.categories().upsertAll(listOf(category("1", "Sport")))
        db.channels().upsertAll(listOf(channel(1, "UK| Harbour Sport", guide = "harbour"), channel(2, "FR| Port Sport", guide = "port")))
        db.programmes().upsertAll(
            listOf("harbour" to "Harbour Town v Bay City", "port" to "Port Rovers v Quay United").map { (guide, title) ->
                Programme(feedId = 1, epgChannelId = guide, startUtcMillis = now, endUtcMillis = now + 90 * 60_000L, title = title, category = "Sport")
            },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        suspend fun read() = withTimeout(60_000) {
            SportsGuide(db.programmes(), db.channels(), library, settings, scope, clock = { now }, settledMillis = 50).schedule.first { it?.complete == true }!!
        }.events.map { it.title }
        try {
            assertThat(read()).containsExactly("Harbour Town v Bay City", "Port Rovers v Quay United")
            hide("fr")
            assertThat(read()).containsExactly("Harbour Town v Bay City")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `it is out of the programmes that Search finds`() = runBlocking<Unit> {
        val epg = EpgRepository(
            programmeDao = db.programmes(), sourceDao = db.sources(), channelDao = db.channels(), feedDao = db.epgFeeds(), aliasDao = db.epgAliases(),
            api = XtreamApi(OkHttpClient()), http = OkHttpClient(), settings = settings,
        )
        db.channels().upsertAll(listOf(channel(1, "UK| Harbour", guide = "harbour"), channel(2, "FR| Port", guide = "port")))
        epg.addCustomFeed("Guide", "http://example.invalid/guide.xml")
        val feed = db.epgFeeds().all().first().id
        db.programmes().upsertAll(
            listOf("harbour", "port").map { Programme(feedId = feed, epgChannelId = it, startUtcMillis = now, endUtcMillis = now + 3_600_000, title = "Regatta") },
        )
        hide("fr")
        val languages = library.observeHiddenLanguages(StreamKind.LIVE).first()
        suspend fun found(includeHidden: Boolean) =
            epg.searchProgrammes("regatta", now, library.observeVisible().first(), includeHidden = includeHidden, languages = languages).last().map { it.channel.name }
        assertThat(found(includeHidden = false)).containsExactly("UK| Harbour")
        assertThat(found(includeHidden = true)).containsExactly("UK| Harbour", "FR| Port")
    }

    @Test
    fun `moving the switch of a language whose script is hidden`() {
        hide(LanguageDetector.SCRIPT_CYRILLIC)
        settings.setLanguageHidden("uk", false)
        assertThat(LanguageDetector.isHidden("uk", settings.hiddenLanguages.value)).isFalse()
        assertThat(LanguageDetector.isHidden("ru", settings.hiddenLanguages.value)).isTrue()
    }
}
