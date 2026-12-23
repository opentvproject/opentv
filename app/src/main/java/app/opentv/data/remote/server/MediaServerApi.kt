/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Programme
import app.opentv.data.model.Series
import app.opentv.data.model.SkipKind
import app.opentv.data.model.Source

/**
 * A media server on the user's own machine (Plex, Jellyfin, Emby), seen through the app's own
 * tables. Each server's client turns its answers into the same [Movie], [Series], [Episode] and
 * [Channel] rows a provider's catalogue produces, so every screen, search, favourites, downloads
 * and casting work on them unchanged.
 *
 * Rules every client keeps:
 *
 * - **No token in an address.** Every URL handed back (streams, posters, subtitles) is plain. The
 *   token goes out as a header, added by [ServerAuth] to requests to that server only. That keeps
 *   it out of the database rows, logs, backups made without logins and the sync bundle.
 * - **Ids are the server's own**, in [Movie.streamId], [Series.seriesId], [Episode.seriesId],
 *   [Episode.episodeId] and [Channel.streamId], so favourites and watch positions survive a refresh.
 * - **A refused login is a [ServerSignInException]**, so the app can ask the user to sign in again
 *   instead of saying the server is broken. Anything else that goes wrong is an ordinary exception
 *   with a message fit to show.
 * - Every call is safe from any thread and does its own I/O off the main one.
 */
interface MediaServerApi {

    /** Checks that the server answers and still accepts this login. Returns the server's name. */
    suspend fun check(source: Source): String

    /**
     * The user's film and show libraries, as categories: [Category.kind] is MOVIE or SERIES and
     * [Category.id] is the server's library id. Music, photos and books are left out.
     */
    suspend fun libraries(source: Source): List<Category>

    /** Every film in one library, with where this user left each one. */
    suspend fun movies(source: Source, library: Category): ServerPage<Movie>

    /** Every show in one library. Shows carry no watch state of their own; episodes do. */
    suspend fun series(source: Source, library: Category): ServerPage<Series>

    /** Every episode of one show, specials (season 0) included, with where this user left each. */
    suspend fun episodes(source: Source, seriesId: String): ServerPage<Episode>

    /**
     * Shows the user is in the middle of, as ids for [episodes]: an episode was left part-way, or
     * the next one is waiting. A show may be named that isn't in any of the libraries read.
     */
    suspend fun showsInProgress(source: Source): List<String>

    /** What the player needs beyond the address: skip times, subtitle files, a converted stream. */
    suspend fun playback(source: Source, itemId: String): ServerPlayback

    /**
     * Where to download a title from, given the address it is played from. A server's owner can let
     * somebody watch but not take copies, and the server only holds them to that at this address.
     */
    fun downloadUrl(source: Source, streamUrl: String): String

    /** Tells the server what is playing, so its own apps pick up where this one left off. */
    suspend fun report(source: Source, itemId: String, sessionId: String, event: ServerEvent, positionMillis: Long, durationMillis: Long)

    /** Marks one film or episode watched or not on the server. */
    suspend fun setWatched(source: Source, itemId: String, watched: Boolean)

    // ---- Live TV, for a server that has a tuner set up. Empty for one that doesn't. ----

    /** Live channels. [Channel.cmd] holds what [liveUrl] needs; [Channel.epgChannelId] is the server's channel id. */
    suspend fun liveChannels(source: Source): List<Channel> = emptyList()

    /** Guide rows for this server's channels, keyed by [Channel.epgChannelId]. */
    suspend fun programmes(source: Source, feedId: Long, fromUtcMillis: Long, toUtcMillis: Long): List<Programme> = emptyList()

    /**
     * Opens a live channel and returns the address to play, or null if the server would not. The
     * server holds a tuner for it from now on, and it has few of those, so every address this
     * returns has to be given back with [closeLive].
     *
     * With [convert] the server turns the channel into H.264 and AAC, for a device that can't play
     * it as it is broadcast: many phones have no MPEG-2.
     */
    suspend fun liveUrl(source: Source, channel: Channel, convert: Boolean = false): String? = null

    /** Lets go of the tuner behind an address from [liveUrl]. Never fails: nothing could be done about it. */
    suspend fun closeLive(source: Source, url: String) {}

    /** Ends this device's login, as far as the server lets it. Never fails. */
    suspend fun signOut(source: Source) {}
}

/** What signing in gives back: everything needed to save the server as a [Source]. */
data class ServerLogin(
    /** The server's name, as its owner named it. */
    val serverName: String,
    /** The server's own id (`ServerId`, or Plex's `machineIdentifier`). */
    val serverId: String,
    /** The address that answered, no trailing slash. */
    val url: String,
    val userId: String?,
    val userName: String?,
    /** What to send this server from now on. Never the password. */
    val token: String,
    /** Plex only: the account's token, to look the server's address up again. */
    val accountToken: String? = null,
)

/** One library's worth of rows, with this user's watch state for them. */
data class ServerPage<T>(val items: List<T>, val watched: List<ServerWatch> = emptyList())

/** Where the user got to with one film or episode, as the server remembers it. */
data class ServerWatch(
    /** [Movie.streamId] or [Episode.episodeId]. */
    val itemId: String,
    val positionMillis: Long,
    val durationMillis: Long,
    val played: Boolean,
    /** When it was last watched, or 0 if the server doesn't say. */
    val lastPlayedMillis: Long,
)

/** What to do with a title once it is opened. */
data class ServerPlayback(
    /** Intro, recap and credits, where the server knows them. */
    val skips: List<ServerSkip> = emptyList(),
    /** Subtitle files that sit beside the video. The ones inside it come with the stream. */
    val subtitles: List<ServerSubtitle> = emptyList(),
    /**
     * An HLS address where the server converts the file as it plays, for a file this device can't
     * play itself. Null when the server won't convert.
     */
    val convertedUrl: String? = null,
)

data class ServerSkip(val kind: SkipKind, val startMillis: Long, val endMillis: Long)

data class ServerSubtitle(
    val url: String,
    /** A Media3 MIME type: `application/x-subrip`, `text/vtt`, `text/x-ssa` or `application/ttml+xml`. */
    val mimeType: String,
    val language: String?,
    val label: String?,
)

enum class ServerEvent { START, PROGRESS, PAUSE, STOP }

/** The server does not accept the saved login (any more): the user has to sign in again. */
class ServerSignInException(message: String, cause: Throwable? = null) : Exception(message, cause)
