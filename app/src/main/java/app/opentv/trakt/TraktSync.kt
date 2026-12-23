/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.util.Log
import androidx.room.withTransaction
import app.opentv.core.SearchFold
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.repo.CatalogRepository
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Brings a profile's ticks and its Trakt history into line.
 *
 * Trakt's list is read first. What it has and this app lacks gets a tick here, and what was finished
 * here and Trakt lacks is added there. Nothing is taken away because the other side doesn't have it:
 * only a tick the viewer takes off by hand is taken off at Trakt too.
 */
internal class TraktSync(
    private val accounts: TraktAccounts,
    private val session: TraktSession,
    private val store: TraktStore,
    private val database: OpenTvDatabase,
    private val catalog: CatalogRepository,
    private val now: () -> Long,
) {
    private val oneAtATime = Mutex()
    private val _running = MutableStateFlow<Long?>(null)

    /** The profile being synced now. */
    val running: StateFlow<Long?> = _running.asStateFlow()

    /**
     * Everything, both ways. How it went is left in the account; nobody is told of a failure.
     *
     * @param ifOlderThanMillis leaves it be when the last one to go through is more recent than this.
     */
    suspend fun sync(profileId: Long, ifOlderThanMillis: Long = 0) = withContext(Dispatchers.IO) {
        oneAtATime.withLock {
            val account = accounts[profileId]
            // Either way round, as a TV box that has just been switched on may think it is 1970.
            val recent = account != null && abs(now() - account.syncedAtMillis) < ifOlderThanMillis
            if (account?.tokens == null || recent) return@withLock
            _running.value = profileId
            val result = try {
                bothWays(profileId) ?: return@withLock
            } catch (e: CancellationException) {
                throw e
            } catch (e: TraktException) {
                TraktResult(now(), problem = e.problem, code = e.code)
            } catch (e: Exception) {
                Log.w("Trakt", "Sync failed: ${e.javaClass.simpleName}")
                TraktResult(now(), problem = TraktProblem.UNEXPECTED)
            } finally {
                _running.value = null
            }
            accounts.change(profileId) {
                it?.copy(last = result, syncedAtMillis = if (result.problem == null) result.atMillis else it.syncedAtMillis)
            }
        }
    }

    /** Null when the viewer has switched off both ways. */
    private suspend fun bothWays(profileId: Long): TraktResult? {
        if (accounts[profileId]?.userName == null) learnName(profileId)
        if (!sends(profileId) && !bringsIn(profileId)) return null
        // Before the list is read, or these would still be on it.
        sendRemovals(profileId)
        val watched = TraktWatched.of(
            session.call(profileId) { watchedMovies(it) },
            session.call(profileId) { watchedShows(it) },
        )
        store.change(profileId) { it.copy(watched = watched) }
        // Both are asked again here: the viewer may have changed a switch while Trakt was answering.
        val broughtIn = if (bringsIn(profileId)) bringIn(profileId, copiesOf(watched)) else 0
        val sent = if (sends(profileId)) sendMissing(profileId, watched) else 0
        store.change(profileId) { it.copy(told = it.told.filter { (key, told) -> it.isAwaited(key, told) }) }
        return TraktResult(now(), sent, broughtIn)
    }

    private fun sends(profileId: Long) = accounts[profileId]?.send == true
    private fun bringsIn(profileId: Long) = accounts[profileId]?.bringIn == true

    /** Whether something told to Trakt while it played has yet to turn up on its list. */
    private fun TraktMemory.isAwaited(key: String, told: TraktMemory.Told): Boolean =
        (known[key] ?: 0) < told.at - SAME_VIEWING_SECONDS && now() - told.hereMillis < TOLD_FOR_MILLIS

    /** Waits for a sync that is under way, or it could mix up two people's histories. */
    suspend fun signedIn(profileId: Long, tokens: TraktTokens) = oneAtATime.withLock {
        accounts.change(profileId) {
            val before = it ?: TraktAccount()
            before.copy(tokens = tokens, userName = null, formerName = before.userName ?: before.formerName, last = null)
        }
    }

    private suspend fun learnName(profileId: Long) {
        val name = session.call(profileId) { userName(it) }.orEmpty()
        val former = accounts[profileId]?.formerName.orEmpty()
        // Somebody else. What is remembered is about the other account.
        if (former.isNotEmpty() && name.isNotEmpty() && former != name) store.forget(profileId)
        accounts.change(profileId) { it?.copy(userName = name, formerName = null) }
    }

    // ---- From Trakt to here -------------------------------------------------------------------

    /** Something on Trakt's list that this device has. A provider often has the same film several times over. */
    private class Copy(val key: String, val title: WatchedTitle, val episode: String?, val at: Long)

    private suspend fun copiesOf(watched: TraktWatched): List<Copy> = buildList {
        if (watched.films.isNotEmpty()) for (film in database.movies().names()) {
            val title = watched.filmIndex.find(isMovie = true, film.name, film.year, film.imdbId, film.tmdbId) ?: continue
            add(Copy("movie:${film.id}", title, null, title.at))
        }
        val shows = HashMap<Long, HashMap<String, WatchedTitle>>()
        if (watched.shows.isNotEmpty()) for (show in database.series().names()) {
            val title = watched.showIndex.find(isMovie = false, show.name, show.year, show.imdbId, show.tmdbId) ?: continue
            shows.getOrPut(show.sourceId) { HashMap() }[show.seriesId] = title
        }
        for ((sourceId, titles) in shows) addAll(episodesOf(sourceId, titles))
    }

    /** The watched episodes among those stored, for the shows of one source by its own ids for them. */
    private suspend fun episodesOf(sourceId: Long, shows: Map<String, WatchedTitle>): List<Copy> =
        shows.keys.chunked(SHOWS_AT_A_TIME).flatMap { database.episodes().numbers(sourceId, it) }.mapNotNull { row ->
            val show = shows.getValue(row.seriesId)
            val episode = WatchedTitle.episodeKey(row.season, row.episodeNumber)
            val at = show.episodes[episode] ?: return@mapNotNull null
            if (show.resetAt == null || at > show.resetAt) Copy("ep:${row.id}", show, episode, at) else null
        }

    /** Trakt's last list still holds for a show whose episodes weren't here to be ticked at the time. */
    suspend fun episodesStored(sourceId: Long, seriesId: String) = withContext(Dispatchers.IO) {
        val profiles = accounts.all.value.filterValues { it.bringIn }.keys
        if (profiles.isEmpty()) return@withContext
        val show = database.series().byProviderId(sourceId, seriesId) ?: return@withContext
        for (profileId in profiles) {
            val title = store.read(profileId).watched.showIndex
                .find(isMovie = false, show.name, show.year, show.imdbId, show.tmdbId) ?: continue
            bringIn(profileId, episodesOf(sourceId, mapOf(seriesId to title)))
        }
    }

    /** Ticks what has been watched elsewhere since this was last done. Returns how many titles that was. */
    private suspend fun bringIn(profileId: Long, copies: List<Copy>): Int {
        var broughtIn = 0
        store.change(profileId) { memory ->
            fun isNews(copy: Copy) = memory.known[copy.key].let { it == null || copy.at > it + SAME_TIME_SECONDS }
            val news = copies.groupBy { it.title to it.episode }.values.filter { copiesOfOne -> copiesOfOne.any(::isNews) }
            if (news.isEmpty()) return@change memory
            database.withTransaction {
                val here = database.positions().forProfile(profileId).associateBy { it.mediaKey }
                val ticks = ArrayList<PlaybackPosition>()
                for (same in news) {
                    val at = same.first().at
                    if (same.any { isUnderWay(here[it.key], memory.told[it.key], at) }) continue
                    // With the time it was watched, so that it finds its place in the history here,
                    // and gives way to anything newer from another of the viewer's devices.
                    same.filter { here[it.key]?.isFinished != true }
                        .mapTo(ticks) { PlaybackPosition.watched(profileId, it.key, minOf(at * 1_000, now())) }
                    if (same.none { here[it.key]?.isFinished == true }) broughtIn++
                }
                database.positions().upsertAll(ticks)
            }
            memory.copy(known = memory.known + news.flatten().associate { it.key to it.at })
        }
        return broughtIn
    }

    /**
     * Whether someone is part of the way through this here, and what Trakt says is about the same
     * viewing or an earlier one. To Trakt a title has been watched from 80 %, and here from 95 %:
     * whoever stopped in between may still want to go on from there.
     */
    private fun isUnderWay(record: PlaybackPosition?, told: TraktMemory.Told?, at: Long): Boolean {
        if (record == null || record.isFinished) return false
        val last = maxOf(record.updatedAtMillis / 1_000, told?.at ?: 0)
        return at <= last + SAME_VIEWING_SECONDS
    }

    // ---- From here to Trakt -------------------------------------------------------------------

    /** One viewing to add to the history, with the local record of it: several, if several copies have one. */
    private class Viewing(val title: TraktTitle, val records: MutableList<PlaybackPosition>) {
        val at: Long get() = records.maxOf { it.updatedAtMillis } / 1_000
    }

    /** Adds what is finished here, has changed since Trakt was last told, and isn't on its list. */
    private suspend fun sendMissing(profileId: Long, watched: TraktWatched): Int {
        val memory = store.read(profileId)
        val changed = database.positions().forProfile(profileId)
            .filter { it.isFinished && memory.offered[it.mediaKey] != it.updatedAtMillis }
        val titles = catalog.identifyStored(changed.map { it.mediaKey })
        val settled = ArrayList<PlaybackPosition>()
        val missing = ArrayList<Pair<TraktTitle, PlaybackPosition>>()
        for (record in changed) {
            val title = titles[record.mediaKey] ?: continue
            val index = watched.indexFor(title)
            val listed = index.find(title)
            val told = memory.told[record.mediaKey]
            val isThere = when {
                listed?.watchedAt(title) != null -> true
                // Trakt took it while it was playing, but hasn't listed it yet or calls it something else.
                told != null && abs(told.hereMillis - record.updatedAtMillis) < SAME_VIEWING_SECONDS * 1_000 -> true
                // Something very like it is there. If it is the same, this would make it two viewings.
                else -> listed == null && index.near(title).any { it.watchedAt(title) != null }
            }
            if (isThere) {
                settled += record
            } else {
                // Null if too little is known of it, which may be different the next time.
                val name = if (listed != null) title.withMedia(listed.media) else title.forTrakt()
                if (name != null) missing += name to record
            }
        }
        store.change(profileId) { it.copy(offered = it.offered + settled.times()) }

        var sent = 0
        for (batch in oneOfEach(missing).chunked(TITLES_AT_A_TIME)) {
            if (!sends(profileId)) break
            val body = history(batch.map { it.title to minOf(it.at, now() / 1_000) })
            sent += session.call(profileId) { addToHistory(it, body) }
            // At once: whatever becomes of the next batch, this one must not go a second time.
            store.change(profileId) { it.withSent(batch) }
        }
        return sent
    }

    private fun List<PlaybackPosition>.times() = associate { it.mediaKey to it.updatedAtMillis }

    private fun TraktMemory.withSent(viewings: List<Viewing>): TraktMemory {
        // They will be on Trakt's list the next time, and are no news then.
        val seen = viewings.flatMap { viewing ->
            viewing.records.map { it.mediaKey to maxOf(viewing.at, known[it.mediaKey] ?: 0) }
        }
        return copy(offered = offered + viewings.flatMap { it.records }.times(), known = known + seen)
    }

    /** Copies of one film that were all ticked are still one viewing. Trakt would count each of them. */
    private fun oneOfEach(missing: List<Pair<TraktTitle, PlaybackPosition>>): List<Viewing> {
        val viewings = ArrayList<Viewing>()
        val byName = HashMap<Any, MutableList<Viewing>>()
        // The ones with a number go first, as they say best what the others are.
        for ((title, record) in missing.sortedBy { it.first.media.ids == TraktIds() }) {
            val media = title.media
            val names = listOfNotNull(
                media.ids.trakt?.let { "trakt $it" },
                media.ids.tmdb?.let { "tmdb $it" },
                media.ids.imdb,
                media.year?.let { "${SearchFold.plain(media.title.orEmpty())} ($it)" },
            ).map { Triple(it, title.season, title.number) }
            val same = names.firstNotNullOfOrNull { name ->
                byName[name]?.firstOrNull { it.title.media.ids.agreesWith(media.ids) }
            }
            same?.records?.add(record)
            val viewing = same ?: Viewing(title, mutableListOf(record)).also { viewings += it }
            for (name in names) byName.getOrPut(name) { ArrayList(1) } += viewing
        }
        return viewings
    }

    private suspend fun sendRemovals(profileId: Long) {
        for (batch in store.read(profileId).removals.entries.chunked(TITLES_AT_A_TIME)) {
            if (!sends(profileId)) return
            session.call(profileId) { token -> removeFromHistory(token, history(batch.map { it.value to null })) }
            store.change(profileId) { memory -> memory.copy(removals = memory.removals - batch.map { it.key }.toSet()) }
        }
    }

    private fun history(titles: List<Pair<TraktTitle, Long?>>): HistoryBody {
        val (films, episodes) = titles.partition { (title, _) -> title.isMovie }
        return HistoryBody(
            movies = films.map { (film, at) ->
                HistoryBody.Movie(film.media.title, film.media.year, film.media.ids, at?.let(::date))
            },
            shows = episodes.groupBy { (episode, _) -> episode.media }.map { (show, ofShow) ->
                val seasons = ofShow.groupBy { (episode, _) -> episode.season!! }.map { (season, ofSeason) ->
                    HistoryBody.Season(
                        season,
                        ofSeason.map { (episode, at) -> HistoryBody.Episode(episode.number!!, at?.let(::date)) },
                    )
                }
                HistoryBody.Show(show.title, show.year, show.ids, seasons)
            },
        )
    }

    /** A time from before there was a Trakt means nothing: that device had yet to be told the date. */
    private fun date(seconds: Long) = if (seconds < TRAKT_BEGAN_SECONDS) "unknown" else Seconds.write(seconds)

    // ---- What happens in between --------------------------------------------------------------

    /** Trakt has counted this as watched while it was playing, at [at] by Trakt's clock. */
    suspend fun told(profileId: Long, mediaKey: String, at: Long) {
        store.change(profileId) { it.copy(told = it.told + (mediaKey to TraktMemory.Told(at, now()))) }
    }

    /** The viewer put a tick on something or took one off. A new tick goes to Trakt with the next sync. */
    suspend fun marked(profileId: Long, mediaKey: String, watched: Boolean) {
        val title = catalog.identifyStored(listOf(mediaKey))[mediaKey]
        store.change(profileId) { memory ->
            if (watched) return@change memory.copy(removals = memory.removals - mediaKey)
            val listed = title?.let { memory.watched.indexFor(it).find(it) }
            val removal = if (listed != null) title.withMedia(listed.media) else title?.forTrakt()
            memory.copy(
                // As of now, so that it takes another viewing to bring the tick back.
                known = memory.known + (mediaKey to maxOf(now() / 1_000, title?.let { listed?.watchedAt(it) } ?: 0)),
                told = memory.told - mediaKey,
                removals = if (removal != null && sends(profileId)) memory.removals + (mediaKey to removal) else memory.removals,
            )
        }
    }

    /** For when sending is switched on: what was finished before that is the viewer's own business. */
    suspend fun passOverWhatIsFinished(profileId: Long) {
        val finished = database.positions().forProfile(profileId).filter { it.isFinished }
        store.change(profileId) { it.copy(offered = it.offered + finished.times()) }
    }

    private companion object {
        /** Trakt keeps times to the second and rounds some. Closer together than this, they are the same. */
        const val SAME_TIME_SECONDS = 60L

        /** The end of a viewing by Trakt's reckoning, and the last save of it here, are not further apart. */
        const val SAME_VIEWING_SECONDS = 600L

        const val TOLD_FOR_MILLIS = 7 * 86_400_000L

        /** The start of 2010. */
        const val TRAKT_BEGAN_SECONDS = 1_262_304_000L
        const val TITLES_AT_A_TIME = 100
        const val SHOWS_AT_A_TIME = 500
    }
}
