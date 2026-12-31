/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo.server

import android.util.Log
import app.opentv.core.AppSettings
import app.opentv.data.db.CategoryDao
import app.opentv.data.db.EpisodeDao
import app.opentv.data.db.MovieDao
import app.opentv.data.db.PlaybackPositionDao
import app.opentv.data.db.ProfileDao
import app.opentv.data.db.SeriesDao
import app.opentv.data.db.StoredId
import app.opentv.data.model.Category
import app.opentv.data.model.Movie
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.server.ServerEvent
import app.opentv.data.remote.server.ServerWatch
import app.opentv.data.repo.VodFailure
import app.opentv.data.repo.VodSyncReport
import app.opentv.data.repo.describeVodFailure
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Keeps this device's copy of the films and shows on a media server, and of how far the user has
 * got with them.
 *
 * It is the user's own library, so the server is taken at its word: what isn't there any more goes
 * here too. A provider's list is treated with more care, because it can come back cut short.
 */
class ServerLibrary(
    private val servers: MediaServers,
    private val notes: ServerNotes,
    private val categories: CategoryDao,
    private val movies: MovieDao,
    private val series: SeriesDao,
    private val episodes: EpisodeDao,
    private val positions: PlaybackPositionDao,
    private val profiles: ProfileDao,
    private val settings: AppSettings,
) {

    /** Fetches the films and shows. What couldn't be loaded is in the report, as it is for a provider. */
    suspend fun syncTitles(source: Source): VodSyncReport = withContext(Dispatchers.IO) {
        val moviesOn = settings.moviesEnabled.value && source.syncMovies
        val seriesOn = settings.seriesEnabled.value && source.syncSeries
        if (!moviesOn && !seriesOn) return@withContext VodSyncReport(null, null)

        var libraries = emptyList<Category>()
        val failure = failureOf(source) { libraries = servers.ask(source) { libraries(it) } }
        if (failure != null) return@withContext VodSyncReport(failure, failure)
        VodSyncReport(
            movies = if (moviesOn) failureOf(source) { syncMovies(source, libraries.filter { it.kind == StreamKind.MOVIE }) } else null,
            series = if (seriesOn) failureOf(source) { syncSeries(source, libraries.filter { it.kind == StreamKind.SERIES }) } else null,
        )
    }

    private suspend fun syncMovies(source: Source, libraries: List<Category>) {
        val films = ArrayList<Movie>()
        val watched = ArrayList<ServerWatch>()
        for (library in libraries) {
            val page = servers.ask(source) { movies(it, library) }
            films += page.items
            watched += page.watched
        }
        keep(source, StreamKind.MOVIE, libraries)
        movies.store(source.id, films, complete = true)
        settings.namesStored(StreamKind.MOVIE)
        settle(source, movies.storedIds(source.id).keys("movie"), watched)
    }

    private suspend fun syncSeries(source: Source, libraries: List<Category>) {
        val shows = ArrayList<Series>()
        for (library in libraries) shows += servers.ask(source) { series(it, library) }.items
        keep(source, StreamKind.SERIES, libraries)
        series.store(source.id, shows, complete = true)
        settings.namesStored(StreamKind.SERIES)

        // Episodes are only fetched once a show is opened. The exception is what the user is in the
        // middle of on another device, or "Continue watching" would know nothing of it.
        val stored = shows.mapTo(HashSet()) { it.seriesId }
        val underWay = failureOf(source) {
            val untold = notes.of(source.id).untold.mapNotNull { it.removePrefix("ep:").toLongOrNull() }
            val waiting = episodes.byIds(untold).filter { it.sourceId == source.id }.map { it.seriesId }
            val started = servers.ask(source) { showsInProgress(it) }
            (waiting + started).distinct().filter { it in stored }.forEach { syncEpisodes(source, it) }
        }
        if (underWay != null) Log.i(TAG, "Couldn't read what is in progress on server ${source.id}")
    }

    /** Fetches one show's episodes. Throws what goes wrong. */
    suspend fun syncEpisodes(source: Source, seriesId: String) = withContext(Dispatchers.IO) {
        val page = servers.ask(source) { episodes(it, seriesId) }
        episodes.store(source.id, seriesId, page.items, complete = true)
        settle(source, episodes.storedIds(source.id, seriesId).keys("ep"), page.watched)
    }

    /** To be called when a server is removed. */
    fun forget(source: Source) {
        servers.signOut(source)
        notes.forget(source.id)
    }

    private suspend fun keep(source: Source, kind: StreamKind, libraries: List<Category>) {
        categories.upsertAll(libraries)
        categories.deleteAllBut(source.id, kind, libraries.map { it.id })
    }

    private fun List<StoredId>.keys(prefix: String): Map<String, String> = associate { it.itemId to "$prefix:${it.id}" }

    // ---- How far the user has got ----

    /**
     * The profile whose watching this server keeps track of: whoever was using the app when the
     * server was added.
     */
    suspend fun profileOf(source: Source): Long {
        val known = notes.of(source.id).profileId
        if (known != null && profiles.all().any { it.id == known }) return known
        return settings.activeProfileId.value.also { active -> notes.change(source.id) { it.copy(profileId = active) } }
    }

    private suspend fun settle(source: Source, titles: Map<String, String>, watched: List<ServerWatch>) {
        val profileId = profileOf(source)
        val here = positions.forProfile(profileId).associateBy { it.mediaKey }
        val outcome = WatchMerge.settle(profileId, titles, watched, here, notes.of(source.id))
        outcome.save.chunked(CHUNK).forEach { positions.upsertAll(it) }
        outcome.forget.chunked(CHUNK).forEach { positions.deleteAll(profileId, it) }
        val told = outcome.tell.filter { (itemId, state) -> tell(source, itemId, state) }.keys
        notes.change(source.id) { note ->
            note.copy(
                played = note.played - titles.keys + watched.filter { it.played }.map { it.itemId },
                untold = note.untold - told.mapNotNull { titles[it] }.toSet(),
            )
        }
    }

    /** Catches the server up on one title. False if it still couldn't be told. */
    private suspend fun tell(source: Source, itemId: String, state: PlaybackPosition?): Boolean = failureOf(source) {
        servers.ask(source) { server ->
            if (state == null || state.isFinished) {
                setWatched(server, itemId, watched = state != null)
            } else {
                // The only way to say "got as far as this" is to have been there for a moment.
                val session = UUID.randomUUID().toString()
                report(server, itemId, session, ServerEvent.START, state.positionMillis, state.durationMillis)
                report(server, itemId, session, ServerEvent.STOP, state.positionMillis, state.durationMillis)
            }
        }
    } == null

    /** Runs [work]. What goes wrong comes back in the form the Movies and Shows screens can explain. */
    private suspend fun failureOf(source: Source, work: suspend () -> Unit): VodFailure? = try {
        work()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // The class only: the message can have the server's address in it.
        Log.w(TAG, "Server ${source.id}: ${e.javaClass.simpleName}")
        describeVodFailure(e)
    }

    private companion object {
        const val TAG = "ServerLibrary"
        const val CHUNK = 500
    }
}
