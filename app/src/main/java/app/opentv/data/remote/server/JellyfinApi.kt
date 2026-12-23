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
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.Nearby
import app.opentv.data.remote.server.JellyfinJson.TICKS_PER_MILLI
import app.opentv.data.remote.server.JellyfinJson.child
import app.opentv.data.remote.server.JellyfinJson.children
import app.opentv.data.remote.server.JellyfinJson.fields
import app.opentv.data.remote.server.JellyfinJson.flag
import app.opentv.data.remote.server.JellyfinJson.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/**
 * Client for a Jellyfin or an Emby server.
 *
 * Jellyfin was made from Emby and most of its web API is still the same, so one class does for
 * both. They differ in what a few things are called, in Emby putting the user's id in the address,
 * and in where they keep skip times. Each place that matters asks [JellyfinServer.isEmby].
 *
 * ## Play sessions
 *
 * To the server, one viewing of one title is a play session. The address of anything it converts,
 * and of every live channel, has the session's id in it ([sessionId] reads it out), and [report]
 * has to be given that id: it is how the server knows which conversion to end, and which tuner to
 * let go of, when the viewer stops. A file played as it is has no session of the server's, so for
 * that any id will do, as long as it stays the same from START to STOP.
 */
class JellyfinApi(
    private val http: OkHttpClient,
    private val device: ServerDevice,
    /** Kinds of video this device can't show, by the names a server uses (`mpeg2video`). */
    private val undecodable: () -> Set<String> = { emptySet() },
) : MediaServerApi {

    /**
     * Signing in from another device: the user types [code] into Jellyfin where they are already
     * signed in. [secret] is what this device asks about the code with. It is as good as a login
     * once the code is approved, so it is never shown or kept.
     */
    data class QuickConnect(val code: String, val secret: String)

    /** Nobody approved the code in time. A new one is needed: see [quickConnectStart]. */
    class QuickConnectExpiredException(cause: Throwable? = null) :
        Exception("That code has expired. Get a new one and try again.", cause)

    /** Something this app had the server open, and what a later [report] has to say about it. */
    private class Opened(
        val itemId: String,
        val versionId: String?,
        val liveStreamId: String?,
        val converted: Boolean,
    )

    private val web = JellyfinHttp(http, device)
    private val lists = JellyfinLists(web)

    /** What was opened, by play session. Only the latest: most titles are played as they are and never asked about. */
    private val opened = object : LinkedHashMap<String, Opened>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Opened>) = size > 50
    }

    // ---- Finding a server and signing in -----------------------------------------------------

    /** The servers of this [kind] on the home network, as they answer. */
    fun nearby(kind: SourceKind): Flow<Nearby> = JellyfinNearby.ask(kind)

    /**
     * Turns what someone typed (`192.168.1.5`, `nas.local:8096`, an address copied from a browser)
     * into the address of the server that answers there, with no trailing slash.
     */
    suspend fun findServer(kind: SourceKind, typed: String): String = JellyfinAddress(http, device).find(kind, typed)

    /** Signs in with a name and password. The password goes to the server and nowhere else. */
    suspend fun signIn(kind: SourceKind, baseUrl: String, username: String, password: String): ServerLogin {
        val server = signedOut(kind, baseUrl)
        val answer = try {
            web.post(
                server,
                server.url("Users", "AuthenticateByName"),
                buildJsonObject {
                    put("Username", username.trim())
                    put("Pw", password)
                },
            )
        } catch (e: ServerSignInException) {
            throw ServerSignInException("Wrong username or password.", e)
        } catch (e: JellyfinException) {
            if (e.code != 403) throw e
            throw ServerSignInException("The server won't let this user sign in. The account may be locked or switched off.", e)
        }
        return login(server, answer)
    }

    /** Whether this Jellyfin server offers Quick Connect. Its owner can switch it off, and Emby has none. */
    suspend fun quickConnectAvailable(baseUrl: String): Boolean {
        val server = signedOut(SourceKind.JELLYFIN, baseUrl)
        val answer = orNull { web.get(server, server.url("QuickConnect", "Enabled")) }
        return (answer as? JsonPrimitive)?.booleanOrNull == true
    }

    /** Asks for a code to show. Then call [quickConnectPoll] every few seconds. */
    suspend fun quickConnectStart(baseUrl: String): QuickConnect {
        val server = signedOut(SourceKind.JELLYFIN, baseUrl)
        val url = server.url("QuickConnect", "Initiate")
        val answer = try {
            // Older servers took this as a GET.
            unlessMissing(server, now = { web.post(server, url) }, before = { web.get(server, url) })
        } catch (e: ServerSignInException) {
            throw JellyfinException("Quick Connect is switched off on this server. Sign in with a username and password.", e)
        }
        val code = answer.fields.text("Code")
        val secret = answer.fields.text("Secret")
        if (code == null || secret == null) throw JellyfinException("The server didn't give a code. Sign in with a username and password.")
        return QuickConnect(code, secret)
    }

    /**
     * The login, once the code has been approved; null while it hasn't.
     *
     * @throws QuickConnectExpiredException when the server has given up on the code.
     */
    suspend fun quickConnectPoll(baseUrl: String, secret: String): ServerLogin? {
        val server = signedOut(SourceKind.JELLYFIN, baseUrl)
        val state = try {
            web.get(server, server.url("QuickConnect", "Connect", query = mapOf("secret" to secret)))
        } catch (e: JellyfinException) {
            throw if (e.code == 404) QuickConnectExpiredException(e) else e
        }
        if (!state.fields.flag("Authenticated")) return null
        return login(
            server,
            web.post(server, server.url("Users", "AuthenticateWithQuickConnect"), buildJsonObject { put("Secret", secret) }),
        )
    }

    override suspend fun signOut(source: Source) {
        orNull {
            val server = signedIn(source)
            web.tell(server, "POST", server.url("Sessions", "Logout"))
        }
    }

    override suspend fun check(source: Source): String {
        val server = signedIn(source)
        val info = web.get(server, publicInfo(server)).fields
        web.get(server, if (server.isEmby) server.url("Users", server.userId.orEmpty()) else server.url("Users", "Me"))
        return info.text("ServerName") ?: source.name
    }

    private fun publicInfo(server: JellyfinServer): HttpUrl = server.url("System", "Info", "Public")

    private suspend fun login(server: JellyfinServer, answer: JsonElement): ServerLogin {
        val result = answer.fields
        val token = result.text("AccessToken")
            ?: throw JellyfinException("The server took the login but gave nothing to stay signed in with.")
        val user = result.child("User")
        // Only the public details have the server's name. Signing in shouldn't fail for want of it.
        val info = orNull { web.get(server, publicInfo(server)).fields }
        return ServerLogin(
            serverName = info.text("ServerName") ?: server.base.host,
            serverId = result.text("ServerId") ?: user.text("ServerId") ?: info.text("Id").orEmpty(),
            url = server.base.toString().trimEnd('/'),
            userId = user.text("Id"),
            userName = user.text("Name"),
            token = token,
        )
    }

    /** A server nobody has signed in to yet. */
    private fun signedOut(kind: SourceKind, baseUrl: String) = JellyfinServer(kind, address(baseUrl))

    private fun signedIn(source: Source): JellyfinServer {
        val userId = source.serverUserId?.ifBlank { null }
        val token = source.authToken?.ifBlank { null }
        // Emby has the user's id in most of its addresses. Jellyfin can tell the user by the token.
        if (token == null || (userId == null && source.kind == SourceKind.EMBY)) {
            throw ServerSignInException("Sign in to ${source.name} first.")
        }
        return JellyfinServer(source.kind, address(source.url), source.name, token, userId, source.userAgent)
    }

    private fun address(url: String): HttpUrl =
        url.toHttpUrlOrNull() ?: throw JellyfinException("\"$url\" is not a valid server address.")

    // ---- The library -------------------------------------------------------------------------

    override suspend fun libraries(source: Source): List<Category> = withContext(Dispatchers.IO) {
        val server = signedIn(source)
        val query = mapOf("includeExternalContent" to false)
        val views = unlessMissing(
            server,
            now = { web.get(server, server.url("UserViews", query = query + ("userId" to server.userId))) },
            before = { user -> web.get(server, server.url("Users", user, "Views", query = query)) },
        )
        buildList {
            for (view in lists.rows(server, views).mapNotNull { it.fields }) {
                val id = view.text("Id") ?: continue
                val name = view.text("Name") ?: continue
                // Not a library but something a plugin fetches from the internet.
                if (view.text("Type") == "Channel") continue
                val kinds = when (view.text("CollectionType")?.lowercase()) {
                    "movies" -> listOf(StreamKind.MOVIE)
                    "tvshows" -> listOf(StreamKind.SERIES)
                    // A library of films and shows together has no type, and neither does a folder
                    // of anything else. What is in it tells them apart.
                    null, "unknown", "mixed" -> listOf(StreamKind.MOVIE, StreamKind.SERIES).filter { lists.holds(server, id, it) }
                    else -> emptyList()
                }
                for (kind in kinds) add(Category(id = id, sourceId = source.id, name = name, kind = kind, sortIndex = size))
            }
        }
    }

    /**
     * Every film, and where the user left the ones they have started. A film that isn't among
     * [ServerPage.watched] has not been watched, or no longer counts as watched.
     */
    override suspend fun movies(source: Source, library: Category): ServerPage<Movie> = withContext(Dispatchers.IO) {
        val server = signedIn(source)
        val made = JellyfinRows(server, source.id)
        val watched = ArrayList<ServerWatch>()
        val films = lists.readAll(server, { lists.titles(server, library.id, StreamKind.MOVIE, it) }) { row, _ ->
            made.movie(row, library.id)?.also { made.watch(row)?.let(watched::add) }
        }
        ServerPage(films, watched)
    }

    override suspend fun series(source: Source, library: Category): ServerPage<Series> = withContext(Dispatchers.IO) {
        val server = signedIn(source)
        val made = JellyfinRows(server, source.id)
        ServerPage(
            lists.readAll(server, { lists.titles(server, library.id, StreamKind.SERIES, it) }) { row, _ ->
                made.series(row, library.id)
            },
        )
    }

    /** Every episode the server has, with the same meaning of [ServerPage.watched] as in [movies]. */
    override suspend fun episodes(source: Source, seriesId: String): ServerPage<Episode> = withContext(Dispatchers.IO) {
        val server = signedIn(source)
        val made = JellyfinRows(server, source.id)
        val watched = ArrayList<ServerWatch>()
        val found = lists.readAll(server, { lists.episodes(server, seriesId, it) }) { row, _ ->
            made.episode(row, seriesId)?.also { made.watch(row)?.let(watched::add) }
        }
        ServerPage(made.numbered(found), watched)
    }

    override suspend fun showsInProgress(source: Source): List<String> = withContext(Dispatchers.IO) {
        val server = signedIn(source)
        val started = unlessMissing(
            server,
            now = { web.get(server, lists.started(server, server.url("UserItems", "Resume"))) },
            before = { user -> web.get(server, lists.started(server, server.url("Users", user, "Items", "Resume"))) },
        )
        val next = web.get(server, lists.nextUp(server))
        (lists.rows(server, started) + lists.rows(server, next)).mapNotNull { it.fields.text("SeriesId") }.distinct()
    }

    // ---- Playing -----------------------------------------------------------------------------

    /**
     * Skip times, subtitle files, and an address the server converts at. To play that address,
     * give [report] the session id that is in it: see [sessionId].
     */
    override suspend fun playback(source: Source, itemId: String): ServerPlayback = withContext(Dispatchers.IO) {
        val server = signedIn(source)
        coroutineScope {
            // Nice to have. Older Jellyfin servers don't know the question.
            val skips = async { orNull { skips(server, itemId) }.orEmpty() }
            val answer = web.post(
                server,
                server.url("Items", itemId, "PlaybackInfo"),
                JellyfinPlayback.request(server, live = false, convert = true),
            ).fields
            val media = JellyfinRows.version(itemId, answer)
            val converted = JellyfinPlayback.convertedUrl(server, media)
            val session = converted?.let { sessionId(it) } ?: answer.text("PlaySessionId")
            if (session != null) remember(session, Opened(itemId, media.text("Id"), liveStreamId = null, converted = converted != null))
            ServerPlayback(
                skips = skips.await().ifEmpty { JellyfinPlayback.marks(media) },
                subtitles = JellyfinPlayback.subtitles(server, itemId, media),
                convertedUrl = converted,
            )
        }
    }

    private suspend fun skips(server: JellyfinServer, itemId: String): List<ServerSkip> =
        if (server.isEmby) {
            JellyfinPlayback.marks(web.get(server, server.url("Users", server.userId.orEmpty(), "Items", itemId)).fields)
        } else {
            JellyfinPlayback.segments(web.get(server, server.url("MediaSegments", itemId)).fields)
        }

    override fun downloadUrl(source: Source, streamUrl: String): String {
        // Played from /Videos/<id>/stream.mkv.
        val path = streamUrl.toHttpUrlOrNull()?.pathSegments ?: return streamUrl
        val id = path.getOrNull(path.lastIndexOf("Videos") + 1)?.takeIf { "Videos" in path } ?: return streamUrl
        return signedIn(source).url("Items", id, "Download").toString()
    }

    /** The server knows how long the title is, so [durationMillis] isn't passed on. */
    override suspend fun report(
        source: Source,
        itemId: String,
        sessionId: String,
        event: ServerEvent,
        positionMillis: Long,
        durationMillis: Long,
    ) {
        val server = signedIn(source)
        val session = synchronized(opened) { opened[sessionId] }
        val version = session?.versionId
            ?: synchronized(opened) { opened.values.lastOrNull { it.itemId == itemId } }?.versionId
            ?: itemId.takeUnless { server.isEmby }
        val url = when (event) {
            ServerEvent.START -> server.url("Sessions", "Playing")
            ServerEvent.PROGRESS, ServerEvent.PAUSE -> server.url("Sessions", "Playing", "Progress")
            ServerEvent.STOP -> server.url("Sessions", "Playing", "Stopped")
        }
        val body = buildJsonObject {
            put("ItemId", itemId)
            version?.let { put("MediaSourceId", it) }
            put("PlaySessionId", sessionId)
            // On a STOP this is what lets go of the tuner.
            session?.liveStreamId?.let { put("LiveStreamId", it) }
            put("PositionTicks", positionMillis.coerceAtLeast(0) * TICKS_PER_MILLI)
            if (event != ServerEvent.STOP) {
                put("CanSeek", session?.liveStreamId == null)
                put("IsPaused", event == ServerEvent.PAUSE)
                put("IsMuted", false)
                put("PlayMethod", if (session?.converted == true) "Transcode" else "DirectPlay")
            }
            if (server.isEmby && event == ServerEvent.PROGRESS) put("EventName", "TimeUpdate")
            if (server.isEmby && event == ServerEvent.PAUSE) put("EventName", "Pause")
        }
        web.tell(server, "POST", url, body)
        if (event == ServerEvent.STOP) synchronized(opened) { opened.remove(sessionId) }
    }

    override suspend fun setWatched(source: Source, itemId: String, watched: Boolean) {
        val server = signedIn(source)
        val method = if (watched) "POST" else "DELETE"
        unlessMissing(
            server,
            now = { web.tell(server, method, server.url("UserPlayedItems", itemId, query = mapOf("userId" to server.userId))) },
            before = { user -> web.tell(server, method, server.url("Users", user, "PlayedItems", itemId)) },
        )
    }

    private fun remember(session: String, what: Opened) = synchronized(opened) { opened[session] = what }

    // ---- Live TV -----------------------------------------------------------------------------

    override suspend fun liveChannels(source: Source): List<Channel> = withContext(Dispatchers.IO) {
        val server = signedIn(source)
        val made = JellyfinRows(server, source.id)
        ifAllowed { lists.readAll(server, { lists.channels(server, it) }, read = made::channel) }
    }

    override suspend fun programmes(
        source: Source,
        feedId: Long,
        fromUtcMillis: Long,
        toUtcMillis: Long,
    ): List<Programme> = withContext(Dispatchers.IO) {
        val server = signedIn(source)
        val made = JellyfinRows(server, source.id)
        ifAllowed {
            lists.readAll(server, { lists.guide(server, fromUtcMillis, toUtcMillis, it) }, JellyfinLists.GUIDE_PAGE) { row, _ ->
                made.programme(row, feedId)
            }
        }.distinctBy { it.epgChannelId to it.startUtcMillis }
    }

    /**
     * Opening a channel can take seconds. Don't cancel this while it does: the server goes on
     * regardless and keeps the tuner, and only its answer says which one there is to give back.
     */
    override suspend fun liveUrl(source: Source, channel: Channel, convert: Boolean): String? {
        val server = signedIn(source)
        val id = channel.cmd?.removePrefix(JellyfinRows.LIVE_COMMAND)?.ifBlank { null } ?: channel.streamId
        val unwanted = undecodable()
        val request = JellyfinPlayback.request(server, live = true, convert = convert, unwanted, sound = channel.radio)
        val answer = tuning(server, channel) { web.post(server, server.url("Items", id, "PlaybackInfo"), request).fields }
        val session = answer.text("PlaySessionId")
        // Not allowed, too many streams at once, or nothing this app could play.
        if (answer.text("ErrorCode") != null) return null
        var media = answer.children("MediaSources").firstOrNull() ?: return null
        // Told to open the channel, the server should have. If it only said how to, that is next.
        if (media.flag("RequiresOpening") && media.text("LiveStreamId") == null) {
            val how = JellyfinPlayback.open(server, id, session, media, convert, unwanted, sound = channel.radio)
            media = tuning(server, channel) { web.post(server, server.url("LiveStreams", "Open"), how).fields }
                .child("MediaSource") ?: return null
        }
        val stream = media.text("LiveStreamId")
        val url = JellyfinPlayback.liveUrl(server, id, session, media, convert, sound = channel.radio)
        if (url == null) {
            orNull { close(server, stream, session) }
            return null
        }
        val converted = JellyfinPlayback.convertedUrl(server, media) == url
        (sessionId(url) ?: session)?.let { remember(it, Opened(id, media.text("Id"), stream, converted)) }
        return url
    }

    override suspend fun closeLive(source: Source, url: String) {
        val session = sessionId(url)
        val known = session?.let { synchronized(opened) { opened[it] } }
        orNull {
            // The conversion has to end as well, and saying that playing has stopped does both.
            if (known?.converted == true) report(source, known.itemId, session, ServerEvent.STOP, 0, 0)
            else close(signedIn(source), known?.liveStreamId ?: url.toHttpUrlOrNull()?.value("LiveStreamId"), session)
        }
        synchronized(opened) { opened.remove(session) }
    }

    private suspend fun close(server: JellyfinServer, liveStreamId: String?, session: String?) {
        if (liveStreamId == null) return
        // Emby wants to know the session as well. Jellyfin has no use for it.
        val query = mapOf("liveStreamId" to liveStreamId, "playSessionId" to session.takeIf { server.isEmby })
        web.tell(server, "POST", server.url("LiveStreams", "Close", query = query))
    }

    /** Puts the usual reason a channel won't open into words. The server itself only says that something went wrong. */
    private suspend fun <T> tuning(server: JellyfinServer, channel: Channel, open: suspend () -> T): T = try {
        open()
    } catch (e: JellyfinException) {
        if (e.code != 500) throw e
        throw JellyfinException("${server.name} couldn't open ${channel.displayName}. Its tuners may all be in use.", e, e.code)
    }

    /** Nothing, rather than an error, from a server with no Live TV or for a user who may not watch it. */
    private suspend fun <T> ifAllowed(read: suspend () -> List<T>): List<T> = try {
        read()
    } catch (e: JellyfinException) {
        if (e.code == 403 || e.code == 404) emptyList() else throw e
    }

    // ---- Plumbing ----------------------------------------------------------------------------

    /**
     * Jellyfin has moved a few things over the years, mostly out from under `/Users/<id>`. An
     * older server only has them in the old place, and Emby still does.
     */
    private suspend fun <T> unlessMissing(server: JellyfinServer, now: suspend () -> T, before: suspend (userId: String) -> T): T {
        if (server.isEmby) return before(server.userId.orEmpty())
        return try {
            now()
        } catch (e: JellyfinException) {
            if (e.code != 404 && e.code != 405) throw e
            before(server.userId.orEmpty())
        }
    }

    /** For what is only nice to have: null if it goes wrong. A cancelled coroutine still stops. */
    private suspend fun <T> orNull(attempt: suspend () -> T): T? = try {
        attempt()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        /** The server's play session in an address from [playback] or [liveUrl], to give to [report]. Null if it has none. */
        fun sessionId(url: String): String? = url.toHttpUrlOrNull()?.value("PlaySessionId")

        /** A query parameter whichever way it is written: the servers aren't consistent about capitals. */
        private fun HttpUrl.value(name: String): String? =
            queryParameterNames.firstOrNull { it.equals(name, ignoreCase = true) }?.let { queryParameter(it) }?.ifBlank { null }
    }
}
