/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import app.opentv.BuildConfig
import app.opentv.data.remote.server.JellyfinHttp
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.serializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Why no subtitles came. The screens put each of these into words. */
enum class SubtitleProblem {
    /** No answer: no internet here, or nobody home there. */
    UNREACHABLE,
    WRONG_LOGIN,

    /** The token is no good any more. Never leaves [SubtitleAccount], which gets another. */
    TOKEN_REFUSED,

    /** Today's downloads are used up. */
    NO_MORE_TODAY,
    TOO_MANY_REQUESTS,

    /** OpenSubtitles does not accept this app. */
    APP_REFUSED,

    /** Something is wrong at OpenSubtitles. */
    TROUBLE,

    /** What came isn't a subtitle file. */
    UNUSABLE,
    UNEXPECTED,
}

/**
 * OpenSubtitles did not do as asked. Says only what kind of problem it was: its own words come in
 * English, and may repeat what was sent.
 */
class SubtitleException(
    val problem: SubtitleProblem,
    /** The HTTP status, if there was an answer. */
    val code: Int? = null,
    /** When there are downloads again, if that was said. */
    val resetsAtMillis: Long? = null,
) : Exception("OpenSubtitles: $problem" + (code?.let { " ($it)" } ?: ""))

/** What to look for: a film or an episode, by its public number or else by name. */
internal data class SubtitleQuery(
    val language: String,
    val isMovie: Boolean,
    /** A film's own numbers; for an episode, its show's. */
    val imdbId: String? = null,
    val tmdbId: String? = null,
    val name: String? = null,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
)

/** One subtitle file somebody has shared. */
data class OnlineSubtitle(
    val fileId: Long,
    /** In OpenSubtitles' own code, see [SubtitleLanguages]. */
    val language: String,
    /** The copy of the film it was made for, as its maker wrote it: "Nosferatu.1922.1080p.BluRay". */
    val release: String,
    val downloads: Int,
    /** Frames a second of that copy, where that is known. */
    val framesPerSecond: Float?,
    /** Describes sounds as well as speech. */
    val hardOfHearing: Boolean,
    val machineMade: Boolean,
    /** Only covers what is said in another language than the film's. */
    val foreignPartsOnly: Boolean,
    /** The film or show it is filed under, to tell a wrong one when it was looked for by name. */
    val title: String?,
    val year: Int?,
)

/** Leave to fetch one file. */
internal class SubtitleTicket(val link: HttpUrl, val fileName: String?, val leftToday: Int?)

/** What came of signing in. */
internal class SubtitleLogin(val token: String, val host: String?, val downloadsADay: Int?)

/** Shows OpenSubtitles whose downloads these are. Not a data class, so that it can't be printed by accident. */
internal class SubtitlePass(val token: String, val host: String?)

/**
 * Speaks to the web API of opensubtitles.com, version 1.
 *
 * Asking what there is costs nothing. Each [ticket] counts as a download, whether or not the file is
 * then fetched, so one is only asked for when a file is wanted there and then.
 */
internal class OpenSubtitlesClient(
    http: OkHttpClient,
    private val config: OpenSubtitlesConfig,
    private val pause: suspend (millis: Long) -> Unit = ::delay,
) {
    private val http = http.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()

    suspend fun search(query: SubtitleQuery, pass: SubtitlePass?): List<OnlineSubtitle> {
        val url = config.at(pass?.host).newBuilder().addPathSegment("subtitles").apply {
            // In this order and all in lower case, or they send the request round again to where it
            // would have gone if it had been.
            for ((name, value) in parameters(query).toSortedMap()) {
                addEncodedQueryParameter(name, URLEncoder.encode(value.lowercase(Locale.ROOT), "UTF-8"))
            }
        }.build()
        return send(request(url, pass).build(), signedIn = pass != null) { answer ->
            val found = (answer.json() as? JsonObject)?.get("data") as? JsonArray ?: throw unexpected(answer.code)
            found.mapNotNull(::subtitle).distinctBy { it.fileId }
        }
    }

    private fun parameters(query: SubtitleQuery): Map<String, String> = buildMap {
        put("languages", query.language)
        val parent = if (query.isMovie) "" else "parent_"
        when {
            // With leading zeros they find nothing, and don't say why.
            query.imdbId != null -> put("${parent}imdb_id", query.imdbId.removePrefix("tt").trimStart('0'))
            query.tmdbId != null -> put("${parent}tmdb_id", query.tmdbId.trimStart('0'))
            else -> {
                put("query", query.name.orEmpty())
                put("type", if (query.isMovie) "movie" else "episode")
                // For an episode this would have to be the year of the episode, which nobody says.
                if (query.isMovie && query.year != null) put("year", query.year.toString())
            }
        }
        if (!query.isMovie) {
            query.season?.let { put("season_number", it.toString()) }
            query.episode?.let { put("episode_number", it.toString()) }
        }
    }

    suspend fun ticket(fileId: Long, pass: SubtitlePass?): SubtitleTicket {
        val body = JsonObject(mapOf("file_id" to JsonPrimitive(fileId))).toString().toRequestBody(JSON)
        val request = request(config.at(pass?.host).newBuilder().addPathSegment("download").build(), pass).post(body).build()
        return send(request, downloading = true, signedIn = pass != null) { answer ->
            val given = answer.json()?.let { read<DownloadAnswer>(it) } ?: throw unexpected(answer.code)
            val link = given.link?.toHttpUrlOrNull() ?: throw given.usedUp(answer.code) ?: unexpected(answer.code)
            SubtitleTicket(link, given.fileName?.ifBlank { null }, given.remaining?.coerceAtLeast(0))
        }
    }

    /** The file itself. It is always UTF-8, whatever it was before it was shared. */
    suspend fun file(ticket: SubtitleTicket): ByteArray {
        // Without the key and the login: the link is enough, and may lead to somebody else's computer.
        val request = Request.Builder().url(ticket.link).header("User-Agent", USER_AGENT).build()
        return send(request) { answer ->
            val source = answer.body?.source() ?: throw SubtitleException(SubtitleProblem.UNUSABLE)
            if (source.request(MAX_FILE_BYTES + 1)) throw SubtitleException(SubtitleProblem.UNUSABLE)
            source.readByteArray().also { if (!isSubtitles(it)) throw SubtitleException(SubtitleProblem.UNUSABLE) }
        }
    }

    /** SubRip, which is what they hand out unless asked for something else. A web page or an empty file isn't. */
    private fun isSubtitles(bytes: ByteArray): Boolean = "-->" in bytes.decodeToString()

    suspend fun signIn(userName: String, password: String): SubtitleLogin {
        val body = JsonObject(mapOf("username" to JsonPrimitive(userName), "password" to JsonPrimitive(password)))
        val request = request(config.at(null).newBuilder().addPathSegment("login").build(), null)
            .post(body.toString().toRequestBody(JSON)).build()
        return send(request, signingIn = true) { answer ->
            val given = answer.json()?.let { read<LoginAnswer>(it) }
            val token = given?.token?.ifBlank { null } ?: throw unexpected(answer.code)
            SubtitleLogin(token, given.host?.trim()?.ifEmpty { null }, given.user?.downloadsADay)
        }
    }

    suspend fun signOut(pass: SubtitlePass) {
        val request = request(config.at(pass.host).newBuilder().addPathSegment("logout").build(), pass).delete().build()
        send(request) { }
    }

    // ---- Sending ------------------------------------------------------------------------------

    private fun request(url: HttpUrl, pass: SubtitlePass?) = Request.Builder().url(url)
        // They turn away whoever doesn't say what it is and which version.
        .header("User-Agent", USER_AGENT)
        .header("Accept", "*/*")
        .header("Api-Key", config.apiKey)
        .apply { if (pass != null) header("Authorization", "Bearer ${pass.token}") }

    /** Asks a second time after a second, as they would like, if it was too soon or they were in trouble. */
    private suspend fun <T> send(
        request: Request,
        downloading: Boolean = false,
        signedIn: Boolean = false,
        signingIn: Boolean = false,
        read: (Response) -> T,
    ): T {
        suspend fun once(): T = try {
            JellyfinHttp.run(http, request) { answer ->
                if (!answer.isSuccessful) throw refused(answer, downloading, signedIn, signingIn)
                read(answer)
            }
        } catch (e: IOException) {
            throw SubtitleException(SubtitleProblem.UNREACHABLE)
        }
        return try {
            once()
        } catch (e: SubtitleException) {
            if (e.problem != SubtitleProblem.TOO_MANY_REQUESTS && e.problem != SubtitleProblem.TROUBLE) throw e
            pause(1_000)
            once()
        }
    }

    private fun refused(answer: Response, downloading: Boolean, signedIn: Boolean, signingIn: Boolean): SubtitleException {
        val code = answer.code
        val said = runCatching { answer.json()?.let { read<DownloadAnswer>(it) } }.getOrNull()
        val words = said?.message.orEmpty().lowercase(Locale.ROOT)
        if (signingIn && code in 400..401) return SubtitleException(SubtitleProblem.WRONG_LOGIN, code)
        // Told in more ways than one, 500 among them.
        if (signedIn && (code == 401 || ("token" in words && ("invalid" in words || "expired" in words)))) {
            return SubtitleException(SubtitleProblem.TOKEN_REFUSED, code)
        }
        if (downloading) {
            said?.usedUp(code)?.let { return it }
            // Without an account that is all there is to have.
            if (code == 401 || "quota" in words || "allowed" in words) return SubtitleException(SubtitleProblem.NO_MORE_TODAY, code)
            // What they say when there is no such file.
            if (code == 406) return SubtitleException(SubtitleProblem.UNUSABLE, code)
        }
        return SubtitleException(
            when (code) {
                403 -> SubtitleProblem.APP_REFUSED
                429 -> SubtitleProblem.TOO_MANY_REQUESTS
                404, 410 -> SubtitleProblem.UNUSABLE
                in 500..599 -> SubtitleProblem.TROUBLE
                else -> SubtitleProblem.UNEXPECTED
            },
            code,
        )
    }

    private fun DownloadAnswer.usedUp(code: Int): SubtitleException? {
        if (link != null || remaining == null || remaining > 0) return null
        val resets = resetsAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        return SubtitleException(SubtitleProblem.NO_MORE_TODAY, code, resets)
    }

    private fun unexpected(code: Int) = SubtitleException(SubtitleProblem.UNEXPECTED, code)

    // ---- Reading ------------------------------------------------------------------------------

    private fun Response.json(): JsonElement? = try {
        json.parseToJsonElement(body?.string().orEmpty())
    } catch (e: IllegalArgumentException) {
        null
    }

    private inline fun <reified T> read(from: JsonElement): T? = try {
        json.decodeFromJsonElement(serializer<T>(), from)
    } catch (e: IllegalArgumentException) {
        // Not passed on: the reader quotes what it was reading.
        null
    }

    /** Null for one that can't be used here: in several parts, for a film that came on two discs. */
    private fun subtitle(entry: JsonElement): OnlineSubtitle? {
        val about = read<Entry>(entry)?.attributes ?: return null
        val file = about.files.singleOrNull()?.takeIf { (about.parts ?: 1) <= 1 } ?: return null
        val id = file.id?.takeIf { it > 0 } ?: return null
        val filed = about.filed
        return OnlineSubtitle(
            fileId = id,
            language = about.language?.lowercase(Locale.ROOT) ?: return null,
            release = listOf(about.release, file.name, filed?.title).firstNotNullOfOrNull { it?.trim()?.ifEmpty { null } }.orEmpty(),
            downloads = maxOf(about.downloads ?: 0, about.newDownloads ?: 0),
            framesPerSecond = about.fps?.takeIf { it > 1 },
            hardOfHearing = about.hearingImpaired == true,
            machineMade = about.aiTranslated == true || about.machineTranslated == true,
            foreignPartsOnly = about.foreignPartsOnly == true,
            title = (filed?.parentTitle?.ifBlank { null } ?: filed?.title)?.trim()?.ifEmpty { null },
            year = filed?.year?.takeIf { it > 0 },
        )
    }

    @Serializable
    private class Entry(val attributes: Attributes? = null)

    @Serializable
    private class Attributes(
        val language: String? = null,
        val release: String? = null,
        val fps: Float? = null,
        @SerialName("download_count") val downloads: Int? = null,
        @SerialName("new_download_count") val newDownloads: Int? = null,
        @SerialName("hearing_impaired") val hearingImpaired: Boolean? = null,
        @SerialName("ai_translated") val aiTranslated: Boolean? = null,
        @SerialName("machine_translated") val machineTranslated: Boolean? = null,
        @SerialName("foreign_parts_only") val foreignPartsOnly: Boolean? = null,
        @SerialName("nb_cd") val parts: Int? = null,
        @SerialName("feature_details") val filed: Filed? = null,
        val files: List<SharedFile> = emptyList(),
    )

    @Serializable
    private class Filed(
        val title: String? = null,
        val year: Int? = null,
        @SerialName("parent_title") val parentTitle: String? = null,
    )

    @Serializable
    private class SharedFile(@SerialName("file_id") val id: Long? = null, @SerialName("file_name") val name: String? = null)

    @Serializable
    private class DownloadAnswer(
        val link: String? = null,
        @SerialName("file_name") val fileName: String? = null,
        val remaining: Int? = null,
        val message: String? = null,
        @SerialName("reset_time_utc") val resetsAt: String? = null,
    )

    @Serializable
    private class LoginAnswer(
        val token: String? = null,
        @SerialName("base_url") val host: String? = null,
        val user: User? = null,
    ) {
        @Serializable
        class User(@SerialName("allowed_downloads") val downloadsADay: Int? = null)
    }

    private companion object {
        val JSON = "application/json".toMediaType()
        const val MAX_FILE_BYTES = 5L * 1024 * 1024
        val USER_AGENT = "OpenTV v${BuildConfig.VERSION_NAME}"
        val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            explicitNulls = false
        }
    }
}
