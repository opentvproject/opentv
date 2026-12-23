/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import app.opentv.data.model.Category
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Client for Plex, written from the API description at developer.plex.tv.
 *
 * Two parties answer here. plex.tv knows the user's account: it links this device to it, and says
 * which servers the account can use and where they are. Everything else comes from the user's own
 * server. Each has a token of its own, and is only ever sent that one.
 *
 * What the caller can make of a failure:
 *
 * - [ServerSignInException]: the token was refused.
 * - [IOException]: nothing answered, or the address belongs to another server now. [findAgain] may
 *   know where the server went.
 * - [PlexException]: it did answer, but not with what was asked for. The message says why.
 *
 * Requests don't say which version of the API they are written for. A server then answers the way
 * it did before there were versions, so old and new ones alike; what changed since isn't used here.
 */
class PlexApi(
    http: OkHttpClient,
    private val device: ServerDevice,
    private val plexTv: String = "https://plex.tv",
    private val plexClients: String = "https://clients.plex.tv",
) : MediaServerApi {

    /**
     * Follows no redirects. OkHttp takes an `Authorization` header off a request that is sent on to
     * another host, but it knows nothing of Plex's own header and would pass the token along.
     */
    private val web = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    // ---- The account, at plex.tv ----

    /**
     * Starts linking this device to a Plex account. The user types [PlexLink.code] at plex.tv/link
     * on any device, while the app asks [pollLink] about once a second whether they have. Plex can
     * also give out a "strong" code, but that one is far too long to type.
     */
    suspend fun startLink(): PlexLink = withContext(Dispatchers.IO) {
        val request = request(under(plexTv, "api", "v2", "pins").build()).post(NOTHING).build()
        val pin = PlexJson.parse(ask(PLEX_TV, request)) ?: throw unreadable(PLEX_TV)
        PlexLink(
            id = pin.text("id") ?: throw unreadable(PLEX_TV),
            code = pin.text("code") ?: throw unreadable(PLEX_TV),
            expiresInSeconds = pin.int("expiresIn")?.takeIf { it > 0 } ?: LINK_SECONDS,
        )
    }

    /**
     * The account's token once the code has been typed in, or null while it hasn't. Throws
     * [PlexLinkExpiredException] when it is too late and a new code is needed. Any other failure,
     * such as plex.tv not answering for a moment, is no reason to stop asking.
     */
    suspend fun pollLink(link: PlexLink): String? = withContext(Dispatchers.IO) {
        val url = under(plexTv, "api", "v2", "pins", link.id).addQueryParameter("code", link.code).build()
        val reply = send(PLEX_TV, request(url).build())
        // plex.tv forgets a code that has run out.
        if (reply.code == 404 || reply.code == 410) throw PlexLinkExpiredException()
        val pin = PlexJson.parse(accepted(PLEX_TV, reply)) ?: throw unreadable(PLEX_TV)
        val token = pin.text("authToken")
        if (token == null && pin.int("expiresIn")?.let { it <= 0 } == true) throw PlexLinkExpiredException()
        token
    }

    /** The servers this account can use: its own and any shared with it. */
    suspend fun servers(accountToken: String): List<PlexServer> = withContext(Dispatchers.IO) {
        val url = under(plexClients, "api", "v2", "resources")
            .addQueryParameter("includeHttps", "1")
            .addQueryParameter("includeRelay", "1")
            .addQueryParameter("includeIPv6", "1")
            .build()
        val rows = PlexJson.parseList(ask(PLEX_TV, request(url, accountToken).build())) ?: throw unreadable(PLEX_TV)
        rows.mapNotNull(::server)
    }

    /** Null for the account's other devices: phones, players and so on are in the same list. */
    private fun server(row: PlexJson): PlexServer? {
        if (row.text("provides").orEmpty().split(',').none { it.trim() == "server" }) return null
        val id = row.text("clientIdentifier") ?: return null
        return PlexServer(
            name = row.text("name") ?: "Plex",
            id = id,
            accessToken = row.text("accessToken") ?: return null,
            owned = row.flag("owned"),
            connections = row.list("connections").mapNotNull { connection ->
                PlexConnection(
                    uri = connection.text("uri") ?: return@mapNotNull null,
                    protocol = connection.text("protocol").orEmpty(),
                    address = connection.text("address").orEmpty(),
                    port = connection.int("port") ?: DEFAULT_PORT,
                    local = connection.flag("local"),
                    relay = connection.flag("relay"),
                )
            },
            httpsRequired = row.flag("httpsRequired"),
        )
    }

    /** Finds the best address [server] can be reached on from here, and returns all there is to save about it. */
    suspend fun connect(accountToken: String, server: PlexServer): ServerLogin = withContext(Dispatchers.IO) {
        val looking = async { withTimeoutOrNull(PERSON_MILLIS) { person(accountToken) } }
        val url = addressOf(server)
        val person = looking.await()
        ServerLogin(
            serverName = server.name,
            serverId = server.id,
            url = url,
            userId = person?.text("id"),
            userName = person?.let { it.text("friendlyName") ?: it.text("title") ?: it.text("username") },
            token = server.accessToken,
            accountToken = accountToken,
        )
    }

    /**
     * Looks up where a saved server is now, and the token it takes now, for when it stops answering
     * or refuses the one it was given. Null when it can't be found: it is switched off, it was taken
     * away from the account, or plex.tv can't be reached either.
     *
     * What comes back can be the same as what was saved, if the server was only away for a moment:
     * try it once, and don't look again straight after. Throws [ServerSignInException] when plex.tv
     * refuses the account itself. Then nothing but linking it again will help.
     */
    suspend fun findAgain(source: Source): Source? = withContext(Dispatchers.IO) {
        val account = source.accountToken?.takeIf { it.isNotBlank() } ?: return@withContext null
        val id = source.serverId?.takeIf { it.isNotBlank() } ?: return@withContext null
        try {
            servers(account).firstOrNull { it.id == id }
                ?.let { source.copy(url = addressOf(it), authToken = it.accessToken) }
        } catch (e: IOException) {
            null
        } catch (e: PlexException) {
            null
        }
    }

    /**
     * The best address that really leads to [server]. Every one is asked who it is, and not only to
     * see whether it is up: 192.168.1.50 is one machine at home and another at a friend's house. No
     * token goes along with the question, so a stranger learns nothing from it.
     */
    private suspend fun addressOf(server: PlexServer): String {
        val starting = AtomicBoolean()
        val found = PlexConnections.choose(PlexConnections.inOrder(server)) { address ->
            try {
                val reply = send(server.name, request(under(address, "identity").build()).build())
                if (reply.code == 503) starting.set(true)
                val identity = PlexJson.parse(reply.body)?.child("MediaContainer")
                reply.code == 200 && identity?.text("machineIdentifier") == server.id
            } catch (e: IOException) {
                false
            }
        }
        return found ?: throw if (starting.get()) startingUp(server.name) else unreachable(server.name)
    }

    /** Whose account it is, to show in the settings. Not knowing is no reason to fail a sign-in. */
    private suspend fun person(accountToken: String): PlexJson? = try {
        PlexJson.parse(ask(PLEX_TV, request(under(plexTv, "api", "v2", "user").build(), accountToken).build()))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    // ---- The user's server ----

    override suspend fun check(source: Source): String = withContext(Dispatchers.IO) {
        val about = container(source, under(source.url).build())
        val id = about.text("machineIdentifier")
        if (id != null && !source.serverId.isNullOrBlank() && id != source.serverId) {
            throw IOException("Another Plex server answers at the address of ${source.label}.")
        }
        about.text("friendlyName") ?: source.label
    }

    override suspend fun libraries(source: Source): List<Category> = withContext(Dispatchers.IO) {
        // More than anybody has, in one page.
        val list = container(source, under(source.url, "library", "sections").build(), start = 0, size = PAGE_SIZE)
        list.list("Directory").mapIndexedNotNull { index, section ->
            val id = section.text("key") ?: return@mapIndexedNotNull null
            val kind = when (section.text("type")) {
                "movie" -> StreamKind.MOVIE
                "show" -> StreamKind.SERIES
                else -> return@mapIndexedNotNull null
            }
            // "None" is the agent of a library that isn't looked up online.
            val unmatched = section.text("agent").orEmpty().endsWith(".none")
            if (kind == StreamKind.MOVIE && unmatched && !holdsFilms(source, id)) return@mapIndexedNotNull null
            Category(id = id, sourceId = source.id, name = section.text("title") ?: id, kind = kind, sortIndex = index)
        }
    }

    /**
     * Whether an unmatched library has films in it. Plex files home videos and other loose clips
     * under the same type as films, and tells them apart only on the items.
     */
    private suspend fun holdsFilms(source: Source, libraryId: String): Boolean {
        val page = container(source, contents(source, libraryId, FILM), start = 0, size = 1)
        val first = page.list("Metadata").firstOrNull() ?: return false
        return (first.text("subtype") ?: page.text("subtype")) != "clip"
    }

    /** [ServerPage.watched] names only the films this user has started or finished. */
    override suspend fun movies(source: Source, library: Category): ServerPage<Movie> = withContext(Dispatchers.IO) {
        val rows = PlexRows(source)
        everyRow(source, contents(source, library.id, FILM)) { row, _ -> rows.movie(row, library.id) }
    }

    override suspend fun series(source: Source, library: Category): ServerPage<Series> = withContext(Dispatchers.IO) {
        val rows = PlexRows(source)
        val all = everyRow(source, contents(source, library.id, SHOW)) { row, _ -> rows.series(row, library.id) }
        // A show's row adds up what was watched of its episodes, which isn't a state of its own.
        all.copy(watched = emptyList())
    }

    /** [ServerPage.watched] names only the episodes this user has started or finished. */
    override suspend fun episodes(source: Source, seriesId: String): ServerPage<Episode> = withContext(Dispatchers.IO) {
        val rows = PlexRows(source)
        // The whole show in one list, where going by season would be a call for each.
        val url = under(source.url, "library", "metadata", seriesId, "allLeaves").build()
        val all = everyRow(source, url) { row, page -> rows.episode(row, page, seriesId) }
        all.copy(items = PlexRows.numbered(all.items))
    }

    /** From the list behind "On Deck": episodes left part-way, and the next one of each show that was begun. */
    override suspend fun showsInProgress(source: Source): List<String> = withContext(Dispatchers.IO) {
        container(source, under(source.url, "library", "onDeck").build(), start = 0, size = ON_DECK).list("Metadata")
            .filter { it.text("type") == "episode" }
            .mapNotNull { it.text("grandparentRatingKey") }
            .distinct()
    }

    override suspend fun playback(source: Source, itemId: String): ServerPlayback = withContext(Dispatchers.IO) {
        val url = under(source.url, "library", "metadata", itemId).addQueryParameter("includeMarkers", "1").build()
        val item = container(source, url).list("Metadata").firstOrNull() ?: throw refusal(source.label, 404)
        PlexRows(source).playback(item).copy(convertedUrl = convertedUrl(source, itemId))
    }

    /**
     * Where the server converts a title while it plays. What is already H.264 and AAC is passed on as
     * it is and the rest becomes that, at 1080 lines or fewer, because nearly every device plays it.
     *
     * The server isn't asked beforehand whether it will. Once it has been asked and has decided to
     * convert a title, it may refuse to hand out the file itself, and most files play as they are.
     */
    private fun convertedUrl(source: Source, itemId: String): String =
        under(source.url, "video", ":", "transcode", "universal", "start.m3u8")
            .addQueryParameter("path", "/library/metadata/$itemId")
            .addQueryParameter("protocol", "hls")
            .addQueryParameter("directPlay", "0")
            .addQueryParameter("directStream", "1")
            .addQueryParameter("directStreamAudio", "1")
            .addQueryParameter("subtitles", "auto")
            .addQueryParameter("videoResolution", "1920x1080")
            .addQueryParameter("transcodeSessionId", UUID.randomUUID().toString())
            // The server has no idea what this app can play, and won't convert without knowing.
            .addQueryParameter("X-Plex-Client-Profile-Name", "generic")
            .addQueryParameter("X-Plex-Client-Profile-Extra", CONVERT_TO)
            .build().toString()

    override fun downloadUrl(source: Source, streamUrl: String): String =
        streamUrl.toHttpUrlOrNull()?.newBuilder()?.setQueryParameter("download", "1")?.build()?.toString() ?: streamUrl

    /** Best sent at every change and about every ten seconds in between, as Plex asks of its players. */
    override suspend fun report(
        source: Source,
        itemId: String,
        sessionId: String,
        event: ServerEvent,
        positionMillis: Long,
        durationMillis: Long,
    ) = withContext(Dispatchers.IO) {
        val url = under(source.url, ":", "timeline")
            .addQueryParameter("ratingKey", itemId)
            .addQueryParameter("key", "/library/metadata/$itemId")
            .addQueryParameter(
                "state",
                when (event) {
                    ServerEvent.START, ServerEvent.PROGRESS -> "playing"
                    ServerEvent.PAUSE -> "paused"
                    ServerEvent.STOP -> "stopped"
                },
            )
            .addQueryParameter("time", positionMillis.coerceAtLeast(0).toString())
            .apply { if (durationMillis > 0) addQueryParameter("duration", durationMillis.toString()) }
            .build()
        tell(source, "POST", url, sessionId)
    }

    override suspend fun setWatched(source: Source, itemId: String, watched: Boolean) = withContext(Dispatchers.IO) {
        val url = under(source.url, ":", if (watched) "scrobble" else "unscrobble")
            .addQueryParameter("identifier", "com.plexapp.plugins.library")
            .addQueryParameter("key", itemId)
            .build()
        tell(source, "PUT", url)
    }

    // ---- Asking, and making sense of the answer ----

    /** Everything of one kind in a library. */
    private fun contents(source: Source, libraryId: String, type: Int): HttpUrl =
        under(source.url, "library", "sections", libraryId, "all")
            .addQueryParameter("type", type.toString())
            // The ids at IMDb and TMDB, which a list leaves out unless asked.
            .addQueryParameter("includeGuids", "1")
            .build()

    /**
     * Reads a list of any length, a page at a time. [read] turns a row into a [T], or leaves it out
     * with null.
     *
     * The total a server gives is a hint, not something to count on. It can be missing, a page can
     * be shorter than was asked for, and a server is free to ignore paging and send the whole list
     * every time. What always ends the reading is a page with nothing new on it.
     */
    private suspend fun <T : Any> everyRow(
        source: Source,
        url: HttpUrl,
        read: (row: PlexJson, page: PlexJson) -> T?,
    ): ServerPage<T> {
        val items = ArrayList<T>()
        val watched = ArrayList<ServerWatch>()
        val seen = HashSet<String>()
        var start = 0
        do {
            val page = container(source, url, start, PAGE_SIZE)
            val rows = page.list("Metadata")
            val fresh = rows.filter { row -> row.text("ratingKey")?.let(seen::add) == true }
            for (row in fresh) {
                items += read(row, page) ?: continue
                PlexRows.watch(row)?.let { watched += it }
            }
            start += rows.size
            val total = page.int("totalSize")
            // A full page may have more behind it even when the total says otherwise.
            val atTheEnd = rows.size < PAGE_SIZE && total != null && start >= total
            val gotEverything = rows.size > PAGE_SIZE
        } while (fresh.isNotEmpty() && !atTheEnd && !gotEverything)
        return ServerPage(items, watched)
    }

    /**
     * One answer from the user's server. All of them come wrapped in a `MediaContainer`. Asking for a
     * list takes a [size], for that many rows from [start] on: without one the server may cut it short.
     */
    private suspend fun container(source: Source, url: HttpUrl, start: Int = 0, size: Int? = null): PlexJson {
        val request = request(url, source.authToken)
        if (size != null) {
            request.header("X-Plex-Container-Start", start.toString())
            request.header("X-Plex-Container-Size", size.toString())
        }
        return PlexJson.parse(ask(source.label, request.build()))?.child("MediaContainer") ?: throw unreadable(source.label)
    }

    /**
     * Sends the server a change. The [verb] is the documented one; servers older than that
     * documentation were sent all of these as GET, so one that doesn't know the verb is asked that way.
     */
    private suspend fun tell(source: Source, verb: String, url: HttpUrl, sessionId: String? = null) {
        val request = request(url, source.authToken)
        if (sessionId != null) request.header("X-Plex-Session-Identifier", sessionId)
        var reply = send(source.label, request.method(verb, NOTHING).build())
        if (reply.code in UNKNOWN_VERB) reply = send(source.label, request.get().build())
        accepted(source.label, reply)
    }

    /** An address under [base]. Each piece of the path is encoded, so an id can't lead anywhere else. */
    private fun under(base: String, vararg path: String): HttpUrl.Builder {
        val root = base.toHttpUrlOrNull() ?: throw IOException("The address saved for this Plex server isn't a valid one.")
        return root.newBuilder().apply { path.forEach { addPathSegment(it) } }
    }

    /** The start of every request. This is the one place a token goes out from, so it is also where one is held back. */
    private fun request(url: HttpUrl, token: String? = null): Request.Builder {
        if (!token.isNullOrBlank() && !PlexConnections.mayCarryToken(url)) {
            throw PlexException(
                "OpenTV won't sign in to Plex at ${url.host}: it isn't on your own network, and the connection isn't encrypted.",
            )
        }
        val request = Request.Builder().url(url).header("Accept", "application/json")
        ServerAuth.headers(SourceKind.PLEX, token, device).forEach { (name, value) -> request.header(name, value) }
        return request
    }

    private class Reply(val code: Int, val body: String)

    /** Sends a request and returns what a good answer has in it. Anything else is thrown. */
    private suspend fun ask(who: String, request: Request): String = accepted(who, send(who, request))

    private fun accepted(who: String, reply: Reply): String =
        if (reply.code in 200..299) reply.body else throw refusal(who, reply.code)

    /**
     * Sends a request and reads the whole answer. When the caller gives up, this closes the
     * connection and returns at once, even in the middle of a name lookup, which can't be stopped.
     */
    private suspend fun send(who: String, request: Request): Reply = try {
        suspendCancellableCoroutine { waiting ->
            val call = web.newCall(request)
            waiting.invokeOnCancellation { call.cancel() }
            Dispatchers.IO.asExecutor().execute {
                waiting.resumeWith(runCatching { call.execute().use { Reply(it.code, it.body?.string().orEmpty()) } })
            }
        }
    } catch (e: IOException) {
        throw unreachable(who, e)
    }

    // ---- What to say when it goes wrong ----

    private fun refusal(who: String, code: Int): Exception = when (code) {
        // 498 is how plex.tv says a token has run out.
        401, 498 -> ServerSignInException("$who no longer accepts this sign-in. To link your Plex account again, go to Settings, then Providers.")
        403 -> PlexException("$who doesn't allow this account to do that.")
        404 -> PlexException("$who doesn't have that any more.")
        503 -> if (who != PLEX_TV) startingUp(who) else PlexException("plex.tv isn't available right now. Try again later.")
        else -> PlexException("$who answered with an error ($code).")
    }

    private fun startingUp(who: String) = PlexException("$who is still starting up. Try again in a minute.")

    private fun unreadable(who: String) = PlexException("$who sent an answer OpenTV couldn't read.")

    private fun unreachable(who: String, cause: IOException? = null): IOException = when {
        // Still a timeout to whoever catches it, because the app has other words for one.
        cause is InterruptedIOException -> SocketTimeoutException("$who took too long to answer.").apply { initCause(cause) }
        who == PLEX_TV -> IOException("Couldn't reach plex.tv. Check the internet connection.", cause)
        else -> IOException("Couldn't reach $who. Check that it is switched on and connected to the network.", cause)
    }

    private val Source.label: String get() = name.ifBlank { SOME_SERVER }

    private companion object {
        const val PLEX_TV = "plex.tv"
        const val SOME_SERVER = "The Plex server"
        const val DEFAULT_PORT = 32400

        /** For when plex.tv doesn't say how long a code lasts. */
        const val LINK_SECONDS = 900

        /** How long a sign-in waits for the account's name. */
        const val PERSON_MILLIS = 5_000L

        /** Plex's numbers for the kinds of title. */
        const val FILM = 1
        const val SHOW = 2

        const val PAGE_SIZE = 200
        const val ON_DECK = 30

        const val CONVERT_TO =
            "add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container=mpegts&videoCodec=h264&audioCodec=aac)"

        /** Not found, not allowed, not implemented. */
        val UNKNOWN_VERB = setOf(404, 405, 501)

        val NOTHING = ByteArray(0).toRequestBody()
    }
}

/** A sign-in that waits for somebody to type [code] at plex.tv/link. */
data class PlexLink(val id: String, val code: String, val expiresInSeconds: Int)

/** Plex answered, but not with what was asked for. The message is fit to show. */
open class PlexException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Nobody typed the code in time. [PlexApi.startLink] gives a new one. */
class PlexLinkExpiredException : PlexException("This code has expired. Get a new one to link your Plex account.")
