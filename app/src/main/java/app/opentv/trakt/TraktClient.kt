/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import app.opentv.BuildConfig
import app.opentv.data.remote.server.JellyfinHttp
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.serializer
import okhttp3.ConnectionPool
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

/** Why Trakt did not do as asked. The settings page puts each of these into words. */
enum class TraktProblem {
    /** No answer: no internet here, or nobody home there. */
    UNREACHABLE,
    SIGN_IN_AGAIN,

    /** 429: too much at once, from this app or another the viewer has. */
    TOO_MANY_REQUESTS,

    /** 420: the account has as much in it as its plan allows. */
    ACCOUNT_FULL,

    /** 423: Trakt has locked the account. */
    ACCOUNT_LOCKED,

    /** 403: Trakt does not accept this app. */
    APP_REFUSED,

    /** 5xx: something is wrong at Trakt. */
    TROUBLE,
    UNEXPECTED,
}

/**
 * Trakt did not do as asked. Says only what kind of problem it was: Trakt's own words, and those of
 * the JSON reader, may quote a token.
 */
class TraktException(
    val problem: TraktProblem,
    /** The HTTP status, if there was an answer. */
    val code: Int? = null,
) : Exception("Trakt: $problem" + (code?.let { " ($it)" } ?: ""))

/** What came of asking whether the viewer has typed the code in yet. */
internal sealed interface CodeAnswer {
    class Approved(val tokens: TokenAnswer) : CodeAnswer
    data object Waiting : CodeAnswer
    data object SlowDown : CodeAnswer

    /** Run out, used, or unknown to Trakt. A new code may do better. */
    data object Dead : CodeAnswer
    data object Denied : CodeAnswer
}

/** Whether Trakt now has the title down as watched, and when. */
internal class ScrobbleAnswer(val watched: Boolean, val atSeconds: Long)

/**
 * Speaks to Trakt's web API.
 *
 * Trakt takes one POST a second from each viewer, so POSTs wait their turn here, whoever they are
 * from. Adding to the history is never repeated by itself after a broken connection: Trakt keeps
 * both, and the viewer would have watched it twice.
 */
internal class TraktClient(
    http: OkHttpClient,
    private val config: TraktConfig,
    private val postGapMillis: Long = 1_100,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val http = http.newBuilder()
        .callTimeout(90, TimeUnit.SECONDS)
        // A redirect would take the token along to wherever it points.
        .followRedirects(false).followSslRedirects(false)
        // A connection kept from last time may be dead, and a POST that finds out can't be repeated.
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .build()

    private val posting = Mutex()
    private var nextPost = 0L

    /** Trakt asked to be left alone until then. */
    @Volatile private var heldUntil = 0L

    private fun elapsed() = System.nanoTime() / 1_000_000

    // ---- Signing in ---------------------------------------------------------------------------

    suspend fun deviceCode(): DeviceCode =
        post(config.signIn, "/oauth/device/code", null, form("client_id" to config.clientId)) { it.ok().read() }

    suspend fun codeAnswer(code: DeviceCode): CodeAnswer {
        val body = form("code" to code.deviceCode, "client_id" to config.clientId)
        return post(config.signIn, "/oauth/device/token", null, body, patient = false) { answer ->
            when (answer.code) {
                200 -> CodeAnswer.Approved(answer.read())
                400 -> CodeAnswer.Waiting
                404, 409, 410 -> CodeAnswer.Dead
                418 -> CodeAnswer.Denied
                429 -> CodeAnswer.SlowDown
                else -> throw problem(answer.code)
            }
        }
    }

    /** Swaps a refresh token for a new pair. Works once for each: the new pair has to be kept. */
    suspend fun refresh(refreshToken: String): TokenAnswer {
        val body = form(
            "client_id" to config.clientId,
            "redirect_uri" to REDIRECT,
            "refresh_token" to refreshToken,
            "grant_type" to "refresh_token",
        )
        return post(config.signIn, "/oauth/token", null, body) { answer ->
            val refused = answer.code in 400..401 &&
                runCatching { answer.read<RefusalAnswer>().error }.getOrNull() == "invalid_grant"
            if (refused) throw TraktException(TraktProblem.SIGN_IN_AGAIN, answer.code)
            answer.ok().read()
        }
    }

    suspend fun revoke(accessToken: String) =
        post(config.signIn, "/oauth/revoke", null, form("token" to accessToken, "client_id" to config.clientId)) {
            it.ok()
        }

    suspend fun userName(token: String): String? =
        get("/users/settings", token) { it.ok().read<SettingsAnswer>().user.run { username ?: name } }

    // ---- What has been watched ----------------------------------------------------------------

    suspend fun watchedMovies(token: String): List<WatchedMovie> = everyPage("/sync/watched/movies", token)

    suspend fun watchedShows(token: String): List<WatchedShow> = everyPage("/sync/watched/shows", token)

    /**
     * Trakt sends these lists whole. Should it start sending them in pages, the rest is fetched
     * too: whatever were missing from the list would be sent to Trakt a second time.
     */
    private suspend inline fun <reified T> everyPage(path: String, token: String): List<T> {
        val found = ArrayList<T>()
        var page = 1
        do {
            var pages = 1
            val more = get(if (page == 1) path else "$path?page=$page", token) { answer ->
                pages = answer.header("X-Pagination-Page-Count")?.toIntOrNull() ?: 1
                answer.ok().read<List<T>>()
            }
            found += more
        } while (++page <= pages && more.isNotEmpty())
        return found
    }

    /** How many films and episodes Trakt added. It passes over the ones it doesn't know. */
    suspend fun addToHistory(token: String, body: HistoryBody): Int =
        post(config.api, "/sync/history", token, traktJson.encodeToString(serializer<HistoryBody>(), body)) { answer ->
            answer.ok().read<HistoryAnswer>().added.run { movies + episodes }
        }

    suspend fun removeFromHistory(token: String, body: HistoryBody) =
        post(config.api, "/sync/history/remove", token, traktJson.encodeToString(serializer<HistoryBody>(), body)) {
            it.ok()
        }

    // ---- While playing ------------------------------------------------------------------------

    /** [action] is `start`, `pause` or `stop`. */
    suspend fun scrobble(token: String, action: String, body: ScrobbleBody): ScrobbleAnswer {
        val written = traktJson.encodeToString(serializer<ScrobbleBody>(), body)
        return post(config.api, "/scrobble/$action", token, written) { answer ->
            val at = (answer.headers.getDate("Date")?.time ?: now()) / 1_000
            when (answer.code) {
                // It has been counted already, moments ago: by this app or by another one.
                409 -> ScrobbleAnswer(watched = true, runCatching { answer.read<ScrobbleReply>().watchedAt }.getOrNull() ?: at)
                // Too short to mean anything (422), or a title Trakt doesn't have (404).
                404, 422 -> ScrobbleAnswer(watched = false, at)
                else -> {
                    answer.ok()
                    val paused = runCatching { answer.read<ScrobbleReply>().action }.getOrNull() == "pause"
                    ScrobbleAnswer(watched = action == "stop" && body.progress >= WATCHED_PERCENT && !paused, at)
                }
            }
        }
    }

    // ---- Sending ------------------------------------------------------------------------------

    private suspend fun <T> get(path: String, token: String, read: (Response) -> T): T =
        patiently(request(config.api + path, token).build(), read)

    private suspend fun <T> post(
        base: String,
        path: String,
        token: String?,
        json: String,
        patient: Boolean = true,
        read: (Response) -> T,
    ): T = posting.withLock {
        delay(nextPost - elapsed())
        val request = request(base + path, token).post(Once(json.toByteArray())).build()
        try {
            if (patient) patiently(request, read) else once(request, read)
        } finally {
            nextPost = elapsed() + postGapMillis
        }
    }

    /** Waits as long as Trakt asks to, unless that is so long that whoever is asking had better give up. */
    private suspend fun <T> patiently(request: Request, read: (Response) -> T): T {
        var tries = 0
        while (true) {
            val wait = heldUntil - elapsed()
            if (wait > LONGEST_WAIT_MILLIS) throw TraktException(TraktProblem.TOO_MANY_REQUESTS, 429)
            delay(wait)
            try {
                return once(request, read)
            } catch (e: TraktException) {
                if (e.problem != TraktProblem.TOO_MANY_REQUESTS || ++tries == TRIES) throw e
            }
        }
    }

    private suspend fun <T> once(request: Request, read: (Response) -> T): T = try {
        JellyfinHttp.run(http, request) { answer ->
            if (answer.code == 429) {
                val seconds = answer.header("Retry-After")?.trim()?.toLongOrNull() ?: 1
                heldUntil = elapsed() + seconds.coerceIn(1, 3_600) * 1_000
            }
            read(answer)
        }
    } catch (e: IOException) {
        throw TraktException(TraktProblem.UNREACHABLE)
    }

    private fun request(address: String, token: String?) = Request.Builder().url(address)
        .header("Content-Type", "application/json")
        .header("User-Agent", "OpenTV/${BuildConfig.VERSION_NAME}")
        .header("trakt-api-key", config.clientId)
        .header("trakt-api-version", "2")
        .apply { if (token != null) header("Authorization", "Bearer $token") }

    private fun form(vararg fields: Pair<String, String>): String =
        traktJson.encodeToString(serializer<Map<String, String>>(), mapOf(*fields))

    private fun Response.ok(): Response = if (isSuccessful) this else throw problem(code)

    private inline fun <reified T> Response.read(): T = read(serializer<T>())

    @OptIn(ExperimentalSerializationApi::class)
    private fun <T> Response.read(what: DeserializationStrategy<T>): T = try {
        traktJson.decodeFromStream(what, body!!.byteStream())
    } catch (e: IllegalArgumentException) {
        // Not passed on: the reader quotes what it was reading.
        throw TraktException(TraktProblem.UNEXPECTED, code)
    }

    private fun problem(code: Int) = TraktException(
        when (code) {
            401 -> TraktProblem.SIGN_IN_AGAIN
            403 -> TraktProblem.APP_REFUSED
            420 -> TraktProblem.ACCOUNT_FULL
            423 -> TraktProblem.ACCOUNT_LOCKED
            429 -> TraktProblem.TOO_MANY_REQUESTS
            in 500..599 -> TraktProblem.TROUBLE
            else -> TraktProblem.UNEXPECTED
        },
        code,
    )

    /** Tells OkHttp that this can't be sent again. */
    private class Once(private val bytes: ByteArray) : RequestBody() {
        override fun contentType(): MediaType? = null
        override fun contentLength() = bytes.size.toLong()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            sink.write(bytes)
        }
    }

    internal companion object {
        /** From here on a title counts as watched, when it is stopped. */
        const val WATCHED_PERCENT = 80.0

        /**
         * Trakt wants the address the app was registered with, though nothing is ever sent to it.
         * This is the standard one for an app that has no web page.
         */
        private const val REDIRECT = "urn:ietf:wg:oauth:2.0:oob"

        private const val LONGEST_WAIT_MILLIS = 15_000L
        private const val TRIES = 3
    }
}
