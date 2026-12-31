/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo.portal

import android.util.Log
import app.opentv.core.AppSettings
import app.opentv.data.db.CategoryDao
import app.opentv.data.db.EpisodeDao
import app.opentv.data.db.MovieDao
import app.opentv.data.db.SeriesDao
import app.opentv.data.db.StoredId
import app.opentv.data.db.notAmong
import app.opentv.data.model.Category
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.PortalPage
import app.opentv.data.remote.PortalShelf
import app.opentv.data.remote.PortalTitle
import app.opentv.data.remote.StalkerApi
import app.opentv.data.remote.server.ServerSubtitle
import app.opentv.data.repo.VodFailure
import app.opentv.data.repo.VodSyncReport
import app.opentv.data.repo.describeVodFailure
import app.opentv.pairing.SubtitleUploadServer
import app.opentv.player.ServedStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps this device's copy of the films and shows on a Stalker portal.
 *
 * A portal only gives its list out ten or so titles at a time, and a large one has tens of thousands.
 * Reading it all takes minutes, so what has been read is kept as it comes, the newest first, and a
 * reading that was interrupted goes on where it stopped. After that only what has been added is read,
 * until it is time to go through everything again for what was changed or taken away.
 */
class PortalLibrary(
    private val api: StalkerApi,
    private val notes: PortalNotes,
    private val categories: CategoryDao,
    private val movies: MovieDao,
    private val series: SeriesDao,
    private val episodes: EpisodeDao,
    private val settings: AppSettings,
    private val clock: () -> Long = System::currentTimeMillis,
    private val gapMillis: Long = GAP_MILLIS,
    private val againMillis: Long = AGAIN_MILLIS,
) {
    private val busy = ConcurrentHashMap<Long, Mutex>()

    /**
     * Brings the films and shows up to date. What couldn't be loaded is in the report, as it is for
     * any provider.
     *
     * @param forMillis how long it may take. What isn't read by then is read the next time.
     * @param progress is told what part of the list has been read, from 0 to 1.
     */
    suspend fun syncTitles(source: Source, forMillis: Long = Long.MAX_VALUE, progress: (Float) -> Unit = {}): VodSyncReport =
        withContext(Dispatchers.IO) {
            val films = settings.moviesEnabled.value && source.syncMovies
            val shows = settings.seriesEnabled.value && source.syncSeries
            if (!films && !shows) return@withContext VodSyncReport(null, null)
            busy.getOrPut(source.id) { Mutex() }.withLock {
                val watch = Stopwatch(forMillis)
                var ofShows: List<Category>? = null
                val showsFailure = if (shows) failureOf(source) { null.also { ofShows = categoriesOfShows(source) } } else null
                val apart = ofShows
                val filmsFailure = when {
                    films || (apart == null && showsFailure == null) -> failureOf(source) {
                        val names = categoriesOfFilms(source)
                        val mixed = shows && apart == null && showsFailure == null
                        names?.let { Reader(source, PortalShelf.FILMS, films, mixed, it, watch, progress).read() }
                    }
                    else -> null
                }
                val apartFailure = apart?.let { names ->
                    failureOf(source) { Reader(source, PortalShelf.SHOWS, films = false, shows = true, names, watch, progress).read() }
                }
                VodSyncReport(
                    movies = filmsFailure.takeIf { films },
                    series = if (shows) showsFailure ?: if (apart != null) apartFailure else filmsFailure else null,
                )
            }
        }

    /** The categories of the shows' own list, or null if the portal has its shows among the films. */
    private suspend fun categoriesOfShows(source: Source): List<Category>? {
        val note = notes.of(source.id)
        if (note.showsApart == false && clock() - note.films.doneAt in 0 until EVERYTHING_AGAIN_MILLIS) return null
        val found = api.titleCategories(source, PortalShelf.SHOWS)
        if (found == null && note.showsApart == true) throw StalkerApi.StalkerException(NO_LIST)
        notes.change(source.id) { it.copy(showsApart = found != null) }
        return found
    }

    /** The categories of the films' list, or null if the portal has none, as those with only channels do. */
    private suspend fun categoriesOfFilms(source: Source): List<Category>? {
        val found = api.titleCategories(source, PortalShelf.FILMS)
        if (found == null) {
            if (notes.of(source.id).films.let { it.films || it.shows }) throw StalkerApi.StalkerException(NO_LIST)
            notes.change(source.id) { it.copy(films = PortalNotes.Reading(next = 0, doneAt = clock())) }
        }
        return found
    }

    /** Fetches one show's episodes. Throws what goes wrong. */
    suspend fun syncEpisodes(source: Source, seriesId: String) = withContext(Dispatchers.IO) {
        val show = series.byProviderId(source.id, seriesId) ?: return@withContext
        val shelves = when (notes.of(source.id).showsApart) {
            true -> listOf(PortalShelf.SHOWS)
            false -> listOf(PortalShelf.FILMS)
            null -> listOf(PortalShelf.FILMS, PortalShelf.SHOWS)
        }
        episodes.store(source.id, seriesId, api.episodes(source, show, shelves))
    }

    /** [title] for the player or a television. The portal makes an address for it when it is about to play. */
    fun stream(source: Source, title: PortalTitle): ServedStream = object : ServedStream {
        override suspend fun open(converted: Boolean, afresh: Boolean): ServedStream.Opened? {
            if (converted) return null
            val link = api.titleLink(source, title)
            return ServedStream.Opened(
                link.url,
                link.subtitles.mapNotNull { file ->
                    val name = file.url.substringBefore('?').substringAfterLast('/')
                    SubtitleUploadServer.subtitleMimeTypeForName(name)?.let { ServerSubtitle(file.url, it, file.language, label = null) }
                },
            )
        }
    }

    /**
     * Whether there is more to read than what is new: the last reading was cut short, or there hasn't
     * been one. (Up to 0.15.8 no portal was asked for films, and yet each was marked as read.)
     */
    fun isUnfinished(sourceId: Long): Boolean {
        val note = notes.of(sourceId)
        return note == PortalNotes.Note() || listOf(note.films, note.shows).any { (it.films || it.shows) && it.next != 0 }
    }

    /** To be called when a portal is removed. */
    fun forget(sourceId: Long) = notes.forget(sourceId)

    // ---- Reading a list ----

    /** Reads one of a portal's lists: [films], [shows] or both, whichever are wanted from it. */
    private inner class Reader(
        private val source: Source,
        private val shelf: PortalShelf,
        private val films: Boolean,
        private val shows: Boolean,
        private val names: List<Category>,
        private val watch: Stopwatch,
        private val progress: (Float) -> Unit,
    ) {
        private val filmsSeen = HashSet<String>()
        private val showsSeen = HashSet<String>()

        private val newFilms = ArrayList<Movie>()
        private val newShows = ArrayList<Series>()
        private val newEpisodes = LinkedHashMap<String, List<Episode>>()

        /** How many titles are waited for before they are stored. Every screen with films on it looks again each time. */
        private var enough = 1
        private var missed = 0
        private var trouble: Throwable? = null

        private val note get() = notes.of(source.id).of(shelf)

        private fun note(change: (PortalNotes.Reading) -> PortalNotes.Reading) =
            notes.change(source.id) { it.with(shelf, change(it.of(shelf))) }

        /** Reads what there is to read, and returns what went wrong, if anything did. */
        suspend fun read(): VodFailure? {
            val before = note
            val due = clock() - before.doneAt !in 0 until EVERYTHING_AGAIN_MILLIS
            val all = before.next == 1 || films && !before.films || shows && !before.shows || before.next == 0 && due
            if (all) {
                note { PortalNotes.Reading(films, shows, next = 1, it.doneAt) }
                return finish(pages(from = 1), all = true)
            }
            val knownFilms = if (films) movies.storedIds(source.id).mapTo(HashSet()) { it.itemId } else emptySet()
            val knownShows = if (shows) series.storedIds(source.id).mapTo(HashSet()) { it.itemId } else emptySet()
            val end = pages(from = 1) { page ->
                val wanted = page.items.filter { if (it.film != null) films else shows }
                wanted.isNotEmpty() && wanted.all { it.id in if (it.film != null) knownFilms else knownShows }
            }
            if (end != End.KNOWN) return finish(end, all = false)
            // Nothing older is new, so on to where the last reading stopped, if it did.
            note { it.copy(next = before.next) }
            if (before.next == 0) return null
            // From a page before that: something newer may have been taken off the list meanwhile.
            return finish(pages(before.next - 1), all = false)
        }

        private suspend fun finish(end: End, all: Boolean): VodFailure? {
            when (end) {
                End.LAST -> if (all && missed == 0) removeMissing()
                End.REPEATED -> when (eachCategory()) {
                    End.FAILED -> return failure()
                    End.TIME_UP -> return null
                    else -> Unit
                }
                End.FAILED -> return failure()
                End.TIME_UP, End.KNOWN -> return null
            }
            store(next = 0)
            note { it.copy(doneAt = clock()) }
            listCategories(last = true)
            progress(1f)
            return null
        }

        /** There is more to be had, so it is not as good as it is going to get. */
        private fun failure() = describeVodFailure(trouble ?: StalkerApi.StalkerException(NO_LIST)).copy(partial = note.next > 1)

        /** For a portal that only ever shows the first page of a list: that of every category instead. */
        private suspend fun eachCategory(): End {
            var failed = 0
            for (category in names) {
                when (pages(from = 1, category.id)) {
                    End.TIME_UP -> return End.TIME_UP
                    End.FAILED -> if (++failed == MOST_MISSED) return End.FAILED
                    else -> failed = 0
                }
            }
            return End.LAST
        }

        /**
         * Reads page [from] and those after it, a few at a time, and keeps what is on them.
         * [category] is where to look, if not everywhere. [known] says of a page that there is
         * nothing new on it or after it.
         */
        private suspend fun pages(from: Int, category: String? = null, known: (PortalPage) -> Boolean = { false }): End {
            var next = from
            var last = from
            var missedInARow = 0
            while (next <= last) {
                if (watch.isUp) return End.TIME_UP.also { store(next.takeIf { category == null }) }
                // The first by itself, as it says how many there are.
                val numbers = next..if (next == from) next else minOf(last, next + AT_ONCE - 1)
                val read = coroutineScope { numbers.map { async { page(it, category) } }.awaitAll() }
                for ((number, page) in numbers.zip(read)) {
                    if (page == null) {
                        missed++
                        if (number > from && ++missedInARow < MOST_MISSED) continue
                        return End.FAILED.also { store((number - missedInARow + 1).coerceIn(from, number).takeIf { category == null }) }
                    }
                    missedInARow = 0
                    if (number == from) last = page.pages
                    // Some portals have the same page for every number.
                    if (number > from && page.items.isNotEmpty() && page.items.all { it.id in filmsSeen || it.id in showsSeen }) return End.REPEATED
                    val nothingNew = known(page)
                    take(page)
                    if (nothingNew) return End.KNOWN.also { store(next = null) }
                }
                next = numbers.last + 1
                if (category == null) progress((next - 1).toFloat() / last.coerceAtLeast(1))
                if (newFilms.size + newShows.size >= enough) store(next.takeIf { category == null })
            }
            return End.LAST
        }

        private fun take(page: PortalPage) {
            for (item in page.items) {
                item.film?.let { if (filmsSeen.add(item.id) && films) newFilms += it }
                item.show?.let {
                    if (!showsSeen.add(item.id) || !shows) return@let
                    newShows += it
                    if (item.episodes.isNotEmpty()) newEpisodes[item.id] = item.episodes
                }
            }
        }

        /** Stores what has been read, and that the next page to read is [next] if that is known. */
        private suspend fun store(next: Int?) {
            if (newFilms.isNotEmpty()) movies.store(source.id, newFilms).also { settings.namesStored(StreamKind.MOVIE) }
            if (newShows.isNotEmpty()) series.store(source.id, newShows).also { settings.namesStored(StreamKind.SERIES) }
            for ((showId, ofShow) in newEpisodes) episodes.store(source.id, showId, ofShow)
            if (newFilms.isNotEmpty() || newShows.isNotEmpty()) {
                enough = (enough * 4).coerceIn(LEAST_TOGETHER, MOST_TOGETHER)
                newFilms.clear()
                newShows.clear()
                newEpisodes.clear()
                listCategories(last = false)
            }
            if (next != null) note { it.copy(next = next) }
        }

        /** Lists those categories under films, and under shows, that have some. */
        private suspend fun listCategories(last: Boolean) {
            if (films) list(StreamKind.MOVIE, movies.categoriesUsed(source.id), last)
            if (shows) list(StreamKind.SERIES, series.categoriesUsed(source.id), last)
        }

        private suspend fun list(kind: StreamKind, used: List<String>, last: Boolean) {
            val filled = used.toHashSet().let { ids -> names.filter { it.id in ids } }
            categories.upsertAll(filled.map { it.copy(kind = kind) })
            if (last) categories.deleteAllBut(source.id, kind, filled.map { it.id })
        }

        private suspend fun removeMissing() {
            store(next = null)
            if (films) movies.storedIds(source.id).missingFrom(filmsSeen).chunked(CHUNK).forEach { movies.deleteByIds(it) }
            if (shows) series.storedIds(source.id).missingFrom(showsSeen).chunked(CHUNK).forEach { series.deleteByIds(it) }
        }

        /**
         * Nothing if it is more than half: that is a list that came back cut short. But what was there
         * before this portal was first read is from the one that had its place.
         */
        private fun List<StoredId>.missingFrom(seen: Set<String>): List<Long> =
            notAmong(seen).takeIf { it.size * 2 <= size || note.doneAt == 0L }.orEmpty()

        /** One page, or null if the portal won't give it. */
        private suspend fun page(number: Int, category: String?): PortalPage? {
            repeat(TRIES) { time ->
                if (time > 0) delay(againMillis)
                takeTurn()
                try {
                    val page = if (category == null) api.titles(source, shelf, number) else api.titles(source, shelf, number, category)
                    if (page != null) return page
                    trouble = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    trouble = e
                }
            }
            return null
        }
    }

    private enum class End { LAST, KNOWN, REPEATED, TIME_UP, FAILED }

    private val turns = Mutex()
    private var lastTurnAt = 0L

    /** Portals shut out whoever asks too much at once. Everybody waits here for their turn. */
    private suspend fun takeTurn() = turns.withLock {
        val wait = lastTurnAt + gapMillis - System.nanoTime() / 1_000_000
        if (wait in 1..gapMillis) delay(wait)
        lastTurnAt = System.nanoTime() / 1_000_000
    }

    private class Stopwatch(private val forMillis: Long) {
        private val startedAt = System.nanoTime()
        val isUp get() = (System.nanoTime() - startedAt) / 1_000_000 >= forMillis
    }

    /** What came of [work], also if it threw: in the form the Movies and Shows screens can explain. */
    private suspend fun failureOf(source: Source, work: suspend () -> VodFailure?): VodFailure? = try {
        work()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // The class only: the message can have the portal's address in it.
        Log.w(TAG, "Portal ${source.id}: ${e.javaClass.simpleName}")
        describeVodFailure(e)
    }

    private companion object {
        const val TAG = "PortalLibrary"
        const val NO_LIST = "The portal stopped sending its list. Try again in a moment."

        const val GAP_MILLIS = 120L
        const val AGAIN_MILLIS = 3_000L
        const val AT_ONCE = 3
        const val TRIES = 2

        /** Pages in a row that the portal won't give before it is left alone. */
        const val MOST_MISSED = 4

        const val EVERYTHING_AGAIN_MILLIS = 7L * 24 * 60 * 60 * 1000

        const val LEAST_TOGETHER = 100
        const val MOST_TOGETHER = 2_000
        const val CHUNK = 500
    }
}
