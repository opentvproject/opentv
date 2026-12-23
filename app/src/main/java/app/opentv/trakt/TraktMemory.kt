/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.util.AtomicFile
import android.util.Log
import app.opentv.data.repo.TitleIdentity
import java.io.File
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.serializer

/** One film, or one episode of a show, by the names and numbers Trakt goes by. */
@Serializable
internal data class TraktTitle(val media: TraktMedia, val season: Int? = null, val number: Int? = null) {
    val isMovie: Boolean get() = season == null
}

internal fun TitleIdentity.numbers() = TraktIds(imdb = imdbId, tmdb = tmdbId?.toLongOrNull())

/** Null when there is too little to go on, and Trakt would have to guess. */
internal fun TitleIdentity.forTrakt(): TraktTitle? {
    if (numbers() == TraktIds() && (title.isBlank() || year == null)) return null
    return withMedia(TraktMedia(title, year, numbers()))
}

/** This film or episode with [media] for its film or show. Null for an episode without a proper number. */
internal fun TitleIdentity.withMedia(media: TraktMedia): TraktTitle? = when {
    isMovie -> TraktTitle(media)
    season == null || season < 0 || episode == null || episode < 1 -> null
    else -> TraktTitle(media, season, episode)
}

/** A film or a show on Trakt's list of what one viewer has watched. Times are seconds since 1970. */
@Serializable
internal class WatchedTitle(
    @SerialName("m") val media: TraktMedia,
    /** When a film was last watched. */
    @SerialName("a") val at: Long = 0,
    /** When each episode of a show was, by [episodeKey]. */
    @SerialName("e") val episodes: Map<String, Long> = emptyMap(),
    /** Episodes watched up to then don't count: the viewer has started the show again. */
    @SerialName("r") val resetAt: Long? = null,
) {
    /** When this film, or the episode of this show that [title] is, was watched. Null for an episode that wasn't. */
    fun watchedAt(title: TitleIdentity): Long? =
        if (title.isMovie) at else episodes[episodeKey(title.season, title.episode)]

    companion object {
        fun episodeKey(season: Int?, number: Int?) = "${season}x$number"
    }
}

/** Trakt's whole list, without what this app has no use for. */
@Serializable
internal class TraktWatched(
    @SerialName("films") val films: List<WatchedTitle> = emptyList(),
    @SerialName("shows") val shows: List<WatchedTitle> = emptyList(),
) {
    /** Made when first asked for, and kept with the list. */
    val filmIndex by lazy { TraktIndex(films) }
    val showIndex by lazy { TraktIndex(shows) }

    fun indexFor(title: TitleIdentity) = if (title.isMovie) filmIndex else showIndex

    companion object {
        fun of(films: List<WatchedMovie>, shows: List<WatchedShow>) = TraktWatched(
            films.mapNotNull { film -> film.movie?.let { WatchedTitle(it, at = film.at ?: 0) } },
            shows.mapNotNull { watched ->
                val episodes = HashMap<String, Long>()
                for (season in watched.seasons) {
                    for (it in season.episodes) episodes[WatchedTitle.episodeKey(season.number, it.number)] = it.at ?: 0
                }
                watched.show?.let { WatchedTitle(it, episodes = episodes, resetAt = watched.resetAt) }
            },
        )
    }
}

/**
 * What one profile and Trakt have told each other.
 *
 * The maps go by media key, as [app.opentv.data.model.PlaybackPosition] does. They only ever say
 * what has been dealt with, so losing this file costs a little: something the viewer took the tick
 * off may get it back.
 */
@Serializable
internal data class TraktMemory(
    /** Trakt's last list. Episodes are only stored once a show has been opened, and are ticked from this then. */
    val watched: TraktWatched = TraktWatched(),
    /**
     * Up to when Trakt's word on a title has been acted on, in Trakt's seconds. Only something
     * watched after that is news. It is what keeps a tick away that the viewer has taken off.
     */
    val known: Map<String, Long> = emptyMap(),
    /**
     * The local records Trakt has been told of, or has no need to hear of, by the time in them. A
     * record with another time has changed since. That holds however wrong this device's clock is.
     */
    val offered: Map<String, Long> = emptyMap(),
    /** What was watched to the end, as Trakt sees it, while it was being told so. */
    val told: Map<String, Told> = emptyMap(),
    /** What the viewer has taken the tick off, and Trakt has yet to hear of. */
    val removals: Map<String, TraktTitle> = emptyMap(),
) {
    /** When a viewing ended, by Trakt's clock in seconds and by this device's in milliseconds. */
    @Serializable
    data class Told(val at: Long, val hereMillis: Long)
}

/**
 * Keeps each profile's [TraktMemory] in a private file. Nothing is kept, or written, for a profile
 * that is not [signedIn], so work still under way when a viewer signs out leaves nothing behind.
 */
@OptIn(ExperimentalSerializationApi::class)
internal class TraktStore(private val folder: File, private val signedIn: (profileId: Long) -> Boolean) {
    private val lock = Mutex()
    private val held = HashMap<Long, TraktMemory>()

    suspend fun read(profileId: Long): TraktMemory = lock.withLock { load(profileId) }

    /** One change at a time, so [change] may take its time and go by what it was given. */
    suspend fun change(profileId: Long, change: suspend (TraktMemory) -> TraktMemory): TraktMemory = lock.withLock {
        val before = load(profileId)
        val after = change(before)
        if (after != before && signedIn(profileId)) {
            held[profileId] = after
            save(profileId, after)
        }
        after
    }

    suspend fun forget(profileId: Long) = lock.withLock {
        held.remove(profileId)
        file(profileId).delete()
    }

    private fun file(profileId: Long) = AtomicFile(File(folder, "$profileId.json"))

    private fun load(profileId: Long): TraktMemory {
        if (!signedIn(profileId)) return TraktMemory()
        return held.getOrPut(profileId) {
            try {
                file(profileId).openRead().buffered().use { traktJson.decodeFromStream(serializer<TraktMemory>(), it) }
            } catch (e: IOException) {
                TraktMemory()
            } catch (e: IllegalArgumentException) {
                Log.w("Trakt", "What was known about a profile can't be read, and is forgotten")
                TraktMemory()
            }
        }
    }

    private fun save(profileId: Long, memory: TraktMemory) {
        val file = file(profileId)
        try {
            folder.mkdirs()
            val out = file.startWrite()
            try {
                out.buffered().let { traktJson.encodeToStream(serializer<TraktMemory>(), memory, it); it.flush() }
                file.finishWrite(out)
            } catch (e: IOException) {
                file.failWrite(out)
                throw e
            }
        } catch (e: IOException) {
            // A full disk. It is still right in memory until the app is closed.
            Log.w("Trakt", "What is known about a profile can't be written: ${e.javaClass.simpleName}")
        }
    }
}
