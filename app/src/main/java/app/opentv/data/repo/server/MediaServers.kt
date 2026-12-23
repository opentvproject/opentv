/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo.server

import android.util.Log
import androidx.room.withTransaction
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.server.JellyfinApi
import app.opentv.data.remote.server.MediaServerApi
import app.opentv.data.remote.server.PlexApi
import app.opentv.data.remote.server.ServerAuth
import app.opentv.data.remote.server.ServerPlayback
import app.opentv.data.remote.server.ServerSignInException
import app.opentv.player.ServedStream
import app.opentv.player.StreamsInUse
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The media servers the user has signed in to, and the only way the rest of the app talks to them.
 *
 * Going through [ask] means that a server which has moved, or which no longer accepts the login, is
 * dealt with in one place instead of by every caller.
 */
class MediaServers(
    private val db: OpenTvDatabase,
    private val notes: ServerNotes,
    val plex: PlexApi,
    val jellyfin: JellyfinApi,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val sources = db.sources()
    private val movies = db.movies()
    private val episodes = db.episodes()

    private val _signedOut = MutableStateFlow<Set<Long>>(emptySet())

    init {
        // From the last time the app ran. The server may not be asked for anything again for hours.
        scope.launch(Dispatchers.IO) {
            val servers = sources.enabled().filter { it.kind.isMediaServer }.map { it.id }
            _signedOut.update { now -> now + servers.filter { notes.of(it).refused } }
        }
    }

    private suspend fun markSignedOut(sourceId: Long, refused: Boolean) {
        if (sourceId == 0L) return
        withContext(Dispatchers.IO) { notes.change(sourceId) { it.copy(refused = refused) } }
        _signedOut.update { if (refused) it + sourceId else it - sourceId }
    }

    /** Ids of the servers that turned the saved login down, so the user has to sign in again. */
    val signedOut: StateFlow<Set<Long>> = _signedOut.asStateFlow()

    private val openChannels = OpenChannels(
        scope,
        StreamsInUse.urls,
        noted = { sourceId, open -> withContext(Dispatchers.IO) { notes.change(sourceId) { it.copy(open = open) } } },
    )

    fun api(kind: SourceKind): MediaServerApi = if (kind == SourceKind.PLEX) plex else jellyfin

    /**
     * Puts a [question] to a server and returns its answer. A Plex server that can't be reached, or
     * that turns the login down, is looked up again first: it has one address at home and another
     * away from home, and its owner's router can hand out new ones.
     */
    suspend fun <T> ask(source: Source, question: suspend MediaServerApi.(Source) -> T): T {
        val saved = if (source.id == 0L) source else sources.byId(source.id) ?: source
        return try {
            try {
                api(saved.kind).question(saved)
            } catch (e: Exception) {
                val mayHaveMoved = e is IOException || e is ServerSignInException
                if (saved.kind != SourceKind.PLEX || saved.id == 0L || !mayHaveMoved) throw e
                val found = lookAgain(saved) ?: throw e
                api(found.kind).question(found)
            }.also { markSignedOut(saved.id, refused = false) }
        } catch (e: ServerSignInException) {
            markSignedOut(saved.id, refused = true)
            throw e
        }
    }

    // ---- A server that has moved ----

    private val looking = Mutex()
    private val lookedAt = HashMap<Long, Long>()

    /** Where [source] is now, or null if it can't be found or was looked for a moment ago. */
    private suspend fun lookAgain(source: Source): Source? = looking.withLock {
        // Somebody else may have found it while this was waiting.
        val now = sources.byId(source.id) ?: return null
        if (now.url != source.url || now.authToken != source.authToken) return now
        val last = lookedAt[source.id]
        if (last != null && clock() - last in 0 until LOOK_AGAIN_MILLIS) return null
        lookedAt[source.id] = clock()
        val found = plex.findAgain(now) ?: return null
        moved(now, found)
        return found
    }

    /**
     * Another network means other addresses. Finds the best one for every Plex server now, rather
     * than when the user presses play and has to wait for the old one not to answer.
     */
    suspend fun networkChanged() {
        for (source in sources.enabled().filter { it.kind == SourceKind.PLEX }) {
            looking.withLock { lookedAt.remove(source.id) }
            try {
                lookAgain(source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "Couldn't look for a server again: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Saves a server's new address, and changes it in everything that was stored with the old one. */
    suspend fun moved(before: Source, after: Source) {
        if (before.url == after.url && before.authToken == after.authToken) return
        // All of it or nothing: whatever kept the old address could never be found again.
        db.withTransaction {
            sources.setConnection(after.id, after.url, after.authToken)
            if (before.url == after.url) return@withTransaction
            val from = "${before.url}/"
            val to = "${after.url}/"
            db.channels().moveAddresses(after.id, from, to)
            movies.moveAddresses(after.id, from, to)
            db.series().moveAddresses(after.id, from, to)
            episodes.moveAddresses(after.id, from, to)
            db.recordings().moveAddresses(after.id, from, to)
            db.downloads().moveAddresses(after.id, from, to)
        }
    }

    /** The user has signed in to a server that was already here, or has renamed it. */
    suspend fun signedInAgain(before: Source, after: Source) {
        moved(before, after)
        if (before.authToken == after.authToken) return
        markSignedOut(after.id, refused = false)
        // What the last person had watched says nothing about what this one has unmarked since.
        if (before.serverUserId != after.serverUserId) {
            notes.change(after.id) { it.copy(profileId = null, played = emptySet(), untold = emptySet()) }
        }
    }

    /**
     * [url] with the login in it, if it is on one of the servers. For another app to play: this
     * one's own requests carry the login in a header instead.
     */
    suspend fun withLogin(url: String): String {
        val address = url.toHttpUrlOrNull() ?: return url
        val source = sources.enabled().firstOrNull { it.kind.isMediaServer && ServerAuth.covers(it.url, address) } ?: return url
        val token = source.authToken?.ifBlank { null } ?: return url
        val name = when (source.kind) {
            SourceKind.PLEX -> "X-Plex-Token"
            SourceKind.EMBY -> "api_key"
            else -> "ApiKey"
        }
        return address.newBuilder().setQueryParameter(name, token).build().toString()
    }

    // ---- Films and episodes ----

    /** A film or episode on a server: which server, the server's own id for it, and where the file is. */
    data class Title(val source: Source, val itemId: String, val streamUrl: String)

    /** What [mediaKey] is on its server, or null if it doesn't come from one. */
    suspend fun title(mediaKey: String): Title? = withContext(Dispatchers.IO) {
        val id = mediaKey.substringAfter(':', "").toLongOrNull() ?: return@withContext null
        val (sourceId, itemId, url) = when (mediaKey.substringBefore(':')) {
            "movie" -> movies.byId(id)?.let { Triple(it.sourceId, it.streamId, it.streamUrl) }
            "ep" -> episodes.byId(id)?.let { Triple(it.sourceId, it.episodeId, it.streamUrl) }
            else -> null
        } ?: return@withContext null
        val source = sources.byId(sourceId)?.takeIf { it.kind.isMediaServer } ?: return@withContext null
        Title(source, itemId, url)
    }

    /** What the player needs for a film or episode from a server. */
    data class Opened(val streamUrl: String, val playback: ServerPlayback)

    /**
     * Asks the server about [mediaKey] before it is played. Null if it isn't from a server. The file
     * can usually be played even when the server has no answer to this, so only a refused login is
     * an error here.
     */
    suspend fun open(mediaKey: String): Opened? {
        val title = title(mediaKey) ?: return null
        val playback = try {
            ask(title.source) { playback(it, title.itemId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServerSignInException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "No playback details from the server: ${e.javaClass.simpleName}")
            ServerPlayback()
        }
        // Read again, because asking may have found the server at another address.
        return Opened(title(mediaKey)?.streamUrl ?: title.streamUrl, playback)
    }

    /**
     * [mediaKey] for the player, or null if [url] isn't its address on a server: a downloaded copy
     * is played without one, and so is a film's stream from somewhere else.
     */
    suspend fun stream(mediaKey: String, url: String): TitleStream? {
        val path = url.toHttpUrlOrNull()?.encodedPath ?: return null
        val title = title(mediaKey)?.takeIf { it.streamUrl.toHttpUrlOrNull()?.encodedPath == path } ?: return null
        return TitleStream(mediaKey, title)
    }

    /**
     * A film or episode for the player, for one viewing. What the server knows about it is asked
     * for as it starts, but not waited for longer than a viewer would put up with: the file can be
     * played without.
     */
    inner class TitleStream internal constructor(private val mediaKey: String, private val title: Title) : ServedStream {
        private val _playback = MutableStateFlow(ServerPlayback())

        /** What the server knows about the title, once it has said. */
        val playback: StateFlow<ServerPlayback> = _playback.asStateFlow()

        private var asked: Deferred<Result<Opened?>>? = null

        override val converts get() = true

        override fun anew() = TitleStream(mediaKey, title)

        override suspend fun open(converted: Boolean, afresh: Boolean): ServedStream.Opened? {
            val answer = asked.takeUnless { afresh } ?: scope.async {
                runCatching { this@MediaServers.open(mediaKey) }.onSuccess { if (it != null) _playback.value = it.playback }
            }.also { asked = it }
            if (converted) return answer.await().getOrNull()?.playback?.convertedUrl?.let { ServedStream.Opened(it) }
            val opened = withTimeoutOrNull(ANSWER_MILLIS) { answer.await() }?.getOrThrow()
            return ServedStream.Opened(opened?.streamUrl ?: title.streamUrl, opened?.playback?.subtitles.orEmpty())
        }
    }

    // ---- Live TV ----

    private fun key(channel: Channel, converted: Boolean) = OpenChannels.Key(channel.sourceId, channel.streamId, converted)

    /** Whether [channel] is open already, so that showing it takes no other tuner. */
    fun isOpen(channel: Channel): Boolean = openChannels.openAt(key(channel, false)) != null

    /**
     * Opens a live channel and returns the address to play. It is closed by itself once nothing
     * plays, records or casts that address any more (see [StreamsInUse]).
     *
     * @param convert for a device that can't play the channel as it is broadcast.
     * @param insteadOf an address of the same channel that has stopped working.
     */
    suspend fun openLive(source: Source, channel: Channel, convert: Boolean = false, insteadOf: String? = null): String {
        closeLeftOpen(source)
        return openChannels.open(
            key(channel, convert),
            OpenChannels.Tuner(
                open = { ask(source) { liveUrl(it, channel, convert) } },
                close = { api(source.kind).closeLive(source, it) },
            ),
            insteadOf,
        ) ?: throw IOException("${source.name} couldn't open ${channel.displayName}.")
    }

    /** [channel] for the player, for one viewing. It is opened when the player gets to it. */
    fun stream(source: Source, channel: Channel): ServedStream = object : ServedStream {
        private var last: String? = null

        override val converts get() = true

        override suspend fun open(converted: Boolean, afresh: Boolean): ServedStream.Opened {
            val url = openLive(source, channel, converted, insteadOf = last.takeIf { afresh })
            last = url
            return ServedStream.Opened(url)
        }
    }

    private val tidied = HashSet<Long>()
    private val tidying = Mutex()

    /**
     * Closes what an earlier run of the app left open on [source]. An app that is swiped away, or
     * crashes, has no time to do that itself, and the server holds a tuner for it until it is told.
     */
    private suspend fun closeLeftOpen(source: Source) = tidying.withLock {
        if (!tidied.add(source.id)) return@withLock
        val left = withContext(Dispatchers.IO) { notes.of(source.id).open }
        if (left.isEmpty()) return@withLock
        left.forEach { api(source.kind).closeLive(source, it) }
        withContext(Dispatchers.IO) { notes.change(source.id) { it.copy(open = it.open - left) } }
    }

    /** The same for every server. For when the app starts: somebody else may be waiting for a tuner. */
    suspend fun closeLeftOpen() = sources.enabled().filter { it.kind.isMediaServer }.forEach { closeLeftOpen(it) }

    /**
     * Gives back a server's tuners and ends the login, because the user is removing it. That goes
     * on by itself: the server may be long gone, and nobody should have to wait to find that out.
     */
    fun signOut(source: Source) {
        _signedOut.update { it - source.id }
        scope.launch {
            openChannels.closeAll(source.id)
            api(source.kind).signOut(source)
        }
    }

    private companion object {
        const val TAG = "MediaServers"
        const val LOOK_AGAIN_MILLIS = 60_000L

        /** How long a film waits for the server to say where its intro and subtitles are. */
        const val ANSWER_MILLIS = 4_000L
    }
}
