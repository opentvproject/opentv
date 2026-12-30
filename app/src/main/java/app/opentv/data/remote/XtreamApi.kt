/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.data.parser.GuideAddresses
import android.util.Log
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.StreamKind
import app.opentv.data.parser.RadioMarks
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okio.ByteString.Companion.decodeHex

/**
 * Client for the Xtream Codes "player API".
 *
 * ## Why this is hand-rolled instead of using typed `@Serializable` models
 *
 * Xtream panels are not a standard. Different builds return the same field as a number, a
 * quoted number, an empty string, `null`, or omit it entirely — and `stream_id` in particular
 * flips between `12345` and `"12345"` depending on the panel. Strict deserialisation into a
 * data class means one unusual field aborts the parse of the *entire* catalogue, which the
 * user experiences as "the app won't load my channels" with no way to diagnose it.
 *
 * So we read [JsonElement] defensively and coerce. Every accessor below tolerates the wrong
 * type and returns null rather than throwing. Ugly; correct.
 */
class XtreamApi(
    private val http: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {

    /**
     * @param refused the panel turned the credentials down (HTTP 401/403, or `auth: 0`) — asking
     *   again, or category by category, will only be turned down again.
     * @param notOffered the panel has no such action (a 404 from an address that otherwise
     *   answers): for a movie or series list that means the account has none, not a failure.
     */
    class XtreamException(
        message: String,
        cause: Throwable? = null,
        val refused: Boolean = false,
        val notOffered: Boolean = false,
    ) : Exception(message, cause)

    /** Verifies credentials and returns the account's expiry, if the panel reports one. */
    suspend fun authenticate(source: Source): AccountInfo = withContext(Dispatchers.IO) {
        val body = getJson(source, action = null).jsonObject
        val userInfo = body["user_info"]?.jsonObjectOrNull
            ?: throw XtreamException("The server did not return account information.")

        val status = userInfo["status"].asStringOrNull
        if (status != null && !status.equals("Active", ignoreCase = true)) {
            throw XtreamException("This account is $status.")
        }
        if (userInfo["auth"].asIntOrNull == 0) {
            throw XtreamException("Username or password rejected by the server.")
        }

        AccountInfo(
            username = userInfo["username"].asStringOrNull,
            expiryMillis = userInfo["exp_date"].asLongOrNull?.times(1000),
            maxConnections = userInfo["max_connections"].asIntOrNull,
            activeConnections = userInfo["active_cons"].asIntOrNull,
            timezone = body["server_info"]?.jsonObjectOrNull?.get("timezone").asStringOrNull,
        )
    }

    suspend fun liveCategories(source: Source): List<Category> =
        categories(source, "get_live_categories", StreamKind.LIVE, vod = false)

    suspend fun movieCategories(source: Source): List<Category> =
        categories(source, "get_vod_categories", StreamKind.MOVIE, vod = true)

    suspend fun seriesCategories(source: Source): List<Category> =
        categories(source, "get_series_categories", StreamKind.SERIES, vod = true)

    private suspend fun categories(
        source: Source,
        action: String,
        kind: StreamKind,
        vod: Boolean,
    ): List<Category> = withContext(Dispatchers.IO) {
        // Live keeps its long-standing reading (anything but an array is no rows): it works for
        // every panel users have, and live TV is not the place to try a new parser out.
        val body = getJson(source, action)
        val rows = if (vod) vodListRows(body, action) else body.arrayOrEmpty
        rows.mapIndexedNotNull { index, element ->
            val obj = element.jsonObjectOrNull ?: return@mapIndexedNotNull null
            val id = obj["category_id"].asStringOrNull ?: return@mapIndexedNotNull null
            Category(
                id = id,
                sourceId = source.id,
                name = obj["category_name"].asStringOrNull ?: id,
                kind = kind,
                sortIndex = index,
            )
        }
    }

    suspend fun liveStreams(source: Source): List<Channel> = withContext(Dispatchers.IO) {
        val channels = ArrayList<Channel>()
        var index = -1
        eachRow(source, "get_live_streams", categoryId = null, rowsOf = { it.arrayOrEmpty }) { element ->
            index++
            val obj = element.jsonObjectOrNull ?: return@eachRow
            val streamId = obj["stream_id"].asStringOrNull ?: return@eachRow
            val name = obj["name"].asStringOrNull ?: return@eachRow
            channels += Channel(
                sourceId = source.id,
                streamId = streamId,
                name = name,
                categoryId = obj["category_id"].asStringOrNull,
                logoUrl = obj["stream_icon"].asStringOrNull?.takeIf { it.isNotBlank() },
                // epg_channel_id is what joins to XMLTV; it is frequently blank, in which
                // case the channel simply has no guide rather than the guide being broken.
                epgChannelId = obj["epg_channel_id"].asStringOrNull?.takeIf { it.isNotBlank() },
                tvArchive = obj["tv_archive"].asIntOrNull == 1,
                tvArchiveDays = obj["tv_archive_duration"].asIntOrNull ?: 0,
                number = obj["num"].asIntOrNull,
                streamUrl = liveStreamUrl(source, streamId),
                sortIndex = obj["num"].asIntOrNull ?: index,
                radio = RadioMarks.isRadioStream(obj["stream_type"].asStringOrNull),
            )
        }
        channels
    }

    /**
     * The movie list — the whole catalogue, or one category of it when [categoryId] is given.
     *
     * The per-category form exists because some panels time out, run out of memory or answer
     * with nothing when asked for every title at once, yet answer category by category; see
     * [app.opentv.data.repo.fetchVodList].
     */
    suspend fun movies(source: Source, categoryId: String? = null): List<Movie> =
        ArrayList<Movie>().also { all -> movies(source, categoryId) { all += it } }

    /** The same list in parts, as it comes in. All of a large provider's films are too much for a small device's memory. */
    suspend fun movies(source: Source, categoryId: String?, onPart: suspend (List<Movie>) -> Unit) =
        titles(source, "get_vod_streams", categoryId, onPart) { obj ->
            // A row with no id cannot be played — there is nothing to put in its URL.
            val streamId = (obj["stream_id"] ?: obj["id"]).asStringOrNull ?: return@titles null
            val name = obj.titleOrNull() ?: return@titles null
            val extension = obj["container_extension"].asStringOrNull?.takeIf { it.isNotBlank() }
            Movie(
                sourceId = source.id,
                streamId = streamId,
                name = name,
                categoryId = obj["category_id"].asStringOrNull,
                posterUrl = obj["stream_icon"].asStringOrNull?.takeIf { it.isNotBlank() },
                rating = obj["rating"].asDoubleOrNull,
                year = obj["year"].asIntOrNull,
                plot = obj["plot"].asStringOrNull,
                durationSeconds = obj["duration_secs"].asIntOrNull,
                containerExtension = extension,
                streamUrl = vodStreamUrl(source, streamId, extension),
                addedMillis = obj["added"].asLongOrNull?.times(1000) ?: 0L,
                // Rich metadata is best-effort here: the streams list carries it on some panels
                // and not others. Whatever is missing is back-filled from get_vod_info on the
                // first detail open. See asBackdropUrl for the array-or-string handling.
                backdropUrl = obj.asBackdropUrl("movie_image", "cover_big"),
                cast = obj["cast"].asStringOrNull ?: obj["actors"].asStringOrNull,
                director = obj["director"].asStringOrNull,
                genre = obj["genre"].asStringOrNull,
                tmdbId = obj["tmdb_id"].asStringOrNull ?: obj["tmdb"].asStringOrNull,
            )
        }

    /** The series list, whole or for one category. Same contract as [movies]. */
    suspend fun series(source: Source, categoryId: String? = null): List<Series> =
        ArrayList<Series>().also { all -> series(source, categoryId) { all += it } }

    /** As with films, in parts. */
    suspend fun series(source: Source, categoryId: String?, onPart: suspend (List<Series>) -> Unit) =
        titles(source, "get_series", categoryId, onPart) { obj ->
            // Most panels say series_id; a few reuse the plain "id" the info call takes.
            val seriesId = (obj["series_id"] ?: obj["id"]).asStringOrNull ?: return@titles null
            val name = obj.titleOrNull() ?: return@titles null
            Series(
                sourceId = source.id,
                seriesId = seriesId,
                name = name,
                categoryId = obj["category_id"].asStringOrNull,
                posterUrl = obj["cover"].asStringOrNull?.takeIf { it.isNotBlank() },
                rating = obj["rating"].asDoubleOrNull,
                year = obj["year"].asIntOrNull ?: obj["releaseDate"].asStringOrNull?.take(4)?.toIntOrNull(),
                plot = obj["plot"].asStringOrNull,
                addedMillis = obj["last_modified"].asLongOrNull?.times(1000) ?: 0L,
                // get_series carries most of this inline on the majority of panels; anything
                // missing is back-filled from get_series_info on the first detail open.
                backdropUrl = obj.asBackdropUrl("cover_big", "cover"),
                cast = obj["cast"].asStringOrNull ?: obj["actors"].asStringOrNull,
                genre = obj["genre"].asStringOrNull,
                tmdbId = obj["tmdb_id"].asStringOrNull ?: obj["tmdb"].asStringOrNull,
            )
        }

    /** The films or series of a list, handed over [ROWS_AT_A_TIME] at a time. What [read] gives null for is left out. */
    private suspend fun <T : Any> titles(
        source: Source,
        action: String,
        categoryId: String?,
        onPart: suspend (List<T>) -> Unit,
        read: (JsonObject) -> T?,
    ) = withContext(Dispatchers.IO) {
        var part = ArrayList<T>()
        var kept = 0
        var dropped = 0
        try {
            eachRow(source, action, categoryId, rowsOf = { vodListRows(it, action) }) { element ->
                val title = element.jsonObjectOrNull?.let(read)
                if (title == null) {
                    dropped++
                    return@eachRow
                }
                kept++
                part += title
                if (part.size == ROWS_AT_A_TIME) {
                    onPart(part)
                    part = ArrayList()
                }
            }
        } catch (e: XtreamException) {
            // A panel without this action has nothing of this kind for the account.
            if (!e.notOffered) throw e
        }
        if (part.isNotEmpty()) onPart(part)
        logDropped(action, dropped, kept)
    }

    /**
     * Episode list for one series.
     *
     * `episodes` is an object keyed by season number whose values are arrays — except on some
     * panels, where it is an array of arrays, and on others where a season with a single
     * episode collapses to a bare object. All three shapes are handled, and episodes that come
     * without a number are given one ([EpisodeNumbers]).
     */
    suspend fun episodes(source: Source, seriesId: String): List<Episode> =
        withContext(Dispatchers.IO) {
            val body = seriesPayload(source, seriesId, episodes = true)
            val episodesNode = body.jsonObjectOrNull?.get("episodes") ?: return@withContext emptyList()

            val seasonBuckets: List<Pair<Int?, JsonElement>> = when (episodesNode) {
                is JsonObject -> episodesNode.entries.map { it.key.toIntOrNull() to it.value }
                is JsonArray -> episodesNode.mapIndexed { index, value -> index to value }
                else -> emptyList()
            }

            val episodes = seasonBuckets.flatMap { (seasonHint, bucket) ->
                episodeItems(bucket).mapNotNull { element ->
                    val obj = element.jsonObjectOrNull ?: return@mapNotNull null
                    val episodeId = obj["id"].episodeIdOrNull ?: return@mapNotNull null
                    val info = obj["info"].jsonObjectOrNull
                    val extension = obj["container_extension"].asStringOrNull
                        ?.takeIf { it.isNotBlank() }
                    Episode(
                        sourceId = source.id,
                        seriesId = seriesId,
                        episodeId = episodeId,
                        season = obj["season"].asIntOrNull ?: seasonHint ?: 1,
                        episodeNumber = EpisodeNumbers.read(obj["episode_num"].asStringOrNull),
                        title = obj["title"].asStringOrNull ?: "Episode",
                        plot = info?.get("plot").asStringOrNull,
                        durationSeconds = info?.get("duration_secs").asIntOrNull,
                        stillUrl = info?.get("movie_image").asStringOrNull?.takeIf { it.isNotBlank() },
                        streamUrl = seriesStreamUrl(source, episodeId, extension),
                    )
                }
            }
            EpisodeNumbers.completed(episodes)
        }

    /**
     * Rich metadata for a single movie, from `get_vod_info`'s `info` object.
     *
     * The streams list ([movies]) is deliberately lightweight; the heavy fields (backdrop art,
     * cast, director, genre) live behind this per-title call, which the detail screen makes lazily
     * on open. Every field is best-effort — a panel that omits `info` entirely yields null, not an
     * error, so the caller can fall back to whatever the list already had.
     */
    suspend fun movieInfo(source: Source, streamId: String): VodInfo? = withContext(Dispatchers.IO) {
        val body = moviePayload(source, streamId) ?: return@withContext null
        val info = body.jsonObjectOrNull?.get("info").jsonObjectOrNull ?: return@withContext null
        VodInfo(
            backdropUrl = info.asBackdropUrl("movie_image", "cover_big"),
            cast = info["cast"].asStringOrNull ?: info["actors"].asStringOrNull,
            director = info["director"].asStringOrNull,
            genre = info["genre"].asStringOrNull,
            tmdbId = info["tmdb_id"].asStringOrNull ?: info["tmdb"].asStringOrNull,
            plot = info["plot"].asStringOrNull ?: info["description"].asStringOrNull,
            rating = info["rating"].asDoubleOrNull,
            year = info["year"].asIntOrNull ?: info["releasedate"].asStringOrNull?.take(4)?.toIntOrNull(),
            durationSeconds = info["duration_secs"].asIntOrNull,
        )
    }

    /**
     * Rich metadata for a single series, from `get_series_info`'s `info` object. Same contract as
     * [movieInfo]; series carry no director. When [episodes] is requested at the same time,
     * both readers use the same response and parse just the part they need.
     */
    suspend fun seriesInfo(
        source: Source, seriesId: String, previewScope: CoroutineScope? = null,
    ): SeriesInfo? = withContext(Dispatchers.IO) {
        val body = runCatching {
            seriesPayload(source, seriesId, previewScope = previewScope)
        }.getOrNull() ?: return@withContext null
        val info = body.jsonObjectOrNull?.get("info").jsonObjectOrNull ?: return@withContext null
        SeriesInfo(
            backdropUrl = info.asBackdropUrl("cover_big", "cover"),
            cast = info["cast"].asStringOrNull ?: info["actors"].asStringOrNull,
            genre = info["genre"].asStringOrNull,
            tmdbId = info["tmdb_id"].asStringOrNull ?: info["tmdb"].asStringOrNull,
            plot = info["plot"].asStringOrNull ?: info["description"].asStringOrNull,
            rating = info["rating"].asDoubleOrNull,
            year = info["year"].asIntOrNull ?: info["releaseDate"].asStringOrNull?.take(4)?.toIntOrNull(),
        )
    }

    /**
     * The provider's XMLTV guide, ready to download.
     *
     * [prevDays] and [nextDays] are how much guide to ask the panel for. The panel's own
     * default is one day either way, which is less than the app's guide window shows, so
     * they are asked for explicitly rather than left to chance.
     */
    fun guideDownload(
        source: Source,
        prevDays: Int? = null,
        nextDays: Int? = null,
        /** One of the provider's guide addresses (see [GuideAddresses]); null for the first. */
        address: String? = null,
    ): GuideDownload {
        val url = (address ?: GuideAddresses.split(source.epgUrl).firstOrNull())?.toHttpUrlOrNull()
            ?: xmltvUrl(source, prevDays, nextDays)
        return GuideDownload(http, request(source, url))
    }

    // ---- URL construction ----------------------------------------------------------------

    fun liveStreamUrl(source: Source, streamId: String): String =
        "${root(source)}/live/${source.username}/${source.password}/$streamId.${source.liveFormat.extension}"

    fun vodStreamUrl(source: Source, streamId: String, extension: String?): String =
        "${root(source)}/movie/${source.username}/${source.password}/$streamId.${extension ?: "mp4"}"

    fun seriesStreamUrl(source: Source, episodeId: String, extension: String?): String =
        "${root(source)}/series/${source.username}/${source.password}/$episodeId.${extension ?: "mp4"}"

    /**
     * How the addresses of this provider's channels, films, episodes and archive begin, always in
     * the same order. What follows is the part that belongs to one title.
     */
    fun addressPrefixes(source: Source): List<String> = listOf("live", "movie", "series", "timeshift")
        .map { "${root(source)}/$it/${source.username}/${source.password}/" }

    /**
     * Catch-up / archive stream for a past programme. Uses the widely-supported path form
     * `/timeshift/{user}/{pass}/{durationMinutes}/{yyyy-MM-dd:HH-mm}/{streamId}.ts`, which returns a
     * seekable MPEG-TS just like a recording.
     *
     * The start time is written on the **provider's** clock, not the device's. The panel
     * stores its archive as `/tv_archive/{stream_id}/YYYY-MM-DD:HH-mm.ts` and looks that name
     * up against its own timezone, so a device in São Paulo asking a Paris panel for "19:00"
     * would be asking for a recording from three hours earlier — the wrong programme, or none
     * at all. The panel's zone comes from its `server_info` and is kept on the source; when
     * nothing says otherwise, the device's own zone is used, which is what the app did
     * before and is right whenever the two agree.
     */
    fun catchupUrl(source: Source, streamId: String, startUtcMillis: Long, durationMinutes: Int): String {
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd:HH-mm", java.util.Locale.US)
            .apply { timeZone = zoneOf(source.timezone) }
            .format(java.util.Date(startUtcMillis))
        val minutes = durationMinutes.coerceAtLeast(1)
        return "${root(source)}/timeshift/${source.username}/${source.password}/$minutes/$stamp/$streamId.ts"
    }

    companion object {
        /**
         * One of the panel's scripts (`player_api.php`, `xmltv.php`) under the server address.
         *
         * The script goes *under* the address, not at the root of its host: some panels sit
         * behind a reverse proxy at `http://host:8080/iptv`, and their API is then
         * `http://host:8080/iptv/player_api.php`. Replacing the path, as this once did, asked
         * the host root instead and got a 404 for a perfectly good login. Any query or
         * fragment left on the address is dropped; the caller adds its own.
         */
        fun endpointUrl(server: String, file: String): HttpUrl? {
            val base = server.trim().toHttpUrlOrNull() ?: return null
            return base.newBuilder()
                .query(null)
                .fragment(null)
                .addPathSegment(file)
                .build()
        }

        /**
         * The zone a provider's clock runs on.
         *
         * Java's own list of zones is the only map there is from the name a panel reports to
         * an offset, so that is what we use. A name Java does not know falls back to the
         * device's zone rather than to UTC: guessing UTC would be worse than the old
         * behaviour, which at least agreed with the viewer whenever the provider was local.
         */
        fun zoneOf(id: String?): java.util.TimeZone {
            val name = id?.trim().orEmpty()
            if (name.isEmpty()) return java.util.TimeZone.getDefault()
            if (!java.util.TimeZone.getAvailableIDs().contains(name)) return java.util.TimeZone.getDefault()
            return java.util.TimeZone.getTimeZone(name)
        }
    }

    private fun xmltvUrl(source: Source, prevDays: Int?, nextDays: Int?): HttpUrl =
        endpoint(source, "xmltv.php").newBuilder()
            .addQueryParameter("username", source.username.orEmpty())
            .addQueryParameter("password", source.password.orEmpty())
            .apply {
                // Asked for explicitly, because a panel only answers for the window it
                // generated — and for another one it answers with an empty body and no
                // error. Null leaves the panel's own default alone.
                if (prevDays != null) addQueryParameter("prev_days", prevDays.coerceAtLeast(0).toString())
                if (nextDays != null) addQueryParameter("next_days", nextDays.coerceAtLeast(0).toString())
            }
            .build()

    private fun endpoint(source: Source, file: String): HttpUrl =
        endpointUrl(source.url, file)
            ?: throw XtreamException("\"${AddressLogin.withoutLogin(source.url)}\" is not a valid server address.")

    /** The server address streams hang off, with no trailing slash, path prefix and all. */
    private fun root(source: Source): String = source.url.trimEnd('/')

    // ---- Plumbing ------------------------------------------------------------------------

    private fun episodeItems(bucket: JsonElement): List<JsonElement> = when (bucket) {
        is JsonArray -> bucket
        is JsonObject -> listOf(bucket)
        else -> emptyList()
    }

    private fun hasEpisodes(body: JsonElement): Boolean {
        val buckets = when (val data = body.jsonObjectOrNull?.get("episodes")) {
            is JsonObject -> data.values
            is JsonArray -> data
            else -> return false
        }
        return buckets.any { bucket ->
            episodeItems(bucket).any { it.jsonObjectOrNull?.get("id").episodeIdOrNull != null }
        }
    }

    // Opening a film cancels the poster's coroutine, but its synchronous
    // request may still be running. Share it until completion only. The
    // database already keeps successful metadata for subsequent visits.
    private val pendingMovies = mutableMapOf<Pair<Source, String>, CompletableDeferred<JsonElement?>>()

    private suspend fun moviePayload(source: Source, streamId: String): JsonElement? {
        val key = source to streamId
        val mine = CompletableDeferred<JsonElement?>()
        val call = synchronized(pendingMovies) { pendingMovies.getOrPut(key) { mine } }
        if (call !== mine) return call.await()
        try {
            val body = runCatching {
                getJson(source, "get_vod_info") { it.addQueryParameter("vod_id", streamId) }
            }.getOrNull()
            mine.complete(body)
            return body
        } finally {
            synchronized(pendingMovies) { pendingMovies.remove(key) }
        }
    }

    // Key by the entire source so that even a changed login is isolated.
    private class SeriesRead(val key: Pair<Source, String>) {
        val result = CompletableDeferred<JsonElement>()
        var episodesRequested = false
        var detailRequested = false
        var expiry: Job? = null
    }
    private val pendingSeries = mutableMapOf<Pair<Source, String>, SeriesRead>()
    private var preview: SeriesRead? = null

    // A viewer can read the synopsis before opening the show. Hand the same
    // response to the first episode and detail readers in either order.
    // Keep at most one completed preview
    // for 20 seconds or until its owner goes away, whichever comes first.
    private fun offerPreview(request: SeriesRead, scope: CoroutineScope) = synchronized(pendingSeries) {
        if (request.episodesRequested) return@synchronized
        preview?.expiry?.cancel()
        preview = request
        val expiry = scope.launch { delay(20_000L) }
        request.expiry = expiry
        expiry.invokeOnCompletion {
            synchronized(pendingSeries) { if (preview === request) preview = null }
        }
        Unit
    }

    private suspend fun seriesPayload(
        source: Source, seriesId: String, episodes: Boolean = false, previewScope: CoroutineScope? = null,
    ): JsonElement {
        val key = source to seriesId
        val mine = SeriesRead(key)
        val request = synchronized(pendingSeries) {
            val ready = preview?.takeIf { it.key == key && it.expiry?.isActive == true }
            // Some providers supply just a plot. An additional metadata read
            // can arrive after episodes even though both belong to this visit.
            val fresh = ready != null && (episodes && ready.episodesRequested ||
                !episodes && (ready.detailRequested || previewScope != null))
            if (fresh) ready?.expiry?.cancel()
            val call = ready?.takeUnless { fresh } ?: pendingSeries.getOrPut(key) { mine }
            if (episodes) call.episodesRequested = true
            else if (previewScope == null) call.detailRequested = true
            if (call.episodesRequested && call.detailRequested) call.expiry?.cancel()
            call
        }
        if (request !== mine) return request.result.await()
        val result = request.result

        // The synchronous IO already in progress can still serve the title page
        // if its preview goes away. Cancelling a reader must not cancel the call.
        try {
            val body = getJson(source, "get_series_info") { it.addQueryParameter("series_id", seriesId) }
            if (previewScope != null && currentCoroutineContext().isActive && hasEpisodes(body)) {
                offerPreview(request, previewScope)
            }
            result.complete(body)
            return body
        } catch (error: Throwable) {
            result.completeExceptionally(error)
            throw error
        } finally {
            synchronized(pendingSeries) { pendingSeries.remove(key) }
        }
    }

    private fun getJson(
        source: Source,
        action: String?,
        extra: (HttpUrl.Builder) -> Unit = {},
    ): JsonElement = answer(http, source, action, extra) { parsed(it.string()) }

    /**
     * Hands over the rows of a list one after the other, while the rest is still on its way. A large
     * provider sends 25 MB of films. In memory as a whole they took more than ten times that, and on a
     * television with little of it Android closes the app then, in the middle of a programme. (#236)
     *
     * Only a plain array can be read like that. It is what a panel is meant to send, and nearly all do.
     * Anything else has to be there as a whole before [rowsOf] can tell what its rows are.
     */
    @OptIn(ExperimentalSerializationApi::class)
    private suspend inline fun eachRow(
        source: Source,
        action: String,
        categoryId: String?,
        rowsOf: (JsonElement) -> List<JsonElement>,
        row: (JsonElement) -> Unit,
    ) {
        val inCategory = { url: HttpUrl.Builder ->
            if (categoryId != null) url.addQueryParameter("category_id", categoryId)
        }
        answer(lists, source, action, inCategory) { body ->
            if (body.isArray()) {
                val rows = orNoCatalogue {
                    json.decodeToSequence(body.byteStream(), JsonElement.serializer(), DecodeSequenceMode.ARRAY_WRAPPED).iterator()
                }
                while (orNoCatalogue { rows.hasNext() }) {
                    currentCoroutineContext().ensureActive()
                    row(orNoCatalogue { rows.next() })
                }
            } else {
                rowsOf(parsed(body.string())).forEach(row)
            }
        }
    }

    /** The rows are stored while they come in. On a slow device that may take longer than other requests are given. */
    private val lists: OkHttpClient by lazy { http.newBuilder().callTimeout(30, TimeUnit.MINUTES).build() }

    private fun parsed(text: String): JsonElement {
        if (text.isBlank()) throw XtreamException("The server returned an empty response.")
        return orNoCatalogue { json.parseToJsonElement(text) }
    }

    private inline fun <T> orNoCatalogue(read: () -> T): T = try {
        read()
    } catch (e: IOException) {
        // The connection, and not what came through it.
        throw e
    } catch (e: Exception) {
        // Panels behind a captive portal or Cloudflare return HTML here. Saying
        // "not valid JSON" is useless to a user; say what it probably means.
        throw XtreamException(
            "The server replied with something that is not a valid catalogue. " +
                "Check the address and port are correct.",
            e,
        )
    }

    /** Asks the panel, and lets [read] have its answer. Throws if it turns the request down. */
    private inline fun <T> answer(
        client: OkHttpClient,
        source: Source,
        action: String?,
        extra: (HttpUrl.Builder) -> Unit,
        read: (ResponseBody) -> T,
    ): T {
        val builder = endpoint(source, "player_api.php").newBuilder()
            .addQueryParameter("username", source.username.orEmpty())
            .addQueryParameter("password", source.password.orEmpty())
        if (action != null) builder.addQueryParameter("action", action)
        extra(builder)

        client.newCall(request(source, builder.build())).execute().use { response ->
            if (!response.isSuccessful) {
                // Only a 404 is worth a second request: it is the one code that means two
                // different things, and only the address itself can tell them apart.
                val rootStatus = if (response.code == 404) probeAddress(source) else null
                throw XtreamException(
                    describeHttpFailure(response.code, rootStatus),
                    refused = response.code == 401 || response.code == 403,
                    // The address answers but this action does not exist there. A 404 with the
                    // address down or unreachable is a dead provider, not a missing action.
                    notOffered = response.code == 404 && rootStatus != null && rootStatus < 500,
                )
            }
            return read(response.body)
        }
    }

    /**
     * Asks the bare address how it is doing, so a 404 can be told apart from a dead provider.
     *
     * A CDN in front of a panel that has gone down answers 404 for everything, which looks
     * exactly like a wrong address. The root of the same host says which it is: a server
     * error there means the provider is down and there is nothing for the user to fix.
     *
     * Null when the address could not be reached at all.
     */
    private fun probeAddress(source: Source): Int? = runCatching {
        val url = source.url.toHttpUrlOrNull() ?: return null
        http.newCall(request(source, url)).execute().use { it.code }
    }.getOrNull()

    private fun request(source: Source, url: HttpUrl): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", source.userAgent)
            .build()

    /**
     * Turns a failed request into a sentence that says what to do about it.
     *
     * @param rootStatus what the bare address answered, when it was asked. Null means it
     *   could not be reached, or that nobody asked (only a 404 is worth asking about).
     */
    internal fun describeHttpFailure(code: Int, rootStatus: Int? = null): String = when (code) {
        401, 403 -> "The server refused the request (HTTP $code). The username or password " +
            "may be wrong, or the provider may be blocking this app's User-Agent — try " +
            "changing it in the source's advanced settings."
        404 -> when {
            rootStatus == null -> "No Xtream API at that address (HTTP 404), and the address " +
                "itself could not be reached. Check the URL and port — and if the address is " +
                "right, the provider is probably down."
            rootStatus >= 500 -> "The provider's server is not answering (HTTP $rootStatus on " +
                "the address itself, HTTP 404 on its API). The panel appears to be down — " +
                "nothing to fix here; try again later or ask your provider."
            else -> "The address answers (HTTP $rootStatus), but there is no Xtream API on it " +
                "(HTTP 404). Check the URL and port — and note that a plain M3U playlist " +
                "belongs in the \"M3U playlist URL\" tab, not here."
        }
        405 -> "The server rejected the request method (HTTP 405). This usually means the " +
            "address points at a plain playlist rather than an Xtream panel."
        429 -> "The server is rate-limiting this device (HTTP 429). Try again shortly."
        in 500..599 -> "The provider's server is having problems (HTTP $code)."
        else -> "The server returned HTTP $code."
    }

    data class AccountInfo(
        val username: String?,
        val expiryMillis: Long?,
        val maxConnections: Int?,
        val activeConnections: Int?,
        val timezone: String?,
    )

    /**
     * Rich per-movie metadata from `get_vod_info`. Every field is nullable — the caller merges it
     * over the (possibly sparse) row it already has, only filling blanks. `plot`/`rating`/`year`/
     * `durationSeconds` are included because `get_vod_info` often carries a fuller version than the
     * streams list did.
     */
    data class VodInfo(
        val backdropUrl: String?,
        val cast: String?,
        val director: String?,
        val genre: String?,
        val tmdbId: String?,
        val plot: String?,
        val rating: Double?,
        val year: Int?,
        val durationSeconds: Int?,
    )

    /** Rich per-series metadata from `get_series_info`. Series have no director. See [VodInfo]. */
    data class SeriesInfo(
        val backdropUrl: String?,
        val cast: String?,
        val genre: String?,
        val tmdbId: String?,
        val plot: String?,
        val rating: Double?,
        val year: Int?,
    )
}

// ---- List shapes ---------------------------------------------------------------------------

/**
 * How many films or series are handed over at once. As many are stored in one go, after which every open page
 * that shows some of them reads its own again. With fewer at a time, that is most of the work.
 */
internal const val ROWS_AT_A_TIME = 4_000

/** What some panels put in front of their answer, to say that it is in UTF-8. */
private val UTF8_MARK = "efbbbf".decodeHex()

/**
 * Whether an array follows, in letters that can be read while they come in. That is UTF-8, which JSON is
 * always in, unless a panel says otherwise. Takes the [UTF8_MARK] away.
 */
private fun ResponseBody.isArray(): Boolean {
    val letters = contentType()?.charset() ?: Charsets.UTF_8
    if (letters != Charsets.UTF_8 && letters != Charsets.US_ASCII) return false
    val text = source()
    if (text.rangeEquals(0, UTF8_MARK)) text.skip(UTF8_MARK.size.toLong())
    val ahead = text.peek()
    while (!ahead.exhausted()) {
        when (ahead.readByte().toInt().toChar()) {
            ' ', '\t', '\r', '\n' -> continue
            '[' -> return true
            else -> return false
        }
    }
    return false
}

/** Field names panels have been seen to wrap a list in, instead of answering with the list. */
private val LIST_WRAPPER_KEYS = listOf("data", "result", "results", "items", "list", "streams", "movies", "series")

/** Fields only a row carries, never a wrapper or an error. */
private val ROW_ID_KEYS = listOf("stream_id", "series_id", "category_id")

/**
 * The rows of a movie or series list call, whatever shape the panel sent them in.
 *
 * The API says a list is a JSON array, and most panels agree. Some send an object keyed
 * "0", "1", … instead (a PHP array that lost its order on the way out), and some wrap the
 * array in an object such as `{"data": [...]}`. Reading only arrays turned both of those into
 * an empty list, which the app then reported as "this provider has no movies".
 *
 * What is not a list:
 * - the panel's account answer (`user_info`), which some panels send for an action the account
 *   does not include — that is "none of this kind", so it is an empty list, as it always was;
 *   unless it says `auth: 0`, which is the login being refused;
 * - an object with a truthy `error` (or a `message` beside `status: error`) — thrown;
 * - a bare value: the lenient parser reads an HTML error page as one long word — thrown.
 *
 * Live TV does not use this; it keeps reading anything but an array as no rows.
 */
internal fun vodListRows(body: JsonElement, action: String?): List<JsonElement> {
    if (body is JsonArray) return body.toList()
    // A bare null is how some panels say "nothing here".
    if (body is JsonNull) return emptyList()
    val obj = body as? JsonObject ?: throw XtreamApi.XtreamException(
        "The server replied with something that is not a valid catalogue. " +
            "Check the address and port are correct.",
    )
    if (obj.isEmpty()) return emptyList()

    // Wrappers first: a wrapped list may well sit beside an "error": false or a message.
    for (key in LIST_WRAPPER_KEYS) {
        (obj[key] as? JsonArray)?.let { return it.toList() }
        (obj[key] as? JsonObject)?.takeIf { inner -> inner.values.any { it is JsonObject } }
            ?.let { return vodListRows(it, action) }
    }

    obj["user_info"]?.jsonObjectOrNull?.let { userInfo ->
        if (userInfo["auth"].asIntOrNull == 0) {
            throw XtreamApi.XtreamException("Username or password rejected by the server.", refused = true)
        }
        return emptyList()
    }

    val error = obj["error"].truthyTextOrNull
        ?: obj["message"].asStringOrNull?.takeIf {
            obj["status"].asStringOrNull.equals("error", ignoreCase = true) ||
                obj["success"].asStringOrNull.equals("false", ignoreCase = true)
        }
    if (error != null) throw XtreamApi.XtreamException("The server refused the request: $error")
    // A falsy "error" beside nothing else is a panel saying "no error, and nothing to list".
    if (obj.keys.all { it in NON_ROW_KEYS }) return emptyList()

    // A list of one, collapsed to the bare row by the panel's serialiser.
    if (ROW_ID_KEYS.any { it in obj }) return listOf(obj)
    // Keyed by position: the rows are the values. Anything that is not an object is not a row.
    val rows = obj.values.filterIsInstance<JsonObject>()
    if (rows.isEmpty()) {
        throw XtreamApi.XtreamException(
            "The server answered ${action ?: "the request"} with something that is not a list.",
        )
    }
    return rows
}

/** Status fields a panel may send around (or instead of) a list. */
private val NON_ROW_KEYS = setOf("error", "message", "status", "success", "total", "count")

/**
 * An `error` field's text when it actually reports an error. Panels send `"error": false`,
 * `0`, `"0"`, `""` or `null` to mean "no error"; only something else counts.
 */
private val JsonElement?.truthyTextOrNull: String?
    get() = when (this) {
        null, is JsonNull -> null
        is JsonPrimitive -> content.trim().takeUnless {
            it.isEmpty() || it == "0" || it.equals("false", true) || it.equals("null", true)
        }?.let { if (it.equals("true", true)) "error" else it }
        is JsonObject -> if (isEmpty()) null else (this["message"].asStringOrNull ?: toString())
        is JsonArray -> if (isEmpty()) null else toString()
    }

/** A title's display name. Panels disagree on the field; "name" is the documented one. */
private fun JsonObject.titleOrNull(): String? =
    this["name"].asStringOrNull?.takeIf { it.isNotBlank() }
        ?: this["title"].asStringOrNull?.takeIf { it.isNotBlank() }
        ?: this["stream_display_name"].asStringOrNull?.takeIf { it.isNotBlank() }

/**
 * Says how many rows of a list were skipped, so a short catalogue can be explained from the
 * log instead of guessed at. Only rows with no id or no name of any kind are skipped.
 */
private fun logDropped(action: String, dropped: Int, kept: Int) {
    if (dropped > 0) Log.w("XtreamApi", "$action: skipped $dropped row(s) with no id or name, kept $kept")
}

// ---- Defensive JSON accessors ------------------------------------------------------------
// Every one of these returns null rather than throwing. See the class doc for why.

private val JsonElement?.jsonObjectOrNull: JsonObject?
    get() = this as? JsonObject

private val JsonElement.arrayOrEmpty: List<JsonElement>
    get() = (this as? JsonArray)?.toList() ?: emptyList()

private val JsonElement?.asPrimitiveOrNull: JsonPrimitive?
    get() = this as? JsonPrimitive

// A panel may use an integer or a string. The preview and the actual
// episode list must agree on which rows can supply a stream URL.
private val JsonElement?.episodeIdOrNull: String?
    get() = asPrimitiveOrNull?.takeIf { it.isString || it.content.toLongOrNull() != null }
        ?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" && it != "true" && it != "false" }

private val JsonElement?.asStringOrNull: String?
    get() = asPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotEmpty() && it != "null" }

/**
 * A field that is a plain URL string on some panels and a JSON array of URLs on others — which is
 * exactly how Xtream ships `backdrop_path`. Returns the first non-blank element of an array, or the
 * string itself otherwise. `asStringOrNull` already drops empties and literal "null".
 */
private val JsonElement?.firstStringOrNull: String?
    get() = when (this) {
        is JsonArray -> firstNotNullOfOrNull { it.asStringOrNull }
        else -> asStringOrNull
    }

/**
 * The best backdrop URL from an `info`/stream object: `backdrop_path` (array-aware) first, then the
 * given fallback keys (e.g. `movie_image`, `cover_big`) as plain strings. Keeps the array handling
 * in one place so [movies], [series], [movieInfo] and [seriesInfo] stay consistent.
 */
private fun JsonObject.asBackdropUrl(vararg fallbackKeys: String): String? {
    this["backdrop_path"].firstStringOrNull?.let { return it }
    this["backdrop"].firstStringOrNull?.let { return it }
    for (key in fallbackKeys) this[key].asStringOrNull?.takeIf { it.isNotBlank() }?.let { return it }
    return null
}

private val JsonElement?.asIntOrNull: Int?
    get() = asStringOrNull?.substringBefore('.')?.toIntOrNull()

private val JsonElement?.asLongOrNull: Long?
    get() = asStringOrNull?.substringBefore('.')?.toLongOrNull()

private val JsonElement?.asDoubleOrNull: Double?
    get() = asStringOrNull?.toDoubleOrNull()
