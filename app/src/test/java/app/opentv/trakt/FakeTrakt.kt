/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.app.Application
import android.content.Context
import androidx.room.Room
import app.opentv.BuildConfig
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Request
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.testing.TestCatalog
import com.google.common.truth.TruthJUnit.assume
import java.io.Closeable
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/**
 * A pretend Trakt with one member. It keeps every viewing it is told of, as the real one does, so a
 * test can see when something was counted twice.
 */
internal class FakeTrakt(private val clock: () -> Long) : Closeable {

    class Title(val name: String, val year: Int?, val trakt: Long, val tmdb: Long?, val imdb: String?, val isMovie: Boolean) {
        /** What it is called in another country. Trakt knows it by that too, but never says so. */
        var nameElsewhere: String? = null

        /** When it was watched, in seconds. A show's go by "1x2", and a film's by "". */
        val viewings = LinkedHashMap<String, MutableList<Long>>()
        var resetAt: Long? = null

        fun watched(episode: String, at: Long) = apply { viewings.getOrPut(episode) { ArrayList() } += at }
    }

    /** All the titles there are, whether or not anyone has watched them. */
    val titles = CopyOnWriteArrayList<Title>()

    @Volatile var access = "access-1"
    @Volatile var refresh = "refresh-1"
    @Volatile var userName = "ada"

    /** Whether the member has typed in the code that the app shows. */
    @Volatile var codeTyped = false

    /** Set to answer something else than usual. Null from it means: as usual after all. */
    @Volatile var instead: (Request) -> Response? = { null }

    val server = FakeHttpServer { instead(it) ?: answer(it) }
    val config = TraktConfig("client-id", server.url, server.url)

    fun film(name: String, year: Int?, tmdb: Long? = null, imdb: String? = null) =
        Title(name, year, 1_000L + titles.size, tmdb, imdb, isMovie = true).also { titles += it }

    fun show(name: String, year: Int?, tmdb: Long? = null, imdb: String? = null) =
        Title(name, year, 1_000L + titles.size, tmdb, imdb, isMovie = false).also { titles += it }

    fun asked(path: String) = server.requests.filter { it.path == path }
    fun bodies(path: String): List<JsonObject> = asked(path).map { Json.parseToJsonElement(it.body).jsonObject }
    val requests get() = server.requests

    private fun answer(request: Request): Response {
        if (request.path.startsWith("/oauth/")) return signIn(request)
        if (request.headers["authorization"] != "Bearer $access") return json(401)
        return when (request.path) {
            "/users/settings" -> json(200, """{"user":{"username":"$userName","name":"Ada L."},"account":{}}""")
            "/sync/watched/movies" -> json(200, watched(films = true).toString())
            "/sync/watched/shows" -> json(200, watched(films = false).toString())
            "/sync/history" -> json(200, change(request) { title, episode, at -> title.watched(episode, at!!) })
            "/sync/history/remove" -> json(200, change(request) { title, episode, _ -> title.viewings.remove(episode) })
            "/scrobble/start", "/scrobble/pause", "/scrobble/stop" -> scrobble(request)
            else -> json(404)
        }
    }

    private fun signIn(request: Request): Response {
        val body = Json.parseToJsonElement(request.body).jsonObject
        fun field(name: String) = body[name]?.jsonPrimitive?.contentOrNull
        if (field("client_id") != "client-id" || "client_secret" in body) return json(403)
        return when (request.path) {
            "/oauth/token" ->
                if (field("refresh_token") != refresh || field("grant_type") != "refresh_token" || field("redirect_uri") == null) {
                    json(400, """{"error":"invalid_grant","error_description":"The $refresh is no good."}""")
                } else {
                    renew()
                    json(200, tokens())
                }
            "/oauth/revoke" -> { if (field("token") == access) access = "gone"; json(200, "{}") }
            "/oauth/device/code" -> json(
                200,
                """{"device_code":"device-1","user_code":"ABCD1234","verification_url":"https://trakt.tv/activate","expires_in":600,"interval":1}""",
            )
            "/oauth/device/token" -> if (codeTyped && field("code") == "device-1") json(200, tokens()) else json(400)
            else -> json(404)
        }
    }

    fun renew() {
        val next = refresh.substringAfter('-').toInt() + 1
        access = "access-$next"
        refresh = "refresh-$next"
    }

    fun tokens(seconds: Long = 604_800) =
        """{"access_token":"$access","token_type":"bearer","expires_in":$seconds,"refresh_token":"$refresh","scope":"public","created_at":1}"""

    private fun scrobble(request: Request): Response {
        val body = Json.parseToJsonElement(request.body).jsonObject
        val episode = body["episode"]?.jsonObject?.let { "${it["season"]!!.jsonPrimitive.int}x${it["number"]!!.jsonPrimitive.int}" }.orEmpty()
        val title = find((body["movie"] ?: body["show"])!!.jsonObject, films = "movie" in body) ?: return json(404)
        val progress = body["progress"]!!.jsonPrimitive.double
        if (request.path != "/scrobble/stop") return json(201, """{"id":0,"action":"start","progress":$progress}""")
        if (progress < 1) return json(422)
        if (progress < 80) return json(201, """{"id":0,"action":"pause","progress":$progress}""")
        val now = clock() / 1_000
        title.viewings[episode]?.lastOrNull()?.takeIf { now - it < 3_600 }?.let {
            return json(409, """{"watched_at":"${Instant.ofEpochSecond(it)}","expires_at":"${Instant.ofEpochSecond(it + 3_600)}"}""")
        }
        title.watched(episode, now)
        return json(201, """{"id":123,"action":"scrobble","progress":$progress}""")
    }

    private fun change(request: Request, what: (Title, episode: String, at: Long?) -> Any?): String {
        val body = Json.parseToJsonElement(request.body).jsonObject
        fun at(item: JsonObject) = item["watched_at"]?.jsonPrimitive?.content?.let { if (it == "unknown") 0 else Instant.parse(it).epochSecond }
        var films = 0
        var episodes = 0
        for (item in body["movies"]?.jsonArray.orEmpty().map { it.jsonObject }) {
            val film = find(item, films = true) ?: continue
            what(film, "", at(item))
            films++
        }
        for (item in body["shows"]?.jsonArray.orEmpty().map { it.jsonObject }) {
            val seasons = item["seasons"]?.jsonArray ?: error("that would be the whole show")
            val show = find(item, films = false) ?: continue
            for (season in seasons.map { it.jsonObject }) for (episode in season["episodes"]!!.jsonArray.map { it.jsonObject }) {
                what(show, "${season["number"]!!.jsonPrimitive.int}x${episode["number"]!!.jsonPrimitive.int}", at(episode))
                episodes++
            }
        }
        return """{"added":{"movies":$films,"episodes":$episodes},"deleted":{"movies":$films,"episodes":$episodes},"not_found":{}}"""
    }

    private fun find(item: JsonObject, films: Boolean): Title? {
        val ids = item["ids"]?.jsonObject ?: error("always sent, if only empty")
        fun number(name: String) = ids[name]?.jsonPrimitive?.longOrNull
        val some = titles.filter { it.isMovie == films }
        return number("trakt")?.let { id -> some.find { it.trakt == id } }
            ?: number("tmdb")?.let { id -> some.find { it.tmdb == id } }
            ?: ids["imdb"]?.let { id -> some.find { it.imdb == id.jsonPrimitive.content } }
            ?: item["title"]?.jsonPrimitive?.contentOrNull?.let { name ->
                some.find { name in listOf(it.name, it.nameElsewhere) && it.year?.toString() == item["year"]?.jsonPrimitive?.contentOrNull }
            }
    }

    private fun watched(films: Boolean): JsonArray = buildJsonArray {
        for (title in titles.filter { it.isMovie == films && it.viewings.isNotEmpty() }) add(
            buildJsonObject {
                put("plays", title.viewings.values.sumOf { it.size })
                put("last_watched_at", time(title.viewings.values.maxOf { it.max() }))
                title.resetAt?.let { put("reset_at", time(it)) }
                put(if (films) "movie" else "show", buildJsonObject {
                    put("title", title.name)
                    put("year", title.year)
                    put("ids", buildJsonObject {
                        put("trakt", title.trakt); put("slug", "x"); put("tmdb", title.tmdb); put("imdb", title.imdb)
                    })
                })
                if (!films) put("seasons", buildJsonArray {
                    for ((season, episodes) in title.viewings.entries.groupBy { it.key.substringBefore('x').toInt() }) add(
                        buildJsonObject {
                            put("number", season)
                            put("episodes", buildJsonArray {
                                for ((key, times) in episodes) add(buildJsonObject {
                                    put("number", key.substringAfter('x').toInt())
                                    put("plays", times.size)
                                    put("last_watched_at", time(times.max()))
                                })
                            })
                        },
                    )
                })
            },
        )
    }

    private fun time(seconds: Long) = Instant.ofEpochSecond(seconds).toString().replace("Z", ".000Z")

    /** Dated by this Trakt's own clock, as every web server's answers are. */
    fun json(code: Int, body: String = "", vararg headers: Pair<String, String>) = Response(
        code,
        body.toByteArray(),
        mapOf(
            "Content-Type" to "application/json",
            "Date" to DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(clock()).atOffset(ZoneOffset.UTC)),
        ) + headers,
    )

    override fun close() = server.close()
}

/**
 * The app's wiring and its settings live as long as the process. What another test has left has that
 * test's database, its files and its profile in use, so a test that needs its own starts with this.
 */
internal fun forgetOtherTests() = listOf(ServiceLocator::class.java, AppSettings::class.java).forEach {
    it.getDeclaredField("instance").run { isAccessible = true; set(null, null) }
}

/**
 * The whole app as it is wired up on a device, but with [trakt] for Trakt.
 *
 * Only a debug build can be told to use another Trakt. In a release build these tests are skipped.
 */
internal class WiredApp(private val app: Application, clock: () -> Long) : Closeable {
    val trakt: FakeTrakt
    val graph: ServiceLocator.Graph

    init {
        assume().that(BuildConfig.DEBUG).isTrue()
        trakt = FakeTrakt(clock)
        forgetOtherTests()
        app.getSharedPreferences("opentv_settings", Context.MODE_PRIVATE).edit()
            .putString("debug_trakt_client_id", trakt.config.clientId).putString("debug_trakt_base", trakt.config.api).commit()
        graph = ServiceLocator.get(app)
    }

    /** As if the viewer had signed in some time ago. To be done before anything asks for [TraktAccounts]. */
    fun signIn(profileId: Long, change: (TraktAccount) -> TraktAccount = { it }) = TraktAccounts(app).change(profileId) {
        change(TraktAccount(TraktTokens("access-1", "refresh-1", Long.MAX_VALUE), userName = "ada"))
    }

    override fun close() {
        graph.scope.cancel()
        forgetOtherTests()
        trakt.close()
    }
}

/** Everything of Trakt but its screen, with an empty library and a [FakeTrakt] at the other end. */
internal class TraktRig(val context: Context) : Closeable {
    var now = 1_790_000_000_000L
    val seconds get() = now / 1_000
    val trakt = FakeTrakt { now }
    val http = OkHttpClient()
    val db = Room.inMemoryDatabaseBuilder(context, OpenTvDatabase::class.java).allowMainThreadQueries().build()
    private val shelves = TestCatalog(db, AppSettings.get(context), http)
    val catalog = shelves.repository
    val accounts = TraktAccounts(context)
    val client = TraktClient(http, trakt.config, postGapMillis = 0) { now }
    val session = TraktSession(client, accounts) { now }
    val folder = File(context.filesDir, "trakt")
    val store = TraktStore(folder) { accounts[it] != null }
    val sync = TraktSync(accounts, session, store, db, catalog) { now }

    /** The same provider every time. A playlist, so that nothing is ever asked of it. */
    val source: Long = runBlocking {
        db.sources().insert(Source(name = "S", kind = SourceKind.M3U, url = "http://127.0.0.1:1/x"))
    }
    private var rows = 0

    fun signIn(profileId: Long = 1, change: (TraktAccount) -> TraktAccount = { it }) {
        val tokens = TraktTokens(trakt.access, trakt.refresh, now + 600_000_000)
        accounts.change(profileId) { change(TraktAccount(tokens, trakt.userName)) }
    }

    suspend fun film(name: String, year: Int? = null, tmdb: String? = null, imdb: String? = null, source: Long = this.source): String {
        val url = "http://x/film/${rows++}"
        db.movies().upsertAll(
            listOf(
                Movie(
                    sourceId = source, streamId = url, name = name, categoryId = null, posterUrl = null, rating = null,
                    year = year, plot = null, durationSeconds = null, containerExtension = null, streamUrl = url,
                    tmdbId = tmdb, imdbId = imdb,
                ),
            ),
        )
        return "movie:${db.movies().byStreamUrl(url)!!.id}"
    }

    suspend fun show(id: String, name: String, year: Int? = null, tmdb: String? = null, imdb: String? = null, source: Long = this.source) =
        db.series().upsertAll(
            listOf(
                Series(
                    sourceId = source, seriesId = id, name = name, categoryId = null, posterUrl = null, rating = null,
                    year = year, plot = null, tmdbId = tmdb, imdbId = imdb,
                ),
            ),
        )

    suspend fun episode(show: String, season: Int, number: Int, source: Long = this.source): String {
        val url = "http://x/episode/${rows++}"
        db.episodes().upsertAll(
            listOf(
                Episode(
                    sourceId = source, seriesId = show, episodeId = url, season = season, episodeNumber = number,
                    title = "", plot = null, durationSeconds = null, stillUrl = null, streamUrl = url,
                ),
            ),
        )
        return "ep:${db.episodes().byStreamUrl(url)!!.id}"
    }

    /** Leaves [key] played up to [percent], as the player does. */
    suspend fun played(key: String, percent: Int, at: Long = now, profileId: Long = 1) =
        db.positions().upsert(PlaybackPosition(profileId, key, percent * 60_000L, 100 * 60_000L, at))

    suspend fun ticked(key: String, at: Long = now, profileId: Long = 1) =
        db.positions().upsert(PlaybackPosition.watched(profileId, key, at))

    suspend fun untick(key: String, profileId: Long = 1) {
        db.positions().delete(profileId, key)
        sync.marked(profileId, key, watched = false)
    }

    suspend fun record(key: String, profileId: Long = 1): PlaybackPosition? = db.positions().get(profileId, key)

    override fun close() {
        shelves.close()
        db.close()
        trakt.close()
    }
}
