/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import android.util.Log
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Episode
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.StreamKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * A client for the Stalker / Ministra portal protocol (the "MAG box" middleware many panels speak).
 *
 * ## How it differs from Xtream
 * There is no username/password. A box identifies itself by a **MAC address** and does a **handshake**
 * that returns a short-lived **token**; every later call carries that token as a bearer. A channel's
 * real stream URL is not stable — the catalogue gives a `cmd` string, and the playable URL is minted
 * on demand by [createLink] at tune time. So [liveChannels] stores each channel's `cmd`; the playback
 * path resolves it just-in-time (see [app.opentv.data.repo.CatalogRepository.resolvePlaybackUrl]).
 *
 * ## Films and shows
 * They come a page at a time ([titles]), 10 or 14 to a page, and only by asking for every page is the
 * whole list to be had: [app.opentv.data.repo.portal.PortalLibrary] sees to that. Portals keep shows in
 * three different ways, which [episodes] tells apart. A film or an episode is stored under a
 * [PortalTitle], and [titleLink] asks for the address when it is about to play.
 *
 * ## Portal-path and MAC quirks
 * Portals expose the API under different paths (`/portal.php`, `/server/load.php`, `/stalker_portal/...`);
 * [endpoints] tries the common ones and the first that hands back a token wins, cached per source. The
 * MAC goes in a Cookie, URL-encoded, alongside a MAG-style STB User-Agent — the shape real boxes send.
 *
 * Blocking OkHttp calls wrapped in `withContext(Dispatchers.IO)`, matching [XtreamApi].
 */
class StalkerApi(
    private val http: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {

    class StalkerException(message: String, cause: Throwable? = null) : Exception(message, cause) {
        /** What kept the portal from being asked at all, if that was it. */
        val network: IOException? get() = generateSequence(cause) { it.cause }.filterIsInstance<IOException>().firstOrNull()
    }

    private data class Session(val token: String, val endpoint: HttpUrl, val expiresAt: Long)

    /** One live token per portal and box, so zapping doesn't re-handshake on every channel. */
    private val sessions = ConcurrentHashMap<List<Any?>, Session>()

    /** Changes with the address and the MAC, so that a portal that was edited isn't asked at its old address. */
    private val Source.box: List<Any?> get() = listOf(id, url, macAddress)

    /** Add-source test: proves the portal + MAC produce a token. Throws [StalkerException] if not. */
    suspend fun handshakeTest(source: Source) = withContext(Dispatchers.IO) {
        session(source, force = true)
        Unit
    }

    /**
     * Live categories ("genres") for the guide's rail, without the portal's own entry for all of them:
     * no channel is ever filed under it, and the rail has one too.
     */
    suspend fun liveCategories(source: Source): List<Category> = withContext(Dispatchers.IO) {
        val arr = callRetrying(source, type = "itv", action = "get_genres") as? JsonArray ?: return@withContext emptyList()
        arr.mapIndexedNotNull { index, element ->
            val o = element as? JsonObject ?: return@mapIndexedNotNull null
            val id = o.str("id")?.takeUnless { it == EVERYTHING } ?: return@mapIndexedNotNull null
            Category(
                id = id,
                sourceId = source.id,
                name = o.str("title") ?: id,
                kind = StreamKind.LIVE,
                sortIndex = index,
            )
        }
    }

    /** Every live channel. Each carries its `cmd`; the real URL is minted by [createLink] at play time. */
    suspend fun liveChannels(source: Source): List<Channel> = withContext(Dispatchers.IO) {
        val s = session(source)
        val js = callRetrying(source, type = "itv", action = "get_all_channels")
        // get_all_channels returns { js: { data: [ ... ] } }; some portals return the array directly.
        val data = when (js) {
            is JsonArray -> js
            is JsonObject -> js["data"] as? JsonArray ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        data.mapIndexedNotNull { index, element ->
            val o = element as? JsonObject ?: return@mapIndexedNotNull null
            val id = o.str("id") ?: return@mapIndexedNotNull null
            val name = o.str("name") ?: return@mapIndexedNotNull null
            val number = o.str("number")?.toIntOrNull()
            Channel(
                sourceId = source.id,
                streamId = id,
                name = name,
                categoryId = o.str("tv_genre_id"),
                logoUrl = o.str("logo")?.takeIf { it.isNotBlank() }?.let { absoluteLogo(s.endpoint, it) },
                epgChannelId = o.str("xmltv_id")?.takeIf { it.isNotBlank() },
                number = number,
                // Never played directly — a marker so nothing mistakes it for a real URL; [cmd] is
                // what gets resolved. Distinct per channel so de-dup/quality-grouping still works.
                streamUrl = "stalker://${source.id}/$id",
                cmd = o.str("cmd"),
                sortIndex = number ?: index,
            )
        }
    }

    /**
     * Mints the real, short-lived stream URL for a channel's [cmd].
     * @throws StalkerException with a message fit to show when the portal gives none.
     */
    suspend fun createLink(source: Source, cmd: String): String = withContext(Dispatchers.IO) {
        val js = callRetrying(source, type = "itv", action = "create_link") { b ->
            b.addQueryParameter("cmd", cmd)
            b.addQueryParameter("forced_storage", "0")
            b.addQueryParameter("disable_ad", "0")
        } as? JsonObject
        js?.str("cmd")?.let(::stripCmdPrefix)?.takeIf { "://" in it } ?: throw StalkerException(whyNoLink(js?.str("error")))
    }

    /** The words of a portal's own player for these are "Access denied", "File missing" and "Server error". */
    private fun whyNoLink(error: String?, what: String = "channel"): String = when (error) {
        "limit" -> "This account is already playing on as many devices as it allows. Stop one of them and try again."
        "access_denied" -> "This account doesn't include this $what."
        else -> "The portal has no stream for this $what right now. Try again in a moment."
    }

    // ---- Films and shows ---------------------------------------------------------------------

    /**
     * The categories of [shelf], without the portal's own entries for everything and for what is
     * still to come. Null if it has no such list.
     */
    suspend fun titleCategories(source: Source, shelf: PortalShelf): List<Category>? = withContext(Dispatchers.IO) {
        val listed = callRetrying(source, shelf.type, "get_categories") as? JsonArray
        listed?.filterIsInstance<JsonObject>()?.takeIf { it.isNotEmpty() }?.mapIndexedNotNull { index, o ->
            val id = o.text("id")?.takeUnless { it == EVERYTHING || it == TO_COME } ?: return@mapIndexedNotNull null
            Category(
                id = id,
                sourceId = source.id,
                name = o.text("title") ?: id,
                kind = if (shelf == PortalShelf.SHOWS) StreamKind.SERIES else StreamKind.MOVIE,
                sortIndex = index,
            )
        }
    }

    /**
     * One [page] of [shelf], newest first; the first is 1. Null if the portal gives none.
     * [category] is an id from [titleCategories].
     */
    suspend fun titles(source: Source, shelf: PortalShelf, page: Int, category: String = EVERYTHING): PortalPage? = withContext(Dispatchers.IO) {
        val list = list(source, shelf, page) { it.addQueryParameter("category", category) } ?: return@withContext null
        val rows = rows(source)
        PortalPage(list.total, list.perPage, list.entries.mapNotNull { rows.item(it, shelf) })
    }

    /**
     * The episodes of [show]. Empty if the portal has none.
     * @param shelves where to look for them, the likeliest first.
     */
    suspend fun episodes(source: Source, show: Series, shelves: List<PortalShelf>): List<Episode> = withContext(Dispatchers.IO) {
        for (shelf in shelves) seasons(source, show, shelf).ifEmpty { null }?.let { return@withContext it }
        // The oldest portals can't be asked about one show, only for all that have its name.
        val name = show.name.substringBefore(" / ")
        for (page in 1..MOST_RESULTS) {
            val list = list(source, PortalShelf.FILMS, page) { it.addQueryParameter("category", EVERYTHING).addQueryParameter("search", name) } ?: break
            list.entries.firstOrNull { it.text("id") == show.seriesId }
                ?.let { return@withContext rows(source).item(it, PortalShelf.FILMS)?.episodes.orEmpty() }
            if (page * list.perPage >= list.total) break
        }
        emptyList()
    }

    private fun seasons(source: Source, show: Series, shelf: PortalShelf): List<Episode> {
        val rows = rows(source)
        val showId = show.seriesId
        val found = within(source, shelf, showId) { it.yes("is_season") || it.yes("is_episode") || rows.numberedSeason(it, show, 0) != null }
        return found.orEmpty().flatMapIndexed { place, o ->
            rows.numberedSeason(o, show, place) ?: run {
                val id = o.text("id") ?: return@run emptyList()
                if (o.yes("is_episode")) return@run listOfNotNull(rows.episode(o, showId, seasonId = null, season = 1, place))
                val season = rows.seasonNumber(o, place)
                val listed = within(source, shelf, showId, id) { it.yes("is_episode") }
                    ?: throw StalkerException("The portal didn't list season $season.")
                listed.mapIndexedNotNull { i, e -> rows.episode(e, showId, id, season, i) }
            }
        }.distinctBy { it.episodeId }
    }

    /**
     * An address for one viewing of [title].
     * @throws StalkerException with a message fit to show when the portal gives none.
     */
    suspend fun titleLink(source: Source, title: PortalTitle): PortalLink = withContext(Dispatchers.IO) {
        val file = if (title.inFiles) file(source, title) else null
        val stored = if (file != null) file.text("cmd") else title.cmd
        val own = if (file != null) "/media/file_${file.text("id")}.mpg" else "/media/${title.id}.mpg"
        // Some films are on another server, whose address stands in the list. The portal may still
        // have to let the viewer in there, so it is asked first all the same.
        val elsewhere = stored?.let(::stripCmdPrefix)?.takeIf { "://" in it }
        val answer = when (val js = callRetrying(source, PortalShelf.FILMS.type, "create_link") { b ->
            b.addQueryParameter("cmd", if (stored == null || elsewhere != null) own else stored)
            b.addQueryParameter("series", title.number.toString())
            b.addQueryParameter("forced_storage", "")
            b.addQueryParameter("disable_ad", "0")
            b.addQueryParameter("download", "0")
        }) {
            // With an advertisement to play before it.
            is JsonArray -> js.filterIsInstance<JsonObject>().lastOrNull { it.text("type") != "ad" }
            else -> js as? JsonObject
        }
        val error = answer?.text("error")
        val link = answer?.text("cmd")?.let(::stripCmdPrefix)?.takeIf { error == null && "://" in it }
            ?: elsewhere?.takeUnless { error in REFUSALS }?.let { episodeAt(it, title.number) }
            ?: throw StalkerException(whyNoLink(error, if (title.number > 0) "episode" else "film"))
        val subtitles = (answer?.get("subtitles") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        PortalLink(link, subtitles.mapNotNull { o -> o.text("file")?.takeIf { "://" in it }?.let { PortalLink.Subtitle(it, o.text("lang")) } })
    }

    /** The file to play of those the portal has for [title]: the sharpest that every device can cope with. */
    private fun file(source: Source, title: PortalTitle): JsonObject? {
        val files = within(source, PortalShelf.FILMS, title.id, title.seasonId, title.episodeId) { it.yes("is_file") }.orEmpty()
        fun lines(o: JsonObject) = o.text("name")?.let { LINES.findAll(it).lastOrNull()?.value?.toIntOrNull() } ?: 0
        return files.filter { lines(it) <= FULL_HD }.maxByOrNull(::lines) ?: files.minByOrNull(::lines)
    }

    /** The episodes of a show on another server have the same address but for their number: "…/S02E01.mp4". */
    private fun episodeAt(url: String, number: Int): String? {
        if (number == 0) return url
        val place = EPISODE_IN_ADDRESS.find(url)?.groups?.get(1)?.range ?: return url.takeIf { number == 1 }
        return url.replaceRange(place, number.toString().padStart(2, '0'))
    }

    private class Listed(val total: Int, val perPage: Int, val entries: List<JsonObject>)

    private fun list(source: Source, shelf: PortalShelf, page: Int, what: (HttpUrl.Builder) -> Unit): Listed? {
        val js = callRetrying(source, shelf.type, "get_ordered_list") { b ->
            what(b)
            b.addQueryParameter("sortby", "added")
            b.addQueryParameter("p", page.toString())
        } as? JsonObject ?: return null
        val entries = (js["data"] as? JsonArray ?: return null).filterIsInstance<JsonObject>()
        val total = js.text("total_items")?.toIntOrNull() ?: entries.size
        // A first page with more to come is a full one, whatever the portal says fits on it.
        val full = entries.size.takeIf { page == 1 && it in 1 until total }
        return Listed(total, perPage = full ?: js.text("max_page_items")?.toIntOrNull() ?: entries.size, entries)
    }

    /**
     * What there is within a film, a show, a season or an episode: all pages of it. Null if the
     * portal gave no list, or one of something else: some don't know the question and answer with
     * all they have.
     */
    private fun within(
        source: Source,
        shelf: PortalShelf,
        titleId: String,
        seasonId: String? = null,
        episodeId: String? = null,
        belongs: (JsonObject) -> Boolean,
    ): List<JsonObject>? {
        val all = LinkedHashMap<String, JsonObject>()
        for (page in 1..MOST_PAGES) {
            val list = list(source, shelf, page) {
                it.addQueryParameter("movie_id", titleId)
                it.addQueryParameter("season_id", seasonId ?: "0")
                it.addQueryParameter("episode_id", episodeId ?: "0")
            }
            if (list == null || !list.entries.all(belongs)) return null
            val before = all.size
            list.entries.forEach { all.putIfAbsent(it.text("id") + "/" + it.text("name"), it) }
            // Some have the same page for every number.
            if (all.size == before || page * list.perPage >= list.total) break
        }
        return all.values.toList()
    }

    private fun rows(source: Source): PortalRows {
        val endpoint = session(source).endpoint
        return PortalRows(source) { absoluteLogo(endpoint, it) }
    }

    // ---- Session / handshake -----------------------------------------------------------------

    private fun session(source: Source, force: Boolean = false): Session {
        val now = System.currentTimeMillis()
        if (!force) sessions[source.box]?.let { if (it.expiresAt > now) return it }
        val mac = source.macAddress?.trim().orEmpty()
        if (mac.isEmpty()) throw StalkerException("This portal needs a MAC address (e.g. 00:1A:79:xx:xx:xx).")
        for (endpoint in endpoints(source)) {
            val hs = try {
                handshake(source, endpoint)
            } catch (e: IOException) {
                // Nobody there, so nobody at its other addresses either: those are on the same server.
                if (e is UnknownHostException || e is ConnectException || e is SocketTimeoutException || e is NoRouteToHostException) {
                    throw StalkerException(OUT_OF_REACH, e)
                }
                null
            }
            if (hs != null) {
                // Many portals won't serve itv data until get_profile is called with a full MAG
                // identity (device_id/signature) — that's what unlocks the ones that authenticate the
                // box rather than just accepting any MAC.
                runCatching { getProfile(source, endpoint, hs.token, hs.random) }
                return Session(hs.token, endpoint, now + TOKEN_TTL_MILLIS).also { sessions[source.box] = it }
            }
        }
        throw StalkerException("The portal didn't accept this MAC address, or the URL is wrong.")
    }

    private val renewing = ConcurrentHashMap<List<Any?>, Any>()

    /** A session in place of [spent]: a new one, unless another request that ran into the same has got one meanwhile. */
    private fun renewed(source: Source, spent: Session): Session = synchronized(renewing.getOrPut(source.box) { Any() }) {
        sessions[source.box]?.takeIf { it !== spent } ?: session(source, force = true)
    }

    private data class Handshake(val token: String, val random: String)

    private fun handshake(source: Source, endpoint: HttpUrl): Handshake? {
        val url = endpoint.newBuilder()
            .addQueryParameter("type", "stb")
            .addQueryParameter("action", "handshake")
            .addQueryParameter("token", "")
            .addQueryParameter("JsHttpRequest", "1-xml")
            .build()
        val js = (execute(source, url, token = null) as? JsonObject)?.obj("js") ?: return null
        val token = js.str("token")?.takeIf { it.isNotBlank() } ?: return null
        // Some Ministra versions return a `random` at handshake that the box folds into the
        // get_profile signature; capture it so we can.
        return Handshake(token, js.str("random").orEmpty())
    }

    /**
     * MAG-box emulation. A lot of real Stalker/Ministra portals won't hand over channels to a client
     * that just presents a MAC — they expect the box's full identity: a serial, a `device_id` and a
     * `signature`, all derived from the MAC, plus a `metrics` blob. The apps that "just work" against
     * those portals send exactly this; sending only the MAC is the usual reason a portal that plays
     * elsewhere returns nothing here. Everything is derived deterministically from the MAC so it's
     * stable across sessions, and portals that don't check any of it simply ignore it.
     */
    private fun getProfile(source: Source, endpoint: HttpUrl, token: String, random: String) {
        val mac = source.macAddress?.trim().orEmpty()
        val id = stbIdentity(mac)
        val metrics = "{\"mac\":\"$mac\",\"sn\":\"${id.sn}\",\"model\":\"MAG250\",\"type\":\"STB\"," +
            "\"uid\":\"${id.deviceId}\",\"random\":\"$random\"}"
        val url = endpoint.newBuilder()
            .addQueryParameter("type", "stb")
            .addQueryParameter("action", "get_profile")
            .addQueryParameter("hd", "1")
            .addQueryParameter("ver", STB_VER)
            .addQueryParameter("num_banks", "2")
            .addQueryParameter("sn", id.sn)
            .addQueryParameter("stb_type", "MAG250")
            .addQueryParameter("client_type", "STB")
            .addQueryParameter("image_version", "218")
            .addQueryParameter("video_out", "hdmi")
            .addQueryParameter("device_id", id.deviceId)
            .addQueryParameter("device_id2", id.deviceId2)
            .addQueryParameter("signature", sha256Upper(id.sn + mac + random))
            .addQueryParameter("auth_second_step", "0")
            .addQueryParameter("hw_version", "1.7-BD-00")
            .addQueryParameter("hw_version_2", sha1Upper(mac))
            .addQueryParameter("not_valid_token", "0")
            .addQueryParameter("api_signature", "262")
            .addQueryParameter("metrics", metrics)
            .addQueryParameter("timestamp", (System.currentTimeMillis() / 1000).toString())
            .addQueryParameter("prehash", "")
            .addQueryParameter("JsHttpRequest", "1-xml")
            .build()
        execute(source, url, token)
    }

    private data class StbIdentity(val sn: String, val deviceId: String, val deviceId2: String)

    /** The MAG identity a portal expects, derived deterministically from the MAC. */
    private fun stbIdentity(mac: String): StbIdentity {
        val deviceId = sha256Upper(mac.uppercase())
        return StbIdentity(sn = md5Upper(mac).take(13), deviceId = deviceId, deviceId2 = deviceId)
    }

    private fun sha256Upper(s: String): String = hashUpper("SHA-256", s)
    private fun sha1Upper(s: String): String = hashUpper("SHA-1", s)
    private fun md5Upper(s: String): String = hashUpper("MD5", s)
    private fun hashUpper(algo: String, s: String): String =
        java.security.MessageDigest.getInstance(algo).digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.uppercase()

    // ---- HTTP --------------------------------------------------------------------------------

    private fun call(
        session: Session,
        source: Source,
        type: String,
        action: String,
        extra: (HttpUrl.Builder) -> Unit = {},
    ): JsonElement? {
        val builder = session.endpoint.newBuilder()
            .addQueryParameter("type", type)
            .addQueryParameter("action", action)
            .addQueryParameter("JsHttpRequest", "1-xml")
        extra(builder)
        val body = execute(source, builder.build(), session.token) ?: return null
        return (body as? JsonObject)?.get("js")
    }

    /**
     * An itv call that survives a dropped session. Real portals hand out short-lived tokens and now
     * and then refuse a call mid-session (server load, a token invalidated early); the first attempt
     * then comes back null. Re-handshake once for a fresh token and try again, so an intermittent
     * "sometimes just rejected" becomes a silent retry instead of an empty channel list or a channel
     * that won't tune.
     */
    private fun callRetrying(
        source: Source,
        type: String,
        action: String,
        extra: (HttpUrl.Builder) -> Unit = {},
    ): JsonElement? {
        val present = session(source)
        try {
            call(present, source, type, action, extra)?.let { return it }
        } catch (e: IOException) {
            Log.w(TAG, "Stalker request failed", e)
        }
        val renewed = renewed(source, present)
        return try {
            call(renewed, source, type, action, extra)
        } catch (e: IOException) {
            throw StalkerException(OUT_OF_REACH, e)
        }
    }

    /**
     * The portal's answer, or null if it wouldn't, or said something that isn't one.
     * @throws IOException if it couldn't be asked.
     */
    private fun execute(source: Source, url: HttpUrl, token: String?): JsonElement? {
        val mac = source.macAddress?.trim().orEmpty()
        // adid (the lower-case device id) rides in the cookie the way a real box sends it; some
        // portals key off it alongside the MAC.
        val cookie = buildString {
            append("mac=").append(URLEncoder.encode(mac, "UTF-8"))
            append("; stb_lang=en; timezone=Europe/London")
            append("; adid=").append(stbIdentity(mac).deviceId2.lowercase())
            // Some Ministra backends read the token from the cookie, not the Authorization header —
            // send it in both so those portals recognise the session and return the channel list.
            if (token != null) append("; token=").append(token)
        }
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", stbUserAgent(source))
            .header("X-User-Agent", "Model: MAG250; Link: WiFi")
            .header("Referer", "${url.scheme}://${url.host}:${url.port}/c/")
            .header("Cookie", cookie)
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .build()
        val text = http.newCall(request).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
        if (text.isBlank()) return null
        return try {
            json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            Log.w(TAG, "The portal's answer to ${url.queryParameter("action")} makes no sense")
            null
        }
    }

    /** Candidate API endpoints for a portal URL, most common first. First that handshakes wins. */
    private fun endpoints(source: Source): List<HttpUrl> {
        val raw = source.url.trim().trimEnd('/')
        // A portal URL is often given as ".../c" (the web-client path); the API lives at the root.
        val root = raw.removeSuffix("/c").trimEnd('/')
        return listOf(
            "$root/portal.php",
            "$root/c/portal.php",
            "$root/server/load.php",
            "$root/stalker_portal/server/load.php",
            "$root/magLoad.php",
        ).mapNotNull { it.toHttpUrlOrNull() }
    }

    /** A MAG-box style STB User-Agent when the source hasn't set a specific one. */
    private fun stbUserAgent(source: Source): String {
        val ua = source.userAgent
        return if (ua.isBlank() || ua == Source.DEFAULT_USER_AGENT) DEFAULT_STB_UA else ua
    }

    /** Provider logos are often relative to the portal host. */
    private fun absoluteLogo(endpoint: HttpUrl, logo: String): String =
        if (logo.startsWith("http")) logo
        else "${endpoint.scheme}://${endpoint.host}:${endpoint.port}/${logo.trimStart('/')}"

    /** create_link returns e.g. "ffmpeg http://…" / "auto http://…" / a bare URL; keep just the URL. */
    private fun stripCmdPrefix(cmd: String): String {
        val trimmed = cmd.trim()
        val httpIdx = trimmed.indexOf("http")
        return if (httpIdx > 0) trimmed.substring(httpIdx).trim() else trimmed
    }

    companion object {
        /** The id every portal gives its entry for all channels or films at once. */
        internal const val EVERYTHING = "*"

        /** Its category of films that aren't there yet. */
        private const val TO_COME = "coming_soon"

        /** More than any show has seasons, or any season episodes, at ten a page. */
        private const val MOST_PAGES = 60

        /** How many pages of titles that go by the same name are looked through for one. */
        private const val MOST_RESULTS = 8

        /** What a portal says when it knows the title and won't play it for this viewer. */
        private val REFUSALS = setOf("limit", "access_denied")

        private const val FULL_HD = 1080

        /** How many lines a file's picture has, as in "English / Full HD (1080)". */
        private val LINES = Regex("""\d{3,4}""")

        private val EPISODE_IN_ADDRESS = Regex("""s\d+e(\d+)""", RegexOption.IGNORE_CASE)

        private const val OUT_OF_REACH = "Can't reach the portal. Check that the address is right and this device is online."

        private const val TAG = "StalkerApi"
        private const val TOKEN_TTL_MILLIS = 4 * 60 * 1000L // handshake tokens are short-lived; re-mint often
        private const val DEFAULT_STB_UA =
            "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) " +
                "MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

        /** A realistic MAG firmware version string, sent in get_profile like a real box would. */
        private const val STB_VER =
            "ImageDescription: 0.2.18-r23-250; ImageDate: Wed Aug 29 10:49:53 EEST 2018; " +
                "PORTAL version: 5.6.9; API Version: JS API version: 343; STB API version: 146; " +
                "Player Engine version: 0x58c"
    }
}

// ---- Minimal JSON helpers (self-contained; the Xtream accessors are private to that file) --------

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() && it != "null" }

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
