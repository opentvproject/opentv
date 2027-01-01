/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import android.util.Log
import app.opentv.data.antenna.isAntenna
import app.opentv.BuildConfig
import app.opentv.core.AppSettings
import app.opentv.core.ReusedRegex
import app.opentv.core.SearchFold
import app.opentv.data.db.CategoryDao
import app.opentv.data.db.ChannelDao
import app.opentv.data.db.EpisodeDao
import app.opentv.data.db.LanguageRow
import app.opentv.data.db.MovieDao
import app.opentv.data.db.PlaybackPositionDao
import app.opentv.data.db.RecordingDao
import app.opentv.data.db.SeriesDao
import app.opentv.data.db.SourceDao
import app.opentv.data.db.TitleGenres
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Episode
import app.opentv.data.model.LiveStreamFormat
import app.opentv.data.model.Movie
import app.opentv.data.model.Recording
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.parser.ChannelNameNormalizer
import app.opentv.data.parser.M3uParser
import app.opentv.data.parser.RadioMarks
import app.opentv.data.parser.VodTitleCleaner
import app.opentv.data.remote.AddressLogin
import app.opentv.data.remote.HdHomeRunApi
import app.opentv.data.remote.PortalTitle
import app.opentv.data.remote.StalkerApi
import app.opentv.data.remote.TmdbClient
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.portal.PortalLibrary
import app.opentv.data.repo.server.MediaServers
import app.opentv.data.repo.server.ServerLibrary
import app.opentv.player.ServedStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Keeps one channel per distinct quality signature, preserving order (so "best first" is
 * preserved when the caller has already sorted by rank).
 *
 * Two streams with the same rank AND the same label are treated as the same quality — one is
 * kept, the rest dropped. This is what collapses "RAW / RAW" and "HD / HD" duplicates down to
 * a single option, and turns a falsely-multi-quality channel back into a single one.
 */
internal fun distinctByQuality(channels: List<app.opentv.data.model.Channel>): List<app.opentv.data.model.Channel> {
    val seen = HashSet<String>()
    return channels.filter { seen.add("${it.qualityRank}|${it.qualityLabel.lowercase()}") }
}

/** A home/detail row: a genre label and the titles under it. Generic so movies and series share it. */
@androidx.compose.runtime.Immutable
data class GenreGroup<T>(val genre: String, val items: List<T>)

/**
 * One library entry a person is credited in — a movie or a series — for the Person screen's mixed
 * poster grid. A thin wrapper so the screen can render one grid yet still route a click to the right
 * detail page (movie vs series) without a second lookup.
 */
sealed interface PersonTitle {
    data class MovieItem(val movie: Movie) : PersonTitle
    data class SeriesItem(val series: Series) : PersonTitle
}

/** One quality variant of a film, with the quality parsed from its name by [ChannelNameNormalizer]. */
data class MovieVariant(val movie: Movie, val qualityLabel: String, val qualityRank: Int)

/** One logical film with its switchable quality tiers, best first — the VOD analogue of a channel group. */
@androidx.compose.runtime.Immutable
data class MovieVariantGroup(
    /** Best-quality variant: what a row shows and plays by default. */
    val primary: Movie,
    /** Every variant (including [primary]), best quality first. */
    val variants: List<MovieVariant>,
) {
    val hasMultipleQualities: Boolean get() = variants.size > 1
}

/** A standalone 4-digit release year (19xx/20xx) as it appears inside a VOD title. */
private val VOD_YEAR = ReusedRegex("""\b(19|20)\d{2}\b""")

/**
 * Collapses obvious quality variants of the same film — "The Godfather 1972 HD" and
 * "The Godfather 4K" — into one entry with switchable tiers, the VOD analogue of a channel's
 * quality group. Pure and in-memory: movies carry no stored groupKey, so the key is computed here
 * from the normalised, year-stripped name plus the year (the field, else the one embedded in the
 * name). Group order follows first appearance; variants within a group are best-quality first.
 *
 * It folds only genuine quality variants: edition tokens [ChannelNameNormalizer] does not know
 * (IMAX, EXTENDED, 3D) stay in the name and keep those cuts separate — intended. Two same-named
 * films that both lack any year will merge, an accepted edge for a best-effort collapse. A name
 * the normaliser can make nothing of is only the same as itself.
 */
internal fun collapseMovieVariants(movies: List<Movie>): List<MovieVariantGroup> {
    val groups = LinkedHashMap<String, MutableList<MovieVariant>>()
    for (movie in movies) {
        val embeddedYear = VOD_YEAR.find(movie.name)?.value?.toIntOrNull()
        val bareName = VOD_YEAR.replace(movie.name, " ")
        val normalized = ChannelNameNormalizer.normalize(bareName)
        val year = movie.year ?: embeddedYear
        val title = if (normalized.keyFromName) normalized.groupKey else "#" + bareName.trim()
        val key = title + "|" + (year?.toString() ?: "")
        groups.getOrPut(key) { mutableListOf() }
            .add(MovieVariant(movie, normalized.qualityLabel, normalized.qualityRank))
    }
    return groups.values.map { variants ->
        val ordered = variants.sortedWith(
            compareByDescending<MovieVariant> { it.qualityRank }.thenBy { it.movie.name },
        )
        MovieVariantGroup(primary = ordered.first().movie, variants = ordered)
    }
}

/**
 * Channels, movies and series.
 *
 * Same principle as [EpgRepository]: a refresh that fails must never leave the user with less
 * than they started with. Catalogue writes go through [ChannelDao.replaceCatalogue], which
 * merges rather than wipes and carries favourites, hidden flags and manual ordering across.
 */
class CatalogRepository(
    private val sourceDao: SourceDao,
    private val channelDao: ChannelDao,
    private val categoryDao: CategoryDao,
    private val movieDao: MovieDao,
    private val seriesDao: SeriesDao,
    private val episodeDao: EpisodeDao,
    private val positionDao: PlaybackPositionDao,
    private val recordingDao: RecordingDao,
    private val api: XtreamApi,
    private val stalkerApi: StalkerApi,
    private val mediaServers: MediaServers,
    private val serverLibrary: ServerLibrary,
    private val portalLibrary: PortalLibrary,
    private val tuners: HdHomeRunApi,
    private val http: OkHttpClient,
    private val settings: AppSettings,
    /** What a title played from a Stremio add-on is, by its media key. Null for any other key. */
    private val addonTitle: suspend (mediaKey: String) -> TitleIdentity? = { null },
    /** Runs after a category re-fetch stores channels, to join them to the cached guide. */
    private val onLiveResynced: suspend () -> Unit = {},
    /** Runs after a provider is deleted, so its guides go with it (issue #109). */
    private val onSourceDeleted: suspend (Long) -> Unit = {},
    /**
     * Runs after a show's episodes are stored, and again once more is known about the show itself
     * (its year, its public number), given its source and the provider's id for it.
     */
    private val onEpisodesStored: suspend (sourceId: Long, seriesId: String) -> Unit = { _, _ -> },
    /** Opens a playlist that was chosen with the system's file picker: see [PlaylistFiles]. */
    private val openChosen: (String) -> InputStream = { throw FileNotFoundException(it) },
) {

    /** TMDB back-fill for VOD detail pages, gated on a user-supplied key. See [TmdbClient]. */
    private val tmdb = TmdbClient(http, settings)

    sealed interface SyncResult {
        data class Success(
            val channelCount: Int,
            val movieCount: Int,
            val seriesCount: Int,
        ) : SyncResult

        data class Failed(val reason: String, val cause: Throwable?) : SyncResult
    }

    /**
     * The languages hidden among the [kind], and again whenever that changes. Null while none is.
     *
     * What the categories say is compared before it is passed on: a sync writes them all again, mostly without
     * changing any one's language, and going through 50,000 titles once more is work for a Fire Stick.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeHiddenLanguages(kind: StreamKind): Flow<HiddenLanguages?> =
        settings.hiddenLanguages.flatMapLatest { hidden ->
            if (hidden.isEmpty()) flowOf(null)
            else observeCategoryLanguages(kind).map { HiddenLanguages(hidden, it, areChannels = kind == StreamKind.LIVE) }
        }

    /** What the names of the categories say about the language of what is in them, by [AppSettings.categoryKey]. */
    fun observeCategoryLanguages(kind: StreamKind): Flow<Map<String, String>> =
        categoryDao.observe(kind).map { LanguageFilter.categoryLanguages(it) }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private suspend fun hiddenLanguages(kind: StreamKind): HiddenLanguages? = observeHiddenLanguages(kind).first()

    /**
     * This list as it is while no language is hidden, which is nearly always: then there is nothing more to
     * read and nothing to go through. Otherwise it is what [without] makes of it.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> Flow<List<T>>.hidingLanguages(kind: StreamKind, without: suspend (List<T>, HiddenLanguages) -> List<T>): Flow<List<T>> {
        val all = this
        return settings.hiddenLanguages.map { it.isEmpty() }.distinctUntilChanged().flatMapLatest { none ->
            if (none) all
            else combine(all, observeHiddenLanguages(kind)) { items, hidden -> if (hidden == null) items else without(items, hidden) }
                .flowOn(Dispatchers.Default)
        }
    }

    private fun Flow<List<Channel>>.langFilteredChannels() =
        hidingLanguages(StreamKind.LIVE) { channels, hidden -> channels.filterNot { hidden.hides(it) } }

    private fun Flow<List<Movie>>.langFilteredMovies() =
        hidingLanguages(StreamKind.MOVIE) { movies, hidden -> movies.filterNot { hidden.hides(it) } }

    private fun Flow<List<Series>>.langFilteredSeries() =
        hidingLanguages(StreamKind.SERIES) { series, hidden -> series.filterNot { hidden.hides(it) } }

    /**
     * Goes through the names of all the [kind], a page at a time: together they wouldn't fit into a small
     * device's memory. With [listed], only through those that aren't in a closed category.
     */
    private suspend fun eachPage(kind: StreamKind, listed: Boolean, use: (List<LanguageRow>) -> Unit) {
        val open = if (listed && kind == StreamKind.LIVE) observeVisible().first() else null
        val closed = if (listed && kind != StreamKind.LIVE) observeClosedTitles(kind).first() else ""
        var after = 0L
        while (true) {
            val rows = when (kind) {
                StreamKind.LIVE -> channelDao.languageRows(after, CENSUS_PAGE)
                StreamKind.MOVIE -> movieDao.languageRows(after, closed, CENSUS_PAGE)
                StreamKind.SERIES -> seriesDao.languageRows(after, closed, CENSUS_PAGE)
            }
            if (rows.isEmpty()) return
            use(if (open == null) rows else rows.filter { open.lists(it.sourceId, it.categoryId) })
            if (rows.size < CENSUS_PAGE) return
            after = rows.last().id
        }
    }

    /** What each detectable language holds, for the "Hide by language" picker, with those in it that are hidden. */
    suspend fun languageCensus(): List<LanguageFilter.Stat> = withContext(Dispatchers.Default) {
        val census = LanguageFilter.Census()
        for (kind in StreamKind.entries) {
            val categories = LanguageFilter.categoryLanguages(categoryDao.allByKind(kind))
            eachPage(kind, listed = true) { census.add(kind, it, categories) }
        }
        census.result()
    }

    /**
     * The categories where nothing is left to list, because all of it is in a hidden language, as
     * [AppSettings.categoryKey]s. One that has nothing in it anyway isn't among them: the films of a provider
     * aren't there before somebody wants to see them.
     *
     * Going through all the names takes a small device seconds, and the app can't start before it knows this. So
     * the first answer is the one from the last time, and it is looked into again once the start is over. That is
     * only worth it for other names: a star, or a film's page that was opened, is a change to the table as well.
     */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    fun observeEmptiedCategories(kind: StreamKind): Flow<Set<String>> =
        settings.hiddenLanguages.flatMapLatest { hidden ->
            if (hidden.isEmpty()) return@flatMapLatest flowOf(emptySet())
            val known = settings.emptiedCategories(kind, hidden)
            val changes = when (kind) {
                StreamKind.LIVE -> channelDao.observeAnyVisible(null)
                StreamKind.MOVIE -> movieDao.observeAny()
                StreamKind.SERIES -> seriesDao.observeAny()
            }
            // A sync writes in hundreds of steps: not before it has stopped. Only an answer that isn't known is wanted at once.
            var waits = known != null
            combine(changes.debounce { if (waits) SETTLED_MILLIS else 0L.also { waits = true } }, observeCategoryLanguages(kind)) { _, languages ->
                HiddenLanguages(hidden, languages, areChannels = kind == StreamKind.LIVE)
            }.mapLatest { languages ->
                val names = "${languages.hashCode()} ${namesMark(kind)}"
                settings.emptiedCategories(kind, hidden, names) ?: run {
                    val leftovers = LanguageFilter.Leftovers(languages)
                    eachPage(kind, listed = false, leftovers::add)
                    leftovers.emptied().also { settings.setEmptiedCategories(kind, hidden, it, names) }
                }
            }.onStart { if (known != null) emit(known) }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    /** Another one than before if there can be other names among the [kind] since, or in other categories, or an app that reads them differently. */
    private suspend fun namesMark(kind: StreamKind): String {
        val version = settings.namesVersion(kind)
        val rows = when (kind) {
            StreamKind.LIVE -> channelDao.languageRowsMark()
            StreamKind.MOVIE -> movieDao.languageRowsMark()
            StreamKind.SERIES -> seriesDao.languageRowsMark()
        }
        return "$rows $version ${BuildConfig.VERSION_CODE}"
    }

    fun observeChannels(sourceId: Long? = null, categoryId: String? = null): Flow<List<Channel>> =
        channelDao.observe(sourceId, categoryId).langFilteredChannels()

    fun observeChannelsIn(categoryIds: List<String>): Flow<List<Channel>> =
        channelDao.observeInCategories(categoryIds).langFilteredChannels()

    /**
     * Channels in a set of categories INCLUDING hidden ones, optionally scoped to one source — the
     * channel manager's browse feed. Separate from [observeChannelsIn] (which drops `hidden` rows
     * for the guide) because the manager must show hidden channels so they can be un-hidden.
     */
    fun observeChannelsInIncludingHidden(sourceId: Long?, categoryIds: List<String>): Flow<List<Channel>> =
        channelDao.observeInCategoriesIncludingHidden(sourceId, categoryIds)

    /** Favourite channels, in the user's own order where they have set one. See [LanguageFilter.favourites]. */
    fun observeFavouriteChannels(): Flow<List<Channel>> =
        channelDao.observeFavourites().hidingLanguages(StreamKind.LIVE) { favourites, hidden ->
            if (isMerged) LanguageFilter.favourites(favourites, hidden) else favourites
        }.combine(settings.favouriteOrder) { favourites, order ->
            favourites.inFavouriteOrder(order)
        }

    /** Whether the copies of a channel are one line in the lists, and not one each as in the provider's own. */
    private val isMerged get() = settings.playlistMode.value != AppSettings.PlaylistMode.ORIGINAL

    /** Every radio station that isn't hidden, whatever its category. */
    fun observeRadioStations(): Flow<List<Channel>> = channelDao.observeRadio()

    fun observeFavouriteMovies(): Flow<List<Movie>> = movieDao.observeFavourites()

    fun observeFavouriteSeries(): Flow<List<Series>> = seriesDao.observeFavourites()

    /** Whether there are visible channels on disk, of one provider or of any — the UI uses this to tell
     * "guide still building" (channels exist) apart from "nothing loaded" (a failed or empty sync). */
    fun observeHasChannels(sourceId: Long? = null): Flow<Boolean> = channelDao.observeAnyVisible(sourceId)

    fun observeCategories(kind: StreamKind): Flow<List<Category>> = categoryDao.observe(kind)

    /** The live categories that have a channel to show, as [AppSettings.categoryKey]s. */
    fun observeFilledCategories(): Flow<Set<String>> =
        categoryDao.observeFilled()
            .map { rows -> rows.mapTo(HashSet<String>()) { AppSettings.categoryKey(it.sourceId, it.categoryId) } }
            .combine(observeEmptiedCategories(StreamKind.LIVE)) { filled, emptied -> if (emptied.isEmpty()) filled else filled - emptied }
            .distinctUntilChanged()

    /**
     * Which channels the viewer may be shown now. Changes when a category is switched off or hidden
     * behind the PIN, and when the hidden ones are shown for this session.
     */
    fun observeVisible(): Flow<VisibleChannels> = flow {
        val rules = ViewerRules.observe(settings)
        // Only name-based category locks need the category table. Switched-off categories and
        // individual channel locks already carry their keys. Once a lock is set, keep observing
        // categories through unlocks so re-locking can use the current list immediately.
        if (settings.hiddenCategories.value.isEmpty()) {
            rules.takeWhile { it.behindPin.isEmpty }.collect { emit(it.over(emptyList())) }
        }
        emitAll(combine(rules, observeCategories(StreamKind.LIVE)) { viewer, live -> viewer.over(live) })
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    /** The channels to list now, of one provider or of all, for a list that is read once. */
    suspend fun listedChannels(sourceId: Long? = null): List<Channel> = listed(observeChannels(sourceId))

    /** The favourites to list now, likewise. */
    suspend fun listedFavourites(): List<Channel> = listed(observeFavouriteChannels())

    /**
     * What the buttons for the next channel go through when [channel] was opened without a list: those of its provider.
     * Or the favourites, for one that is only listed there, because its language is hidden.
     */
    suspend fun listedWith(channel: Channel): List<Channel> {
        val listed = onceEach(listedChannels(channel.sourceId), channel)
        if (listed.any { it.id == channel.id }) return listed
        return onceEach(listedFavourites(), channel).takeIf { favourites -> favourites.any { it.id == channel.id } } ?: listed
    }

    /**
     * [channels] the way a list shows them: once each, however many copies the provider has, unless the
     * viewer wants the provider's own list. [onScreen] stands for its copies, the best quality for others.
     */
    fun onceEach(channels: List<Channel>, onScreen: Channel): List<Channel> {
        if (settings.playlistMode.value == AppSettings.PlaylistMode.ORIGINAL) return channels
        return channels.groupBy<Channel, Any> { it.groupKey.ifEmpty { it.id } }.map { (key, copies) ->
            if (key == onScreen.groupKey || key == onScreen.id) onScreen else copies.maxBy { it.qualityRank }
        }
    }

    /** Whether the viewer would find this channel in a list. Reads nothing while no category and no language is hidden. */
    suspend fun mayList(channelId: Long): Boolean {
        val rules = ViewerRules.observe(settings).first()
        val languages = hiddenLanguages(StreamKind.LIVE)
        if (rules.off.isEmpty() && rules.behindPin.isEmpty && languages == null) return true
        val channel = channel(channelId) ?: return false
        if (!rules.over(everyLiveCategory()).lists(channel)) return false
        // A favourite can be listed whatever its language.
        return languages?.hides(channel) != true || (channel.favourite && observeFavouriteChannels().first().any { it.id == channel.id })
    }

    /**
     * Whether [channel] is in a category that is hidden behind the PIN, and not being shown for this session.
     * One that is only switched off isn't: anybody can switch it on again.
     */
    suspend fun isBehindPin(channel: Channel): Boolean {
        val rules = ViewerRules.observe(settings).first().copy(off = emptySet())
        return settings.pinIsSet.value && !rules.behindPin.isEmpty && !rules.over(everyLiveCategory()).lists(channel)
    }

    private suspend fun listed(channels: Flow<List<Channel>>): List<Channel> {
        val visible = observeVisible().first()
        return channels.first().filter(visible::lists)
    }

    fun observeMovies(categoryId: String? = null, sourceId: Long? = null): Flow<List<Movie>> =
        movieDao.observe(categoryId, sourceId).langFilteredMovies()

    fun observeSeries(categoryId: String? = null, sourceId: Long? = null): Flow<List<Series>> =
        seriesDao.observe(categoryId, sourceId).langFilteredSeries()

    fun observeEpisodes(sourceId: Long, seriesId: String): Flow<List<Episode>> =
        episodeDao.observeForSeries(sourceId, seriesId)

    // Searches ignore case and accents (see SearchFold): the database over-matches, and the rows
    // are checked properly here before the usual cap is applied. A section switched off in
    // Settings → Content finds nothing: its tab is hidden, so Search must not lead back into it.
    // [includeHidden] brings back channels hidden one by one; switched-off and PIN-locked categories
    // stay out regardless, as their channels may not even be stored.
    // The same goes for hidden languages, and for the hidden categories of films and shows.
    fun searchChannels(query: String, includeHidden: Boolean = false): Flow<List<Channel>> =
        whenSectionOn(settings.liveEnabled) { searchChannels(query, includeHidden, observeVisible()) }

    /** The channel manager's search (Settings): a tool for tidying channels, so not gated. */
    fun searchChannelsIncludingHidden(query: String): Flow<List<Channel>> =
        searchChannels(query, includeHidden = true, flowOf(null))

    private fun searchChannels(query: String, includeHidden: Boolean, rules: Flow<VisibleChannels?>): Flow<List<Channel>> {
        val matches = SearchFold.matcher(query)
        return hiddenLanguagesIn(StreamKind.LIVE, includeHidden).flatMapLatest { languages ->
            combine(channelDao.searchLoose(SearchFold.likePattern(query), query.trim(), includeHidden, looseLimit(languages)), rules) { rows, visible ->
                Triple(rows, visible, languages)
            }
        }.map { (rows, visible, languages) ->
            val context = currentCoroutineContext()
            val ids = rows.asSequence()
                .onEach { context.ensureActive() }
                .filter { visible == null || visible.lists(it.sourceId, it.categoryId) }
                .filter { matches(it.displayName) || matches(it.name) }
                .filter { languages?.hides(it.sourceId, it.categoryId, it.name) != true }
                .map { it.id }
                .take(SEARCH_LIMIT).toList()
            // Records may have changed since the candidate read; recheck names and visibility.
            val found = (if (ids.isEmpty()) emptyList() else channelDao.searchByIds(ids, includeHidden))
                .filter { (visible == null || visible.lists(it)) && (matches(it.displayName) || matches(it.name)) }
                .associateBy { it.id }
            ids.mapNotNull(found::get)
        }.flowOn(Dispatchers.Default)
    }

    /** With languages hidden, all the first thousands of a common word can be in one of them. */
    private fun looseLimit(hidden: HiddenLanguages?) = if (hidden == null) SEARCH_LOOSE_LIMIT else SEARCH_LOOSE_LIMIT * 10

    /** Search has a box for what is hidden. With that ticked, no language is left out. */
    private fun hiddenLanguagesIn(kind: StreamKind, includeHidden: Boolean): Flow<HiddenLanguages?> =
        if (includeHidden) flowOf(null) else observeHiddenLanguages(kind)

    // A category of films or shows that the viewer has hidden is left out (#145), unless the caller asks
    // for it: Search has a box for that. The box brings back hidden languages too, as it does for channels.
    @OptIn(ExperimentalCoroutinesApi::class)
    fun searchMovies(query: String, includeHiddenCategories: Boolean = false): Flow<List<Movie>> {
        val matches = SearchFold.matcher(query)
        return whenSectionOn(settings.moviesEnabled) {
            (if (includeHiddenCategories) flowOf("") else observeClosedTitles(StreamKind.MOVIE))
                .combine(hiddenLanguagesIn(StreamKind.MOVIE, includeHiddenCategories), ::Pair)
                .flatMapLatest { (closed, languages) ->
                    movieDao.searchLoose(SearchFold.likePattern(query), query.trim(), closed, looseLimit(languages))
                        .map { rows ->
                            val context = currentCoroutineContext()
                            val ids = rows.asSequence().onEach { context.ensureActive() }
                                .filter { matches(it.name) && languages?.hides(it.sourceId, it.categoryId, it.name) != true }
                                .map { it.id }.take(SEARCH_LIMIT).toList()
                            val found = (if (ids.isEmpty()) emptyList() else movieDao.searchByIds(ids, closed))
                                .filter { matches(it.name) }.associateBy { it.id }
                            ids.mapNotNull(found::get)
                        }
                }
                .flowOn(Dispatchers.Default)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun searchSeries(query: String, includeHiddenCategories: Boolean = false): Flow<List<Series>> {
        val matches = SearchFold.matcher(query)
        return whenSectionOn(settings.seriesEnabled) {
            (if (includeHiddenCategories) flowOf("") else observeClosedTitles(StreamKind.SERIES))
                .combine(hiddenLanguagesIn(StreamKind.SERIES, includeHiddenCategories), ::Pair)
                .flatMapLatest { (closed, languages) ->
                    seriesDao.searchLoose(SearchFold.likePattern(query), query.trim(), closed, looseLimit(languages))
                        .map { rows ->
                            val context = currentCoroutineContext()
                            val ids = rows.asSequence().onEach { context.ensureActive() }
                                .filter { matches(it.name) && languages?.hides(it.sourceId, it.categoryId, it.name) != true }
                                .map { it.id }.take(SEARCH_LIMIT).toList()
                            val found = (if (ids.isEmpty()) emptyList() else seriesDao.searchByIds(ids, closed))
                                .filter { matches(it.name) }.associateBy { it.id }
                            ids.mapNotNull(found::get)
                        }
                }
                .flowOn(Dispatchers.Default)
        }
    }

    /** [results] while the section is on, nothing while it is off; follows the switch live. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> whenSectionOn(section: Flow<Boolean>, results: () -> Flow<List<T>>): Flow<List<T>> =
        section.flatMapLatest { on -> if (on) results() else flowOf(emptyList()) }

    suspend fun channel(id: Long): Channel? = channelDao.byId(id)

    suspend fun movie(id: Long): Movie? = movieDao.byId(id)

    suspend fun moviesByIds(ids: List<Long>): Map<Long, Movie> {
        if (ids.isEmpty()) return emptyMap()
        return ids.distinct().chunked(500).flatMap { movieDao.byIds(it) }.associateBy { it.id }
    }

    /**
     * The IMDb id for a film, for Stremio add-on stream lookups: the provider's own, or else resolved
     * through the user's TMDB key (using the provider's TMDB id when present, else a title+year
     * search). Null without a match — the add-on feature stays inert rather than guessing.
     */
    suspend fun imdbIdFor(movie: Movie): String? = withContext(Dispatchers.IO) {
        TitleIdentity.imdb(movie.imdbId)
            ?: tmdb.imdbId(title = movie.name, year = movie.year, isMovie = true, tmdbId = movie.tmdbId)
    }

    /**
     * The name, year and public numbers of the film or episode [mediaKey] stands for. Null for
     * anything else the player shows (a recording, catch-up), which has none.
     */
    suspend fun identify(mediaKey: String): TitleIdentity? = withContext(Dispatchers.IO) {
        addonTitle(mediaKey)?.let { return@withContext it }
        val id = mediaKey.substringAfter(':', "").toLongOrNull() ?: return@withContext null
        when {
            mediaKey.startsWith("movie:") -> movieDetail(id)?.let {
                TitleIdentity.of(isMovie = true, it.name, it.year, it.imdbId, it.tmdbId)
            }
            mediaKey.startsWith("ep:") -> episodeDao.byId(id)?.let { episode ->
                val show = seriesDao.byProviderId(episode.sourceId, episode.seriesId)
                    ?.let { seriesDetail(it.id) ?: it } ?: return@withContext null
                TitleIdentity.of(
                    isMovie = false, show.name, show.year, show.imdbId, show.tmdbId, episode.season, episode.episodeNumber,
                )
            }
            else -> null
        }
    }

    /**
     * [identify] for a whole list, from what is stored alone: no provider is asked about any of
     * them. Leaves out what isn't a film or an episode, and what is no longer there.
     */
    suspend fun identifyStored(mediaKeys: Collection<String>): Map<String, TitleIdentity> = withContext(Dispatchers.IO) {
        fun ids(prefix: String) = mediaKeys.filter { it.startsWith(prefix) }.mapNotNull { it.removePrefix(prefix).toLongOrNull() }
        val episodes = episodesByIds(ids("ep:"))
        val shows = seriesForProviderIds(episodes.values.map { it.seriesId })
        buildMap {
            for (key in mediaKeys) addonTitle(key)?.let { put(key, it) }
            for ((id, film) in moviesByIds(ids("movie:"))) {
                put("movie:$id", TitleIdentity.of(isMovie = true, film.name, film.year, film.imdbId, film.tmdbId))
            }
            for ((id, episode) in episodes) {
                val show = shows[episode.sourceId to episode.seriesId] ?: continue
                val title = TitleIdentity.of(
                    isMovie = false, show.name, show.year, show.imdbId, show.tmdbId, episode.season, episode.episodeNumber,
                )
                put("ep:$id", title)
            }
        }
    }

    /**
     * The IMDb number of a film, or of an episode's show: the source's own, else through the
     * viewer's TMDB key. One found that way is kept, so it is only ever looked up once.
     */
    suspend fun imdbIdFor(mediaKey: String, title: TitleIdentity): String? = withContext(Dispatchers.IO) {
        title.imdbId ?: tmdb.imdbId(title.title, title.year, title.isMovie, title.tmdbId)?.also { found ->
            val id = mediaKey.substringAfter(':', "").toLongOrNull() ?: return@also
            if (title.isMovie) {
                movieDao.byId(id)?.let { movieDao.upsertAll(listOf(it.copy(imdbId = found))) }
            } else {
                episodeDao.byId(id)?.let { seriesDao.byProviderId(it.sourceId, it.seriesId) }
                    ?.let { seriesDao.upsertAll(listOf(it.copy(imdbId = found))) }
            }
        }
    }

    suspend fun episode(id: Long): Episode? = episodeDao.byId(id)

    suspend fun episodesByIds(ids: List<Long>): Map<Long, Episode> {
        if (ids.isEmpty()) return emptyMap()
        return ids.distinct().chunked(500).flatMap { episodeDao.byIds(it) }.associateBy { it.id }
    }

    /**
     * The one after it.
     *
     * What is stored of a show is as old as the last look at its page. Where that has nothing to go on with,
     * the provider is asked: a new episode may be out.
     */
    suspend fun nextEpisode(episodeId: Long): Episode? {
        val current = episodeDao.byId(episodeId) ?: return null
        // Up to 0.17.1, those that came without a number were stored with 0. They have one now.
        if (current.episodeNumber > 0) after(current)?.let { return it }
        sourceDao.byId(current.sourceId)?.let { ensureEpisodes(it, current.seriesId) }
        return episodeDao.byId(episodeId)?.let { after(it) }
    }

    /** The next one that is stored. The last of the specials has none: the story doesn't begin there. */
    private suspend fun after(episode: Episode): Episode? =
        episodeDao.nextForSeries(episode.sourceId, episode.seriesId, episode.season, episode.episodeNumber)
            ?.takeUnless { episode.season == 0 && it.season != 0 }

    suspend fun seriesForEpisode(sourceId: Long, seriesId: String): Series? =
        seriesDao.byProviderId(sourceId, seriesId)

    suspend fun seriesForProviderIds(seriesIds: List<String>): Map<Pair<Long, String>, Series> {
        if (seriesIds.isEmpty()) return emptyMap()
        return seriesIds.distinct().chunked(500)
            .flatMap { seriesDao.byProviderIds(it) }
            .associateBy { it.sourceId to it.seriesId }
    }

    suspend fun series(id: Long): app.opentv.data.model.Series? = seriesDao.byId(id)

    // ---- Netflix-style home feeds ---------------------------------------------------------------
    // All local: derived from the catalogue already on disk plus the active profile's watch history.
    // The plain catalogue rows (recently added) are Flows so they fill in live as a VOD sync lands;
    // the computed rows (recommended, by-genre, more-like-this) are one-shot suspend reads, cheap
    // enough to recompute on screen open over a few thousand titles (one in-memory pass each — a
    // per-genre LIKE query would multiply round-trips and match substrings). A later UI agent wraps
    // these into home rows and detail screens.

    /**
     * The categories of films or of shows that the viewer has hidden, as the queries take them, and again
     * whenever that changes. What is in them is out of every list and of Search, but for favourites and
     * what the viewer has begun to watch.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeClosedTitles(kind: StreamKind): Flow<String> =
        (if (kind == StreamKind.MOVIE) settings.userHiddenMovieCategories else settings.userHiddenSeriesCategories)
            .flatMapLatest { hidden -> if (hidden.isEmpty()) flowOf("") else observeCategories(kind).map { closedTitles(it, hidden) } }
            .distinctUntilChanged()

    private suspend fun closedFilms() = observeClosedTitles(StreamKind.MOVIE).first()

    private suspend fun closedShows() = observeClosedTitles(StreamKind.SERIES).first()

    /** "Recently Added" movies, newest first, of one provider or (null) of all of them. Reactive. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recentlyAddedMovies(sourceId: Long? = null, limit: Int = 30): Flow<List<Movie>> =
        observeClosedTitles(StreamKind.MOVIE).flatMapLatest { closed ->
            movieDao.observeRecentlyAdded(limit, sourceId, closed).hidingLanguages(StreamKind.MOVIE) { newest, hidden ->
                // Older ones take the places of those that are hidden: a provider can add thirty in one language at a time.
                if (newest.none { hidden.hides(it) }) newest
                else shownOf(movieDao.newestIds(sourceId, closed), limit, hidden, movieDao::languageRowsOf).let { ids ->
                    val films = movieDao.byIds(ids).associateBy { it.id }
                    ids.mapNotNull(films::get)
                }
            }
        }

    /** "Recently Added" series, newest first. Reactive. See [recentlyAddedMovies]. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recentlyAddedSeries(sourceId: Long? = null, limit: Int = 30): Flow<List<Series>> =
        observeClosedTitles(StreamKind.SERIES).flatMapLatest { closed ->
            seriesDao.observeRecentlyAdded(limit, sourceId, closed).hidingLanguages(StreamKind.SERIES) { newest, hidden ->
                if (newest.none { hidden.hides(it) }) newest
                else shownOf(seriesDao.newestIds(sourceId, closed), limit, hidden, seriesDao::languageRowsOf).let { ids ->
                    val shows = seriesDao.byIds(ids).associateBy { it.id }
                    ids.mapNotNull(shows::get)
                }
            }
        }

    /** The first [limit] of these [ids] whose language isn't [hidden]. No more [names] are read than it takes. */
    private suspend fun shownOf(ids: List<Long>, limit: Int, hidden: HiddenLanguages?, names: suspend (List<Long>) -> List<LanguageRow>): List<Long> {
        if (hidden == null) return ids.take(limit)
        val shown = ArrayList<Long>()
        for (some in ids.chunked(500)) {
            val open = names(some).filterNot { hidden.hides(it) }.mapTo(HashSet()) { it.id }
            some.filterTo(shown) { it in open }
            if (shown.size >= limit) break
        }
        return shown.take(limit)
    }

    /** Every movie, newest first, of one provider or (null) of all that are switched on — for a
     *  caller that wants to build its own groupings. Without the languages the user hid. */
    suspend fun allMovies(sourceId: Long? = null): List<Movie> = withContext(Dispatchers.IO) {
        val hidden = hiddenLanguages(StreamKind.MOVIE)
        movieDao.shown(sourceId, closedFilms()).let { all -> if (hidden == null) all else all.filterNot { hidden.hides(it) } }
    }

    /** Scan only ranking columns. Fetch full titles (including URLs and artwork) for shelf winners. */
    internal suspend fun movieHome(profileId: Long, sourceId: Long?) = withContext(Dispatchers.IO) {
        val watched = watchedMovieIds(profileId)
        val skip = hiddenLanguageIds(StreamKind.MOVIE)
        val shelves = movieDao.homeTitles(sourceId, closedFilms()).use { cursor ->
            homeShelves(cursor, watched, skip)
        }
        val movies = movieDao.byIds(shelves.ids()).associateBy { it.id }
        shelves.recommended.mapNotNull(movies::get) to shelves.groups(movies)
    }

    internal suspend fun seriesHome(sourceId: Long?) = withContext(Dispatchers.IO) {
        val skip = hiddenLanguageIds(StreamKind.SERIES)
        val shelves = seriesDao.homeTitles(sourceId, closedShows()).use { cursor ->
            homeShelves(cursor, null, skip)
        }
        shelves.groups(seriesDao.byIds(shelves.ids()).associateBy { it.id })
    }

    /**
     * Ids of the films or shows in a language the viewer hid, for the home shelves. Their scan reads only
     * the ranking columns, which can't tell a language, and filtering the winners afterwards would leave a
     * shelf short. Read a census page at a time so the names never sit in memory at once. Nothing hidden
     * (the default) costs nothing.
     */
    private suspend fun hiddenLanguageIds(kind: StreamKind): Set<Long> {
        val hidden = hiddenLanguages(kind) ?: return emptySet()
        val ids = HashSet<Long>()
        eachPage(kind, listed = true) { rows -> rows.forEach { if (hidden.hides(it)) ids += it.id } }
        return ids
    }

    private class Shelves(val recommended: List<Long>, val genres: List<GenreGroup<Long>>) {
        fun ids() = (recommended + genres.flatMap { it.items }).distinct()
        fun <T : Any> groups(titles: Map<Long, T>) =
            genres.map { GenreGroup(it.genre, it.items.mapNotNull(titles::get)) }
    }

    /** A null watch set denotes the series page, which has no recommendation row. */
    private fun homeShelves(cursor: android.database.Cursor, watched: Set<Long>?, skip: Set<Long> = emptySet()): Shelves {
        val affinity = HashMap<String, Int>()
        if (!watched.isNullOrEmpty()) {
            while (cursor.moveToNext()) {
                if (cursor.getLong(0) !in watched) continue
                for (genre in splitGenres(cursor.getString(1))) affinity[genre] = (affinity[genre] ?: 0) + 1
            }
            cursor.moveToPosition(-1)
        }

        class Bucket {
            var count = 0
            val ids = mutableListOf<Long>()
        }
        class Candidate(val id: Long, val score: Int, val rating: Double, val position: Int)
        // The cursor is newest first. Keep the worst entry at the head, dropping it at 31.
        val order = compareBy<Candidate> { it.score }.thenBy { it.rating }.thenByDescending { it.position }
        val best = java.util.PriorityQueue(30, order)
        val buckets = linkedMapOf<String, Bucket>()
        while (cursor.moveToNext()) {
            val id = cursor.getLong(0)
            if (id in skip) continue
            var score = 0
            for (genre in splitGenres(cursor.getString(1))) {
                val bucket = buckets.getOrPut(genre) { Bucket() }
                if (bucket.count++ < 30) bucket.ids.add(id)
                score += affinity[genre] ?: 0
            }
            if (watched == null || id in watched) continue
            val rating = if (cursor.isNull(2)) -1.0 else cursor.getDouble(2)
            if (best.size == 30) {
                val worst = best.element()
                if (score < worst.score || (score == worst.score && rating <= worst.rating)) continue
                best.remove()
            }
            best.add(Candidate(id, score, rating, cursor.position))
        }
        val ranked = best.sortedWith(order.reversed())
        val recommended = if (ranked.firstOrNull()?.score == 0) ranked else ranked.takeWhile { it.score > 0 }
        val genres = buckets.entries.sortedByDescending { it.value.count }.take(12)
            .map { GenreGroup(it.key, it.value.ids) }
        return Shelves(recommended.map { it.id }, genres)
    }

    /** Every series, newest first. See [allMovies]. */
    suspend fun allSeries(sourceId: Long? = null): List<Series> = withContext(Dispatchers.IO) {
        val hidden = hiddenLanguages(StreamKind.SERIES)
        seriesDao.shown(sourceId, closedShows()).let { all -> if (hidden == null) all else all.filterNot { hidden.hides(it) } }
    }

    /** How many movies / series those are — a cheap COUNT the home screen uses to tell "the
     *  library grew" from "unchanged since last open" without loading every row. */
    suspend fun movieCount(sourceId: Long? = null): Int = withContext(Dispatchers.IO) { movieDao.shownCount(sourceId, closedFilms()) }
    suspend fun seriesCount(sourceId: Long? = null): Int = withContext(Dispatchers.IO) { seriesDao.shownCount(sourceId, closedShows()) }

    /**
     * Movies grouped by genre for the by-genre home rows: the [maxGenres] biggest genres, each with
     * up to [perGenre] titles (newest first). A movie appears under every genre it lists — provider
     * genre strings are frequently multi-valued ("Action, Thriller" / "Action|Thriller"), so they
     * are split on comma and pipe (see [splitGenres]).
     */
    suspend fun moviesByGenre(maxGenres: Int = 12, perGenre: Int = 30): List<GenreGroup<Movie>> =
        withContext(Dispatchers.IO) { groupByGenre(allMovies(), Movie::genre, maxGenres, perGenre) }

    /** Series grouped by genre for the by-genre home rows. See [moviesByGenre]. */
    suspend fun seriesByGenre(maxGenres: Int = 12, perGenre: Int = 30): List<GenreGroup<Series>> =
        withContext(Dispatchers.IO) { groupByGenre(allSeries(), Series::genre, maxGenres, perGenre) }

    /**
     * Movies grouped by genre from an ALREADY-LOADED list — the single-scan path the home screen
     * uses. [VodViewModel.loadHomeFeeds] reads [allMovies] once and hands that one list to this, to
     * [recommendedMoviesFrom], etc., so opening Movies scans the (20k-title) table once instead of
     * once per row. Pure grouping, off the main thread. See [moviesByGenre] for the scanning variant.
     */
    suspend fun moviesByGenreFrom(all: List<Movie>, maxGenres: Int = 12, perGenre: Int = 30): List<GenreGroup<Movie>> =
        withContext(Dispatchers.Default) { groupByGenre(all, Movie::genre, maxGenres, perGenre) }

    /** Series grouped by genre from an already-loaded list — the single-scan path. See [moviesByGenreFrom]. */
    suspend fun seriesByGenreFrom(all: List<Series>, maxGenres: Int = 12, perGenre: Int = 30): List<GenreGroup<Series>> =
        withContext(Dispatchers.Default) { groupByGenre(all, Series::genre, maxGenres, perGenre) }

    /**
     * "Recommended for you" — a simple, explainable genre-affinity heuristic, no ML.
     *
     * Tallies the genres of the movies this profile has watched or resumed, then returns the
     * highest-scoring UNWATCHED movies, where a movie's score is how many of its genres the profile
     * favours (ties broken by rating, then recency). With no usable history — a fresh profile, or
     * only watched movies that carry no genre — it falls back to top-rated, then recently-added.
     */
    suspend fun recommendedMovies(profileId: Long, limit: Int = 30): List<Movie> =
        withContext(Dispatchers.IO) { recommendFrom(allMovies(), watchedMovieIds(profileId), limit) }

    /**
     * "Recommended for you" from an ALREADY-LOADED movie list — the single-scan path (see
     * [recommendedMovies]). Only the profile's watch history is read from disk here; the movie
     * library is the caller's [allMovies] list, shared with the genre rows so the home screen scans
     * the (20k-title) table once for the whole home feed rather than once per row.
     */
    suspend fun recommendedMoviesFrom(all: List<Movie>, profileId: Long, limit: Int = 30): List<Movie> =
        withContext(Dispatchers.IO) { recommendFrom(all, watchedMovieIds(profileId), limit) }

    /** The movie ids this profile has watched or resumed — the input to the affinity heuristic. */
    private suspend fun watchedMovieIds(profileId: Long): Set<Long> =
        positionDao.forProfile(profileId).mapNotNull { movieIdFromMediaKey(it.mediaKey) }.toSet()

    /** The pure genre-affinity ranking pass shared by [recommendedMovies] and [recommendedMoviesFrom]. */
    private fun recommendFrom(all: List<Movie>, watchedMovieIds: Set<Long>, limit: Int): List<Movie> {
        val byId = all.associateBy { it.id }

        val affinity = HashMap<String, Int>()
        for (id in watchedMovieIds) {
            val watched = byId[id] ?: continue
            for (genre in splitGenres(watched.genre)) affinity[genre] = (affinity[genre] ?: 0) + 1
        }

        val unwatched = all.filter { it.id !in watchedMovieIds }

        fun topRatedFallback(): List<Movie> = unwatched
            .sortedWith(compareByDescending<Movie> { it.rating ?: -1.0 }.thenByDescending { it.addedMillis })
            .take(limit)

        if (affinity.isEmpty()) return topRatedFallback()

        val ranked = unwatched
            .map { it to genreScore(it.genre, affinity) }
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<Movie, Int>> { it.second }
                    .thenByDescending { it.first.rating ?: -1.0 }
                    .thenByDescending { it.first.addedMillis },
            )
            .map { it.first }
            .take(limit)

        return ranked.ifEmpty { topRatedFallback() }
    }

    /**
     * "More Like This" for a movie: other titles sharing a genre, most genres in common first,
     * same-source titles preferred, the film itself excluded. Falls back to other titles in the
     * same source/category when the movie has no genre metadata to match on.
     */
    suspend fun moreLikeThis(movie: Movie, limit: Int = 20): List<Movie> = withContext(Dispatchers.IO) {
        val hidden = hiddenLanguages(StreamKind.MOVIE)
        val genres = splitGenres(movie.genre).toSet()
        if (genres.isEmpty()) {
            return@withContext moviesShown(limit, hidden) { movieDao.similarByCategory(movie.sourceId, movie.categoryId, movie.id, closedFilms(), it) }
        }
        val alike = shownOf(mostAlike(movieDao.genres(movie.id, closedFilms()), genres, movie.sourceId), limit, hidden, movieDao::languageRowsOf)
        val films = movieDao.byIds(alike).associateBy { it.id }
        alike.mapNotNull(films::get)
    }

    /** Up to [limit] of the films that [read] finds, when it is asked for more than that if some may be [hidden]. */
    private suspend fun moviesShown(limit: Int, hidden: HiddenLanguages?, read: suspend (limit: Int) -> List<Movie>): List<Movie> =
        if (hidden == null) read(limit) else read(maxOf(limit, CHOICE)).filterNot { hidden.hides(it) }.take(limit)

    /** See [moviesShown]. */
    private suspend fun seriesShown(limit: Int, hidden: HiddenLanguages?, read: suspend (limit: Int) -> List<Series>): List<Series> =
        if (hidden == null) read(limit) else read(maxOf(limit, CHOICE)).filterNot { hidden.hides(it) }.take(limit)

    /** The ids of those [titles] that have any of the [genres]: with the most of them first, then those of [sourceId] and the best rated. */
    private fun mostAlike(titles: List<TitleGenres>, genres: Set<String>, sourceId: Long): List<Long> =
        titles.asSequence()
            .map { it to sharedGenreCount(it.genre, genres) }
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<TitleGenres, Int>> { it.second }
                    .thenByDescending { it.first.sourceId == sourceId }
                    .thenByDescending { it.first.rating ?: -1.0 },
            )
            .map { it.first.id }
            .toList()

    // ---- Related by person (Plex-style "click an actor / director") ----------------------------

    /** Movies a person is billed in, best-rated first. Blank query yields nothing. */
    suspend fun moviesWithActor(name: String, limit: Int = 40): List<Movie> = withContext(Dispatchers.IO) {
        val query = name.trim().ifEmpty { return@withContext emptyList() }
        moviesShown(limit, hiddenLanguages(StreamKind.MOVIE)) { movieDao.moviesWithActor(query, closedFilms(), it) }
    }

    /** Movies a person directed, best-rated first. */
    suspend fun moviesByDirector(name: String, limit: Int = 40): List<Movie> = withContext(Dispatchers.IO) {
        val query = name.trim().ifEmpty { return@withContext emptyList() }
        moviesShown(limit, hiddenLanguages(StreamKind.MOVIE)) { movieDao.moviesByDirector(query, closedFilms(), it) }
    }

    /** Series a person is billed in, best-rated first. */
    suspend fun seriesWithActor(name: String, limit: Int = 40): List<Series> = withContext(Dispatchers.IO) {
        val query = name.trim().ifEmpty { return@withContext emptyList() }
        seriesShown(limit, hiddenLanguages(StreamKind.SERIES)) { seriesDao.seriesWithActor(query, closedShows(), it) }
    }

    /**
     * Everything in the library featuring a person — the data behind the Person screen. Merges movies
     * they act in, movies they directed and series they act in, de-duplicating movies that credit the
     * same person as both actor and director. Movies (best-rated first) lead, then series.
     */
    suspend fun titlesWithPerson(name: String, perKind: Int = 40): List<PersonTitle> =
        withContext(Dispatchers.IO) {
            val movies = LinkedHashMap<Long, Movie>()
            for (m in moviesWithActor(name, perKind)) movies[m.id] = m
            for (m in moviesByDirector(name, perKind)) movies.putIfAbsent(m.id, m)

            val orderedMovies = movies.values.sortedWith(
                compareByDescending<Movie> { it.rating ?: -1.0 }.thenByDescending { it.addedMillis },
            )
            val series = seriesWithActor(name, perKind)

            buildList(orderedMovies.size + series.size) {
                orderedMovies.forEach { add(PersonTitle.MovieItem(it)) }
                series.forEach { add(PersonTitle.SeriesItem(it)) }
            }
        }

    /** "More Like This" for a series. See [moreLikeThis]. */
    suspend fun moreLikeThisSeries(series: Series, limit: Int = 20): List<Series> = withContext(Dispatchers.IO) {
        val hidden = hiddenLanguages(StreamKind.SERIES)
        val genres = splitGenres(series.genre).toSet()
        if (genres.isEmpty()) {
            return@withContext seriesShown(limit, hidden) { seriesDao.similarByCategory(series.sourceId, series.categoryId, series.id, closedShows(), it) }
        }
        val alike = shownOf(mostAlike(seriesDao.genres(series.id, closedShows()), genres, series.sourceId), limit, hidden, seriesDao::languageRowsOf)
        val shows = seriesDao.byIds(alike).associateBy { it.id }
        alike.mapNotNull(shows::get)
    }

    /**
     * Loads a movie and, if its detail fields are still bare, back-fills them from the provider's
     * `get_vod_info` and persists the merged row before returning it. Safe to call whenever a detail
     * screen opens: it runs off the main thread, only touches the network when something is missing,
     * tolerates any failure (returning the row unchanged), and — because it copies the stored row —
     * preserves the favourite flag. Non-Xtream sources are returned as-is.
     */
    suspend fun movieDetail(id: Long): Movie? = withContext(Dispatchers.IO) {
        val movie = movieDao.byId(id) ?: return@withContext null
        var result = movie
        val source = sourceDao.byId(movie.sourceId)

        // 1) Provider back-fill from get_vod_info, for a still-bare row on an Xtream source.
        if (!result.isEnriched && source?.kind == SourceKind.XTREAM) {
            val info = runCatching { api.movieInfo(source, result.streamId) }.getOrNull()
            if (info != null) {
                result = result.copy(
                    backdropUrl = result.backdropUrl ?: info.backdropUrl,
                    cast = result.cast ?: info.cast,
                    director = result.director ?: info.director,
                    genre = result.genre ?: info.genre,
                    tmdbId = result.tmdbId ?: info.tmdbId,
                    plot = result.plot ?: info.plot,
                    rating = result.rating ?: info.rating,
                    year = result.year ?: info.year,
                    durationSeconds = result.durationSeconds ?: info.durationSeconds,
                )
            }
        }

        // 2) TMDB fallback for whatever the provider still left blank — only when the user set a
        //    key, and only while a headline visual field is missing (so it stops re-fetching once
        //    filled). This is the "match Plex" back-fill for posters, backdrops, synopsis and cast.
        if (tmdb.isConfigured() && (result.backdropUrl == null || result.plot == null || result.cast == null)) {
            val meta = runCatching {
                tmdb.movieMeta(VodTitleCleaner.clean(result.name), result.year, result.tmdbId)
            }.getOrNull()
            if (meta != null) {
                result = result.copy(
                    posterUrl = result.posterUrl ?: meta.posterUrl,
                    backdropUrl = result.backdropUrl ?: meta.backdropUrl,
                    plot = result.plot ?: meta.overview,
                    cast = result.cast ?: meta.cast,
                    director = result.director ?: meta.director,
                    genre = result.genre ?: meta.genre,
                    tmdbId = result.tmdbId ?: meta.tmdbId,
                    rating = result.rating ?: meta.rating,
                    year = result.year ?: meta.year,
                )
            }
        }

        if (result != movie) movieDao.upsertAll(listOf(result))
        result
    }

    /** Loads a series and lazily back-fills its detail fields from `get_series_info`. See [movieDetail]. */
    suspend fun seriesDetail(id: Long): Series? = withContext(Dispatchers.IO) {
        val series = seriesDao.byId(id) ?: return@withContext null
        var result = series
        val source = sourceDao.byId(series.sourceId)

        // 1) Provider back-fill from get_series_info, for a still-bare row on an Xtream source.
        if (!result.isEnriched && source?.kind == SourceKind.XTREAM) {
            val info = runCatching { api.seriesInfo(source, result.seriesId) }.getOrNull()
            if (info != null) {
                result = result.copy(
                    backdropUrl = result.backdropUrl ?: info.backdropUrl,
                    cast = result.cast ?: info.cast,
                    genre = result.genre ?: info.genre,
                    tmdbId = result.tmdbId ?: info.tmdbId,
                    plot = result.plot ?: info.plot,
                    rating = result.rating ?: info.rating,
                    year = result.year ?: info.year,
                )
            }
        }

        // 2) TMDB fallback for anything still missing (see [movieDetail]); TMDB has no director for TV.
        if (tmdb.isConfigured() && (result.backdropUrl == null || result.plot == null || result.cast == null)) {
            val meta = runCatching {
                tmdb.seriesMeta(VodTitleCleaner.clean(result.name), result.year, result.tmdbId)
            }.getOrNull()
            if (meta != null) {
                result = result.copy(
                    posterUrl = result.posterUrl ?: meta.posterUrl,
                    backdropUrl = result.backdropUrl ?: meta.backdropUrl,
                    plot = result.plot ?: meta.overview,
                    cast = result.cast ?: meta.cast,
                    genre = result.genre ?: meta.genre,
                    tmdbId = result.tmdbId ?: meta.tmdbId,
                    rating = result.rating ?: meta.rating,
                    year = result.year ?: meta.year,
                )
            }
        }

        if (result != series) {
            seriesDao.upsertAll(listOf(result))
            onEpisodesStored(result.sourceId, result.seriesId)
        }
        result
    }

    /**
     * Collapses a list of movies (e.g. one category's titles) into logical films with switchable
     * quality tiers — see [collapseMovieVariants]. Pure; hand it whatever list the UI is about to
     * show. Kept here as the discoverable entry point for the VOD UI.
     */
    fun collapseVariants(movies: List<Movie>): List<MovieVariantGroup> = collapseMovieVariants(movies)

    // -- feed helpers --

    /** A movie counts as "already enriched" once any headline detail field is set, so [movieDetail]
     *  re-fetches only truly-bare rows. A movie the provider has no metadata for re-fetches each open;
     *  acceptable, and it self-limits the moment anything comes back. */
    private val Movie.isEnriched: Boolean
        get() = backdropUrl != null || cast != null || genre != null || director != null

    private val Series.isEnriched: Boolean
        get() = backdropUrl != null || cast != null || genre != null

    /** Splits a provider genre string ("Action, Thriller" / "Action|Thriller") into clean genres. */
    private fun splitGenres(raw: String?): List<String> =
        raw?.split(',', '|')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            .orEmpty()

    private fun <T> groupByGenre(
        items: List<T>,
        genreOf: (T) -> String?,
        maxGenres: Int,
        perGenre: Int,
    ): List<GenreGroup<T>> {
        val buckets = LinkedHashMap<String, MutableList<T>>()
        for (item in items) {
            for (genre in splitGenres(genreOf(item))) {
                buckets.getOrPut(genre) { mutableListOf() }.add(item)
            }
        }
        return buckets.entries
            .sortedByDescending { it.value.size }
            .take(maxGenres)
            .map { GenreGroup(it.key, it.value.take(perGenre)) }
    }

    /** How strongly a title matches a profile's genre affinity: sum of its genres' tallies. */
    private fun genreScore(genre: String?, affinity: Map<String, Int>): Int =
        splitGenres(genre).sumOf { affinity[it] ?: 0 }

    /** How many of a title's genres are in the wanted set — the More-Like-This overlap. */
    private fun sharedGenreCount(genre: String?, wanted: Set<String>): Int =
        splitGenres(genre).count { it in wanted }

    /** Extracts a movie's local id from a playback-position mediaKey ("movie:42" → 42). */
    private fun movieIdFromMediaKey(mediaKey: String): Long? {
        val parts = mediaKey.split(":", limit = 2)
        return if (parts.size == 2 && parts[0] == "movie") parts[1].toLongOrNull() else null
    }

    /**
     * Puts the star on this channel, or takes it off. Its copies in a hidden language aren't in sight, and would turn up
     * among the favourites as soon as they are the only ones with a star. So theirs goes with it.
     */
    suspend fun setChannelFavourite(id: Long, favourite: Boolean) {
        channelDao.setFavourite(id, favourite)
        if (favourite || !isMerged) return
        val languages = hiddenLanguages(StreamKind.LIVE) ?: return
        val channel = channelDao.byId(id)?.takeIf { it.groupKey.isNotEmpty() } ?: return
        channelDao.variantsInGroup(channel.groupKey).filter { it.favourite && languages.hides(it) }.forEach { channelDao.setFavourite(it.id, false) }
    }

    /** Takes the star off the favourites that are only listed as another one's double, see [doubled]. */
    suspend fun removeDoubledFavourites() {
        if (!settings.favouritesMayBeDoubled) return
        listedFavourites().doubled(settings.favouriteOrder.value).forEach { setChannelFavourite(it.id, false) }
        settings.favouritesMayBeDoubled = false
    }

    suspend fun setChannelHidden(id: Long, hidden: Boolean) = channelDao.setHidden(id, hidden)

    /**
     * [channels] with all their copies, in every category and from every provider: what a lock is put on and
     * taken off (#126). In the provider's own list too, although each copy has a row of its own there. Whoever
     * is to be kept from a channel would only have to go on to the next row.
     */
    suspend fun everyCopy(channels: Collection<Channel>): List<Channel> = withContext(Dispatchers.IO) {
        val names = channels.map { it.groupKey }.filter { it.isNotEmpty() }.distinct()
        (channels + names.chunked(500).flatMap { channelDao.everyCopy(it) }).distinctBy { it.id }
    }

    /**
     * Locks the copies of locked channels that aren't locked themselves: up to 0.17.2 a lock left some out, and
     * a provider can add one any day.
     */
    suspend fun lockEveryCopy() {
        val locked = settings.lockedChannels.value
        val channels = locked.groupBy({ it.substringBefore('|').toLongOrNull() ?: 0L }, { it.substringAfter('|') })
            .flatMap { (sourceId, streamIds) -> streamIds.chunked(500).flatMap { channelDao.byStreamIds(sourceId, it) } }
        if (channels.isEmpty()) return
        val copies = everyCopy(channels)
        // Unless one of them has been unlocked meanwhile. The next refresh sees to the rest.
        if (settings.lockedChannels.value == locked) settings.setChannelsLocked(copies, locked = true)
    }

    /**
     * Every stored live channel of every enabled live source, hidden ones included: "Hide by prefix"
     * needs the hidden ones to know what to ignore, and the whole list to know which categories a hide
     * would empty. The channels table only holds live channels.
     */
    suspend fun liveChannelsForPrefixFilter(): List<PrefixRow> =
        enabledSources().filter { it.syncLive }.flatMap { channelDao.prefixRowsForSource(it.id) }

    /**
     * Applies a confirmed [PrefixFilter.Plan] through the two switches the user already has: the per-channel
     * hidden flag and the switched-off category list. Nothing is deleted, so both can be undone from the
     * channel manager and Settings → Categories. A category goes off only if the plan emptied it.
     *
     * [saveUndo] is handed the undo record before anything changes (see [PrefixFilterUndo.planned]); if it
     * returns false nothing is changed and this returns null. Otherwise returns what was really done:
     * the channels hidden and the categories switched off, which can be fewer than the plan listed.
     */
    suspend fun applyPrefixFilter(
        plan: PrefixFilter.Plan,
        saveUndo: suspend (PrefixFilterUndo.Record) -> Boolean,
    ): PrefixFilterUndo.Record? {
        if (plan.isEmpty) return PrefixFilterUndo.Record(emptyList(), emptyList())
        val ids = plan.channels.map { it.id }
        val hiddenBefore = ids.chunked(500).flatMap { channelDao.hiddenAmong(it) }.toSet()
        val planned = PrefixFilterUndo.planned(plan, hiddenBefore, settings.offCategories.value)
        // Every channel was hidden since the review (by hand, or by another run): nothing left to do.
        if (planned.channelIds.isEmpty()) return PrefixFilterUndo.Record(emptyList(), emptyList())
        if (!saveUndo(planned)) return null
        // 500 ids a statement: the same chunk size the other bulk queries here use, well under SQLite's cap.
        channelDao.hideAll(planned.channelIds)
        // The plan judged "empty" from what was stored when the screen opened. A sync since then may have
        // brought a new channel into one of these categories; switching it off would hide that channel too,
        // without the user ever having seen it in the review. So check again, after the hide.
        val plannedKeys = planned.categoryKeys.toSet()
        val stillEmpty = plan.categories
            .filter { AppSettings.categoryKey(it.sourceId, it.id) in plannedKeys }
            .filter { channelDao.visibleCountInCategory(it.sourceId, it.id) == 0 }
            .map { AppSettings.categoryKey(it.sourceId, it.id) }
        val applied = PrefixFilterUndo.applied(planned, stillEmpty)
        settings.setCategoriesOff(applied.categoryKeys, true)
        return applied
    }

    /**
     * Reverses one [applyPrefixFilter]: shows the channels it hid and switches its categories back on.
     * Local only and quick. The caller fetches the categories afterwards ([resyncSourcesOf]), without
     * waiting: sync skipped them while they were off, and that download can take minutes.
     */
    suspend fun undoPrefixFilter(record: PrefixFilterUndo.Record) {
        channelDao.showAll(record.channelIds)
        settings.setCategoriesOff(record.categoryKeys, false)
    }

    /** Sets (or clears, on blank) a channel's manual rename. Trimmed; a blank name clears it. */
    suspend fun setChannelCustomName(id: Long, name: String?) =
        channelDao.setCustomName(id, name?.trim()?.takeIf { it.isNotBlank() })

    suspend fun setChannelSortIndex(id: Long, sortIndex: Int) = channelDao.setSortIndex(id, sortIndex)

    // --- Web channel manager: one-shot reads for the socket-thread server ------------------------
    // The manager server handles one HTTP request at a time off the UI thread and wants plain
    // lists, not Flows. These are read-only pass-throughs; every mutation still goes through the
    // suspend setters above (setChannelHidden/Favourite/CustomName/SortIndex).

    /** Enabled providers, for the manager's source selector. */
    suspend fun enabledSources(): List<Source> = sourceDao.enabled()

    /** Every live category (raw, un-folded), for the manager's category list. */
    suspend fun liveCategories(): List<Category> = categoryDao.allByKind(StreamKind.LIVE)

    /** The same with those of providers that are switched off, for the PIN locks: these outlast that. */
    suspend fun everyLiveCategory(): List<Category> = categoryDao.everyLive()

    /** Channel counts per (source, category) — the number shown next to each category. */
    suspend fun categoryChannelCounts(): List<app.opentv.data.db.CategoryChannelCount> =
        channelDao.channelCountsByCategory()

    /** One category's channels, hidden included, optionally scoped to a single source. */
    suspend fun channelsInCategoryForManager(sourceId: Long?, categoryId: String): List<Channel> =
        channelDao.channelsInCategoryIncludingHidden(sourceId, categoryId)

    suspend fun setMovieFavourite(id: Long, favourite: Boolean) =
        movieDao.setFavourite(id, favourite)

    // --- Sync helpers: read/apply curation by stable stream URL ---
    suspend fun favouriteChannelUrls(): List<String> = channelDao.favouriteUrls()
    suspend fun hiddenChannelUrls(): List<String> = channelDao.hiddenUrls()

    /**
     * Stars one channel for each of [urls]. Where several providers have it, starring them all would make
     * several favourites of one (#155). So it is one that can be seen, and none if one of those is starred.
     */
    suspend fun markChannelsFavouriteByUrl(urls: Collection<String>) {
        if (urls.isEmpty()) return
        val visible = observeVisible().first()
        for (url in urls.distinct()) {
            val copies = channelDao.allAtAddress(url)
            val channel = copies.firstOrNull(visible::lists) ?: copies.firstOrNull() ?: continue
            if (!channel.favourite) channelDao.setFavourite(channel.id, true)
        }
    }

    suspend fun markChannelHiddenByUrl(url: String) = channelDao.markHiddenByUrl(url)
    suspend fun favouriteMovieUrls(): List<String> = movieDao.favouriteUrls()
    suspend fun markMovieFavouriteByUrl(url: String) = movieDao.markFavouriteByUrl(url)
    suspend fun favouriteSeriesIds(): List<String> = seriesDao.favouriteSeriesIds()
    suspend fun markSeriesFavouriteBySeriesId(seriesId: String) =
        seriesDao.markFavouriteBySeriesId(seriesId)

    /** Series episodes are fetched lazily — panels are slow and most series are never opened. */
    suspend fun ensureEpisodes(source: Source, seriesId: String) {
        if (!source.kind.hasVod) return
        runCatching {
            when {
                source.kind.isMediaServer -> serverLibrary.syncEpisodes(source, seriesId)
                source.kind == SourceKind.STALKER -> portalLibrary.syncEpisodes(source, seriesId)
                else -> episodeDao.store(source.id, seriesId, api.episodes(source, seriesId))
            }
            onEpisodesStored(source.id, seriesId)
        }.onFailure {
            if (it is CancellationException) throw it
            Log.w(TAG, "Episode fetch failed for series $seriesId", it)
        }
    }

    /**
     * Full catalogue: live channels, then movies and series. Used by the periodic worker and by a
     * manual refresh, where there's no user staring at a spinner. The initial add takes the faster
     * [syncLive] + background [syncVod] path instead, so the guide appears without waiting for a
     * 40,000-title VOD list.
     */
    suspend fun sync(source: Source, nowUtcMillis: Long): SyncResult = withContext(Dispatchers.IO) {
        // Skip fetching a content type the user has switched off — that's the whole speed-up.
        // Live is gated here (not in syncLive) so onboarding's direct syncLive still loads channels.
        // Already-synced rows are left untouched: turning a type back on and refreshing restores it.
        val live =
            if (settings.liveEnabled.value && source.syncLive) syncLive(source, nowUtcMillis)
            else SyncResult.Success(0, 0, 0)
        // A provider that turned the login down for live TV won't take it for films either. A media
        // server's live TV is a part of its own, and films don't have to wait for it.
        if (live is SyncResult.Success || source.kind.isMediaServer) syncVod(source, nowUtcMillis, forMillis = PORTAL_PART_MILLIS)
        live
    }

    /** Live channels only — the fast path so the guide can show before VOD and the guide load. */
    suspend fun syncLive(source: Source, nowUtcMillis: Long): SyncResult = withContext(Dispatchers.IO) {
        try {
            when (source.kind) {
                SourceKind.XTREAM -> syncXtreamLive(source, nowUtcMillis)
                SourceKind.M3U -> syncM3u(source, nowUtcMillis)
                SourceKind.STALKER -> syncStalkerLive(source, nowUtcMillis)
                SourceKind.JELLYFIN, SourceKind.EMBY, SourceKind.PLEX -> syncServerLive(source, nowUtcMillis)
                SourceKind.HDHOMERUN -> syncTunerLive(source, nowUtcMillis)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Catalogue sync failed for source ${source.id}", e)
            SyncResult.Failed(e.message ?: "The catalogue could not be downloaded.", e)
        }
    }

    /**
     * Movies + series — best-effort, meant to run in the background so a huge VOD list never
     * blocks live TV. Never throws: what could not be loaded comes back in the report, so the
     * Movies and Shows screens can say so instead of claiming the provider has nothing. Null for
     * a source kind that has no VOD here (an M3U playlist, a tuner).
     *
     * A large portal's list takes minutes to read. It may take [forMillis] of them, and goes on
     * from there the next time. [progress] is told how far it is, from 0 to 1.
     */
    suspend fun syncVod(
        source: Source,
        nowUtcMillis: Long,
        forMillis: Long = Long.MAX_VALUE,
        progress: (Float) -> Unit = {},
    ): VodSyncReport? = withContext(Dispatchers.IO) {
        if (!source.kind.hasVod) return@withContext null
        try {
            when {
                source.kind.isMediaServer -> serverLibrary.syncTitles(source)
                source.kind == SourceKind.STALKER -> portalLibrary.syncTitles(source, forMillis, progress)
                else -> syncXtreamVod(source, nowUtcMillis)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "VOD sync failed for source ${source.id}", t)
            val failure = describeVodFailure(t)
            VodSyncReport(failure, failure)
        }
    }

    private suspend fun syncXtreamLive(source: Source, nowUtcMillis: Long): SyncResult {
        // Authenticate first so a wrong password produces a clear message rather than
        // four separate confusing failures further down.
        val account = api.authenticate(source)

        // The panel's own timezone is the only place the provider's clock is written down,
        // and a catch-up URL has to name the start time on that clock. Keep it: without it
        // the app guesses from the device's zone, which is wrong for half the world.
        //
        // Only filled in when the source has none — a zone the user typed by hand wins,
        // because they typed it for a reason.
        if (source.timezone.isNullOrBlank()) {
            account.timezone
                ?.takeIf { it.isNotBlank() }
                ?.let { sourceDao.setTimezone(source.id, it) }
        }

        val liveCategories = api.liveCategories(source)
        val channels = api.liveStreams(source)
        if (channels.isEmpty()) {
            return SyncResult.Failed(
                "The server returned no channels. The account may have no package assigned.",
                null,
            )
        }

        return SyncResult.Success(storeLive(source, liveCategories, channels, nowUtcMillis), 0, 0)
    }

    /**
     * Stalker/Ministra live sync. Mirrors [syncXtreamLive] but the channels it stores carry a
     * [Channel.cmd] instead of a directly-playable URL — [resolvePlaybackUrl] mints the real URL at
     * play time. The handshake happens inside [StalkerApi] on first call; a bad MAC or URL throws
     * here with a clear message, caught by [syncLive].
     */
    private suspend fun syncStalkerLive(source: Source, nowUtcMillis: Long): SyncResult {
        val liveCategories = stalkerApi.liveCategories(source)
        val channels = stalkerApi.liveChannels(source)
        // Stored up to 0.15.8. Never anything in it.
        categoryDao.delete(source.id, StreamKind.LIVE, StalkerApi.EVERYTHING)
        if (channels.isEmpty()) {
            return SyncResult.Failed(
                "The portal returned no channels. The MAC may not be authorised, or its package is empty.",
                null,
            )
        }
        return SyncResult.Success(storeLive(source, liveCategories, channels, nowUtcMillis), 0, 0)
    }

    /**
     * The channels of a media server with a tuner set up, in a category named after the server. Most
     * servers have none, which is nothing out of the ordinary. When there are none any more, the
     * ones stored here go: it is the user's own server, so it isn't a list that was cut short.
     */
    private suspend fun syncServerLive(source: Source, nowUtcMillis: Long): SyncResult {
        val channels = mediaServers.ask(source) { liveChannels(it) }
        if (channels.isEmpty()) {
            channelDao.deleteForSource(source.id)
            categoryDao.deleteAllBut(source.id, StreamKind.LIVE, emptyList())
            sourceDao.markCatalogSynced(source.id, nowUtcMillis)
            return SyncResult.Success(0, 0, 0)
        }
        return SyncResult.Success(storeOwn(source, channels, nowUtcMillis), 0, 0)
    }

    /** What an HDHomeRun tuner receives. */
    private suspend fun syncTunerLive(source: Source, nowUtcMillis: Long): SyncResult {
        val channels = try {
            tuners.channels(source)
        } catch (e: IOException) {
            // The router may have given it another address since.
            tunerElsewhere(source)
                ?: return SyncResult.Failed("${source.name} didn't answer. Check that the tuner is on, and that this device is on the same network.", e)
        } catch (e: HdHomeRunApi.HdHomeRunException) {
            // And something else may have been given the old one.
            tunerElsewhere(source) ?: throw e
        }
        if (channels.isEmpty()) {
            return SyncResult.Failed("${source.name} has no channels yet. Open ${source.url} in a browser and let it scan for them.", null)
        }
        return SyncResult.Success(storeOwn(source, channels, nowUtcMillis), 0, 0)
    }

    /** The channels of a tuner that isn't where it was, or null when it's nowhere else either. */
    private suspend fun tunerElsewhere(source: Source): List<Channel>? {
        val found = tuners.findAgain(source)?.url?.takeIf { it != source.url } ?: return null
        moveTuner(source, found)
        return tuners.channels(source.copy(url = found))
    }

    private suspend fun moveTuner(source: Source, url: String) {
        sourceDao.setConnection(source.id, url, source.authToken)
        // The channels themselves are about to be stored afresh. What was booked is not.
        val from = source.url.toHttpUrlOrNull()?.host ?: return
        val to = url.toHttpUrlOrNull()?.host ?: return
        if (from != to) recordingDao.moveAddresses(source.id, "http://$from:", "http://$to:")
    }

    /** Stores the channels of a server or a tuner of the user's own, all in the one category named after it. */
    private suspend fun storeOwn(source: Source, channels: List<Channel>, nowUtcMillis: Long): Int {
        val category = Category(id = OWN_CHANNELS, sourceId = source.id, name = source.name, kind = StreamKind.LIVE)
        return storeLive(source, listOf(category), channels.map { it.copy(categoryId = category.id) }, nowUtcMillis)
    }

    /**
     * Stores a provider's live channels and returns how many were kept, those in switched-off
     * categories aside. The categories stay complete, so one that is switched off is still listed to
     * switch back on.
     */
    private suspend fun storeLive(source: Source, categories: List<Category>, channels: List<Channel>, nowUtcMillis: Long): Int {
        categoryDao.upsertAll(categories)
        applyPendingLiveHides()
        val categoryNames = categories.associate { it.id to it.name }
        val (stored, skipped) = channels.splitOffCategories(source.id)
        val rows = normalized(stored, categoryNames)
        channelDao.replaceCatalogue(source.id, rows, nowUtcMillis, skipped)
        settings.namesStored(StreamKind.LIVE)
        lockEveryCopy()
        sourceDao.markCatalogSynced(source.id, nowUtcMillis)
        return stored.size
    }

    /**
     * The URL to actually feed the player for [channel]. Xtream/M3U channels already carry a playable
     * [Channel.streamUrl]; a Stalker channel's real URL is short-lived, so it's minted now via
     * create_link from the channel's [Channel.cmd]. A media server has to open the channel first,
     * which takes one of its tuners.
     *
     * When either can't, this throws, with a message that says why: the stored address plays nothing.
     */
    suspend fun resolvePlaybackUrl(channel: Channel, source: Source?): String {
        if (source?.kind?.isMediaServer == true) return mediaServers.openLive(source, channel)
        if (source?.kind == SourceKind.STALKER) return stalkerApi.createLink(source, channel.cmd.orEmpty())
        return if (source == null) channel.streamUrl else api.servers.at(source, channel.streamUrl)
    }

    /** The server of [source] that is asked at present. Most have only the one. */
    fun serverInUse(source: Source): String = api.servers.inUse(source).url

    /** [channel] for the player, for one viewing, if its address has to be asked for; null if the stored one plays. */
    fun served(channel: Channel, source: Source?): ServedStream? = when {
        source == null -> null
        source.kind.isMediaServer -> mediaServers.stream(source, channel)
        source.kind == SourceKind.STALKER -> object : ServedStream {
            // A portal's links stop working after a while, and many after a single use.
            override val singleUse get() = true

            override suspend fun open(converted: Boolean, afresh: Boolean): ServedStream.Opened? =
                if (converted) null else ServedStream.Opened(resolvePlaybackUrl(channel, source))
        }
        source.otherUrls != null -> FromAnyServer(source, channel.streamUrl)
        else -> null
    }

    /**
     * The film, episode or programme from the archive that is stored under [address], for the player and one viewing, if
     * that isn't simply where it is: a portal has to be asked for it, or its provider has several servers. Null if it is.
     */
    suspend fun served(address: String): ServedStream? {
        PortalTitle.of(address)?.let { title -> return sourceDao.byId(title.sourceId)?.let { portalLibrary.stream(it, title) } }
        val source = sourceDao.withOtherServers().firstOrNull { api.addressPrefixes(it).any(address::startsWith) }
        return source?.let { FromAnyServer(it, address) }
    }

    /** What is stored under [address], of a provider with several servers: from the one in use, and once that is gone from another. */
    private inner class FromAnyServer(
        private val source: Source,
        private val address: String,
        /** With nobody there to notice that nothing comes, the server is made sure of beforehand. */
        private val unwatched: Boolean = false,
    ) : ServedStream {
        /** The server it was last given for. */
        private var given: String? = null

        override val elsewhere get() = true

        override suspend fun open(converted: Boolean, afresh: Boolean): ServedStream.Opened? {
            if (converted) return null
            if (afresh || unwatched && given == null) api.servers.goOn(source, given ?: serverInUse(source))
            given = serverInUse(source)
            return ServedStream.Opened(api.servers.at(source, address))
        }

        override suspend fun moved(): Boolean = given?.let { api.servers.goOn(source, it) } == true

        override fun anew(): ServedStream = FromAnyServer(source, address, unwatched)
    }

    /**
     * An address that plays the film or episode stored under [address], for something that can't ask
     * for one itself. It is only good for a while.
     */
    suspend fun playable(address: String): String = served(address)?.open(converted = false, afresh = true)?.url ?: address

    /**
     * The same for a [recording]. The channel is found by the address stored with it: the id there
     * is of the channel the viewer picked, and a clash may have moved the recording to another
     * provider's copy of that.
     */
    suspend fun served(recording: Recording): ServedStream? {
        val source = sourceDao.byId(recording.sourceId) ?: return null
        if (source.otherUrls != null) return FromAnyServer(source, recording.streamUrl, unwatched = true)
        if (!source.kind.isMediaServer && source.kind != SourceKind.STALKER) return null
        val channel = channelDao.byAddress(source.id, recording.streamUrl)
            ?: throw IOException("${source.name} doesn't have this channel any more.")
        return served(channel, source)
    }

    /**
     * Movies and series for one Xtream source. Returns what could not be loaded, so the Movies
     * and Shows screens can tell "the provider has none" apart from "the provider would not say".
     */
    private suspend fun syncXtreamVod(source: Source, nowUtcMillis: Long): VodSyncReport {
        // VOD is optional: plenty of accounts have live TV only, and a 404 on get_vod_streams
        // must not cost the user their channel list. Movies and series are gated independently so
        // a user who only turned off, say, Series still gets their movie library refreshed.
        val moviesOn = settings.moviesEnabled.value && source.syncMovies
        val seriesOn = settings.seriesEnabled.value && source.syncSeries
        if (!moviesOn && !seriesOn) return VodSyncReport(null, null)

        // Categories are best-effort: without them titles still list, just ungrouped — and the
        // per-category fallback below simply has nothing to fall back on.
        val movieCategories =
            if (moviesOn) runCatching { api.movieCategories(source) }
                .onFailure { Log.w(TAG, "Movie categories failed for source ${source.id}", it) }
                .getOrDefault(emptyList())
            else emptyList()
        if (movieCategories.isNotEmpty()) categoryDao.upsertAll(movieCategories)
        val moviesFailure = if (!moviesOn) null else storeTitles(
            categories = movieCategories,
            ask = { categoryId, onPart -> api.movies(source, categoryId, onPart) },
            idOf = { it.streamId },
            filedUnder = { film, categoryId -> if (film.categoryId == null) film.copy(categoryId = categoryId) else film },
            store = {
                movieDao.store(source.id, it)
                settings.namesStored(StreamKind.MOVIE)
            },
            label = "movies for source ${source.id}",
        )
        moviesFailure?.let { Log.w(TAG, "Movies failed for source ${source.id}: $it") }

        val seriesCategories =
            if (seriesOn) runCatching { api.seriesCategories(source) }
                .onFailure { Log.w(TAG, "Series categories failed for source ${source.id}", it) }
                .getOrDefault(emptyList())
            else emptyList()
        if (seriesCategories.isNotEmpty()) categoryDao.upsertAll(seriesCategories)
        val seriesFailure = if (!seriesOn) null else storeTitles(
            categories = seriesCategories,
            ask = { categoryId, onPart -> api.series(source, categoryId, onPart) },
            idOf = { it.seriesId },
            filedUnder = { show, categoryId -> if (show.categoryId == null) show.copy(categoryId = categoryId) else show },
            store = {
                seriesDao.store(source.id, it)
                settings.namesStored(StreamKind.SERIES)
            },
            label = "series for source ${source.id}",
        )
        seriesFailure?.let { Log.w(TAG, "Series failed for source ${source.id}: $it") }
        return VodSyncReport(moviesFailure, seriesFailure)
    }

    /**
     * Fetches a list of films or series, see [fetchVodList], and stores it part by part as it comes in, so
     * that only the ids are ever in memory all at once. Nothing is lost if it breaks off in between: the
     * titles that are stored already stay, new and old. Returns what went wrong, if anything did.
     */
    private suspend fun <T> storeTitles(
        categories: List<Category>,
        ask: suspend (categoryId: String?, onPart: suspend (List<T>) -> Unit) -> Unit,
        idOf: (T) -> String,
        filedUnder: (T, categoryId: String) -> T,
        store: suspend (List<T>) -> Unit,
        label: String,
    ): VodFailure? {
        // A title that is listed twice counts the way it was listed first. Two categories may be read at once.
        val seen = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
        suspend fun load(categoryId: String?): List<String> {
            val ids = ArrayList<String>()
            ask(categoryId) { part ->
                part.mapTo(ids, idOf)
                val new = part.filter { seen.add(idOf(it)) }
                store(if (categoryId == null) new else new.map { filedUnder(it, categoryId) })
            }
            return ids
        }
        return fetchVodList(
            categoryIds = categories.map { it.id },
            full = { load(null) },
            perCategory = { load(it) },
            idOf = { it },
            label = label,
        ).failure
    }

    private suspend fun syncM3u(source: Source, nowUtcMillis: Long): SyncResult {
        // A local playlist never goes near OkHttp: its URL has no host to connect to, and
        // Request.Builder().url() rejects anything that is not http(s) outright.
        val parsed = if (SourceRepository.isChosen(source.url)) {
            val file = runCatching { openChosen(source.url) }.getOrElse {
                return SyncResult.Failed(SourceRepository.GONE.format(SourceRepository.fileName(source.url)), null)
            }
            file.use { M3uParser.parse(it, source.id) }
        } else if (SourceRepository.isLocal(source.url)) {
            val file = SourceRepository.localFile(source.url)
                ?: return SyncResult.Failed("That is not a file this app can open. Edit this provider and choose the file again.", null)
            when {
                !file.exists() -> return SyncResult.Failed("No playlist file at ${file.path}.", null)
                !file.isFile -> return SyncResult.Failed("${file.path} is a folder.", null)
                !file.canRead() -> return SyncResult.Failed(
                    "${file.path} cannot be read. A file under Android/data/app.opentv/files " +
                        "needs no permission; elsewhere on shared storage it does.",
                    null,
                )
            }
            file.inputStream().use { M3uParser.parse(it, source.id) }
        } else {
            val request = Request.Builder()
                .url(AddressLogin.parse(source.url))
                .header("User-Agent", source.userAgent)
                .build()

            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return SyncResult.Failed(AddressLogin.describeRefusal("Playlist", response), null)
                }
                val stream = response.body?.byteStream()
                    ?: return SyncResult.Failed("The playlist was empty.", null)
                M3uParser.parse(stream, source.id)
            }
        }

        if (parsed.channels.isEmpty()) {
            return SyncResult.Failed(
                "No channels found in that playlist. Check the URL points at an M3U file.",
                null,
            )
        }

        val stored = storePlaylist(source, parsed.channels, parsed.declaredEpgUrl, nowUtcMillis)
        return SyncResult.Success(stored, 0, 0)
    }

    /**
     * Stores a playlist's channels kept in a backup, as if the playlist had just been downloaded: for a
     * restored playlist whose own address can't be reached on this device (#129). A later refresh that
     * does reach it replaces them as usual; one that doesn't leaves them alone.
     */
    suspend fun storePlaylistCopy(source: Source, channels: List<Channel>, nowUtcMillis: Long) =
        withContext(Dispatchers.IO) {
            if (channels.isNotEmpty()) storePlaylist(source, channels, null, nowUtcMillis)
        }

    /** Stores a playlist's channels and returns how many were kept (switched-off categories aside). */
    private suspend fun storePlaylist(source: Source, channels: List<Channel>, declaredEpgUrl: String?, nowUtcMillis: Long): Int {
        // Synthesise categories from group-title so the UI has something to group by.
        val categories = channels
            .mapNotNull { it.categoryId }
            .distinct()
            .sorted()
            .mapIndexed { index, name ->
                Category(
                    id = name,
                    sourceId = source.id,
                    name = name,
                    kind = StreamKind.LIVE,
                    sortIndex = index,
                )
            }

        // If the playlist declared its own guide URL and the user did not set one, adopt it.
        if (source.epgUrl.isNullOrBlank() && !declaredEpgUrl.isNullOrBlank()) {
            sourceDao.update(source.copy(epgUrl = declaredEpgUrl))
        }
        return storeLive(source, categories, channels, nowUtcMillis)
    }

    /**
     * Splits a downloaded channel list into the channels to store and the stream ids of those left out
     * because their category is switched off on [sourceId]. The left-out ones skip the normalise-and-store
     * step; their stream ids tell the cleanup which stored rows the provider still offers, so those keep
     * their favourites and renames while anything the provider dropped is removed.
     */
    private fun List<Channel>.splitOffCategories(sourceId: Long): Pair<List<Channel>, Map<String, String?>> {
        val off = settings.offCategories.value
        if (off.isEmpty()) return this to emptyMap()
        val (skipped, kept) = partition { AppSettings.categoryKey(sourceId, it.categoryId) in off }
        return kept to skipped.associate { it.streamId to it.categoryId }
    }

    /**
     * Applies Live TV hides that arrived as group keys (a sync bundle, the old hidden list) to the
     * categories now stored. Runs once categories are saved and before channels are split, so a hide
     * received before the first sync takes effect on that sync whichever path started it.
     */
    internal suspend fun applyPendingLiveHides() {
        if (settings.userHiddenLiveCategories.value.isEmpty()) return
        migrateLiveHiddenCategories(settings, liveCategories())
    }

    /**
     * Re-syncs the sources behind [keys], the categories just switched back on. Sync skipped them while
     * they were off, so their channels aren't stored yet and would show nothing until the next refresh.
     */
    suspend fun resyncSourcesOf(keys: Collection<String>) {
        val sourceIds = keys.mapNotNull { it.substringBefore('|').toLongOrNull() }.toSet()
        // Run in the repository's own scope, not the caller's: the screen that switched the category on
        // can be left before the download ends, and cancelling it would lose the batch and any ids other
        // callers queued behind it.
        resyncScope.launch { liveResyncs.submit(sourceIds) }.join()
    }

    private val resyncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Switching categories on one after another must not start a full live download per switch. */
    private val liveResyncs = CoalescingRunner<Long> { sourceIds ->
        val now = System.currentTimeMillis()
        enabledSources()
            .filter { it.id in sourceIds && settings.liveEnabled.value && it.syncLive }
            .forEach { syncLive(it, now) }
        // The new rows have no guide match yet. Match them against the guide already cached, so their
        // programmes show without waiting for the next guide sync.
        runCatching { onLiveResynced() }
    }

    /**
     * Stamps every channel with its normalised identity before it is stored.
     *
     * This one pass powers both headline features: [Channel.groupKey] folds quality
     * variants of a channel into a single row and is the join key for EPG matching, and
     * [Channel.displayName] is the cleaned name the UI shows instead of `UK| BBC ONE FHD`.
     *
     * Radio stations the provider did not mark itself are marked here, by the name of their category.
     */
    private fun normalized(
        channels: List<Channel>,
        categoryNames: Map<String, String>,
    ): List<Channel> {
        // The category of the user's own server or tuner is called whatever they call that.
        val radioCategories = categoryNames.filter { (id, name) -> id != OWN_CHANNELS && RadioMarks.isRadioCategory(name) }.keys
        val categoryQuality = HashMap<String, ChannelNameNormalizer.Normalized>()
        val stamped = channels.map { channel ->
            val n = ChannelNameNormalizer.normalize(channel.name)
            var rank = n.qualityRank
            var label = n.qualityLabel
            if (label.isEmpty() || rank == 0) {
                // Some providers put the quality in the CATEGORY, not the channel:
                // 'UK| GENERAL HD/RAW' and 'UK| GENERAL hevc' holding identically named
                // channels. Without this, the player's switch is four buttons all
                // reading 'Standard' — grouped correctly, labelled uselessly.
                val categoryName = channel.categoryId?.let { categoryNames[it] }
                if (categoryName != null) {
                    val c = categoryQuality.getOrPut(categoryName) { ChannelNameNormalizer.normalize(categoryName) }
                    if (label.isEmpty()) label = c.qualityLabel
                    if (rank == 0) rank = c.qualityRank
                }
            }
            val radio = channel.radio || channel.categoryId in radioCategories
            channel.copy(
                displayName = n.baseName,
                groupKey = if (radio) RadioMarks.groupKey(n) else n.groupKey,
                qualityRank = rank,
                qualityLabel = label,
                // Providers ship decorative separator rows ('#### UK GENERAL ####') as
                // channels. They are headings, not channels — hide them on import.
                hidden = channel.hidden || ChannelNameNormalizer.isSeparatorRow(channel.name),
                radio = radio,
            )
        }

        return stamped
    }

    /**
     * Re-cleans every stored channel with the current normaliser, no network needed.
     *
     * displayName, groupKey, quality and separator-hiding are computed at import time, so a
     * change to the normaliser (a new superscript char, a new junk pattern) does not reach
     * channels already in the database until the next full catalogue sync — which can be
     * hours away. This runs the same pass over existing rows locally, so a code fix shows up
     * on the next launch instead of the next sync. Bump [NORMALIZER_VERSION] to trigger it.
     */
    suspend fun renormalizeAll(): Int = withContext(Dispatchers.IO) {
        // A TV tuner's stations keep the names they have on the TV.
        val existing = channelDao.allForMatching().filterNot { it.isAntenna }
        if (existing.isEmpty()) return@withContext 0

        val bySource = existing.groupBy { it.sourceId }
        var changed = 0
        for ((sourceId, channels) in bySource) {
            val names = categoryDao.liveNamesFor(sourceId).associate { it.id to it.name }
            val renamed = normalized(channels, names)
            // Only write rows that actually changed, to keep the write small.
            val diff = renamed.filterIndexed { i, c ->
                val old = channels[i]
                c.displayName != old.displayName || c.groupKey != old.groupKey ||
                    c.qualityLabel != old.qualityLabel || c.qualityRank != old.qualityRank ||
                    c.hidden != old.hidden || c.radio != old.radio
            }
            if (diff.isNotEmpty()) {
                diff.chunked(500).forEach { channelDao.upsertAll(it) }
                changed += diff.size
            }
        }
        Log.i(TAG, "Re-normalised $changed channels with the current normaliser")
        changed
    }

    /**
     * The switchable quality variants of a channel, best first, ONE per distinct quality.
     *
     * A provider often lists the same stream in several categories — PRIME American Crimes
     * shows up twice, both RAW. Those are not "qualities"; offering a switch between two
     * identical (and sometimes one dead) feeds is worse than useless. So variants are
     * de-duplicated by their quality signature: only genuinely different qualities survive,
     * and a channel that is really single-quality gets no switch at all.
     */
    suspend fun variants(channel: Channel): List<Channel> {
        if (settings.playlistMode.value == AppSettings.PlaylistMode.ORIGINAL) return listOf(channel)
        if (channel.groupKey.isEmpty()) return listOf(channel)
        return distinctByQuality(copiesOf(channel)).ifEmpty { listOf(channel) }
    }

    /**
     * Every copy of this channel, best first, but for those in a hidden language: a channel is one line in the guide
     * whatever countries its copies are for. Somebody who watches one in such a language all the same gets them all.
     */
    private suspend fun copiesOf(channel: Channel): List<Channel> {
        val all = channelDao.variantsInGroup(channel.groupKey)
        val languages = hiddenLanguages(StreamKind.LIVE)?.takeUnless { it.hides(channel) } ?: return all
        return all.filterNot(languages::hides)
    }

    /** The same for films: [found] without those in a hidden language, unless [film] itself is in one. */
    suspend fun copiesFor(film: Movie, found: List<Movie>): List<Movie> {
        val languages = hiddenLanguages(StreamKind.MOVIE)?.takeUnless { it.hides(film) } ?: return found
        return found.filterNot(languages::hides)
    }

    /**
     * The record menu's "record from which provider" options: one channel per source that carries
     * this logical channel, each that source's best-quality copy, the current source first. With two
     * providers this lets a recording run on one account while the user keeps watching on the other —
     * the only real way around a provider's single-connection limit (which even TiviMate can't dodge).
     */
    suspend fun recordSourceOptions(channel: Channel): List<Channel> = withContext(Dispatchers.IO) {
        if (channel.groupKey.isEmpty()) return@withContext listOf(channel)
        copiesOf(channel)
            .groupBy { it.sourceId }
            .map { (_, chans) -> chans.maxByOrNull { it.qualityRank } ?: chans.first() }
            .sortedByDescending { it.sourceId == channel.sourceId }
    }

    /**
     * Switches an Xtream source's live-stream container (HLS ↔ MPEG-TS) and rewrites its live
     * channels' playback URLs in place, so the change takes effect immediately without a re-sync.
     *
     * Xtream only: an M3U source's channel URLs come straight from its playlist and must not be
     * rebuilt from credentials. The `channels` table is live-only (movies and series have their own
     * tables), so every row here is a live channel whose URL derives from [XtreamApi.liveStreamUrl].
     */
    /** Switches a provider off or on. Off keeps everything on disk; it just drops out of every list. */
    suspend fun setSourceEnabled(sourceId: Long, enabled: Boolean) = withContext(Dispatchers.IO) {
        sourceDao.setEnabled(sourceId, enabled)
    }

    /** Which of a provider's catalogues to load and show (see [Source.syncLive]). */
    suspend fun setSourceContent(sourceId: Long, live: Boolean, movies: Boolean, series: Boolean) =
        withContext(Dispatchers.IO) {
            sourceDao.setContent(sourceId, live, movies, series)
            // A type just switched on should load on the next Movies/Shows open, not in 12 hours.
            settings.setVodSyncedAtMillis(sourceId, 0L)
        }

    suspend fun setLiveFormat(sourceId: Long, format: LiveStreamFormat) = withContext(Dispatchers.IO) {
        val source = sourceDao.byId(sourceId) ?: return@withContext
        if (source.kind != SourceKind.XTREAM || source.liveFormat == format) return@withContext
        val updated = source.copy(liveFormat = format)
        sourceDao.update(updated)
        // Rebuild each live channel's URL for the new container.
        channelDao.forSource(sourceId).forEach { channel ->
            val newUrl = api.liveStreamUrl(updated, channel.streamId)
            if (newUrl != channel.streamUrl) channelDao.updateStreamUrl(channel.id, newUrl)
        }
    }

    /**
     * To be called after a provider's details were changed. An Xtream provider's login is part of
     * every address stored for it, so a new password, or the provider's new domain, has to go in
     * there as well: until it does, no film or booked recording works.
     */
    suspend fun sourceEdited(before: Source, after: Source) = withContext(Dispatchers.IO) {
        if (before.kind.isMediaServer && after.kind.isMediaServer) {
            mediaServers.signedInAgain(before, after)
            // Somebody else's libraries can hold other films.
            if (before.serverUserId != after.serverUserId) settings.setVodSyncedAtMillis(after.id, 0L)
            return@withContext
        }
        if (before.kind == SourceKind.HDHOMERUN && before.url != after.url) return@withContext moveTuner(before, after.url)
        if (before.kind == SourceKind.STALKER && (before.url != after.url || before.macAddress != after.macAddress)) {
            // Another portal, or another subscription there: how far the old one was read says nothing about it.
            portalLibrary.forget(after.id)
            settings.setVodSyncedAtMillis(after.id, 0L)
            return@withContext
        }
        if (before.kind != SourceKind.XTREAM || after.kind != SourceKind.XTREAM) return@withContext
        val moves = api.addressPrefixes(before).zip(api.addressPrefixes(after)).filter { (from, to) -> from != to }
        if (moves.isEmpty()) return@withContext
        for ((from, to) in moves) {
            channelDao.moveAddresses(after.id, from, to)
            movieDao.moveAddresses(after.id, from, to)
            episodeDao.moveAddresses(after.id, from, to)
            recordingDao.moveAddresses(after.id, from, to)
        }
        // Another login can have other films behind it, so look again when Movies is next opened.
        settings.setVodSyncedAtMillis(after.id, 0L)
    }

    suspend fun deleteSource(sourceId: Long) = withContext(Dispatchers.IO) {
        sourceDao.byId(sourceId)?.let {
            if (it.kind.isMediaServer) serverLibrary.forget(it)
            if (it.kind == SourceKind.STALKER) portalLibrary.forget(sourceId)
        }
        channelDao.deleteForSource(sourceId)
        categoryDao.deleteForSource(sourceId)
        movieDao.deleteForSource(sourceId)
        seriesDao.deleteForSource(sourceId)
        episodeDao.deleteForSource(sourceId)
        sourceDao.delete(sourceId)
        api.servers.forget(sourceId)
        onSourceDeleted(sourceId)
    }

    companion object {
        private const val TAG = "CatalogRepository"

        /** How much of a refresh of everything a portal's list of films may take up: the guide is waiting. */
        private const val PORTAL_PART_MILLIS = 90_000L

        /** The one category for all the channels of a media server or a tuner. */
        private const val OWN_CHANNELS = "live"

        /** Most search results shown per kind. */
        private const val SEARCH_LIMIT = 200

        /** Rows the language census reads at a time: a page of names, not the whole table, is in memory. */
        private const val CENSUS_PAGE = 5000

        /** How many titles are read to find a few that aren't in a hidden language. */
        private const val CHOICE = 500

        /** How long a table has to be left alone before it is worth going through again. */
        private const val SETTLED_MILLIS = 2_000L

        /** Rows fetched for the accent-blind check to pick [SEARCH_LIMIT] from. */
        private const val SEARCH_LOOSE_LIMIT = 2_000

        /**
         * Bump this whenever the normaliser changes in a way that should re-process
         * already-imported channels. The app compares it against a stored value on launch
         * and runs [renormalizeAll] once when it moves.
         *
         * 3: `XXX|` is no longer stripped as a country code, so adult rows need their stored
         * group key rebuilt or they keep folding into the mainstream channel until a full sync.
         * 4: divider rows use the one rule shared with guide matching, which also knows banners
         * made of other decoration (`★★★ UK ★★★`) and rows of decoration alone.
         * 5: channels in a radio category are marked as stations.
         * 6: names in other alphabets have a key of their own, and keep their vowel signs.
         */
        const val NORMALIZER_VERSION = 6
    }
}
