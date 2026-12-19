/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import android.util.Log
import app.opentv.BuildConfig
import app.opentv.core.AppSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/** A subtitle OpenSubtitles is willing to hand over: where to get it, and what to call it. */
data class RemoteSubtitle(
    /** Temporary download URL. OpenSubtitles expires these, so fetch it now, don't store it. */
    val link: String,
    /** The uploader's file name, used for the track label and to work out the format. */
    val fileName: String,
    /** ISO-639-1 code the subtitle is actually in, which can differ from what was asked for. */
    val language: String?,
)

/**
 * A thin, read-only [OpenSubtitles.com](https://www.opensubtitles.com) client that finds an
 * external subtitle for a film or episode the provider shipped without one.
 *
 * ## Why this exists
 * Plenty of IPTV panels re-encode their VOD to plain MP4 and drop every subtitle track on the
 * way, so [app.opentv.player.PlayerController] has nothing to select and the captions toggle
 * does nothing. The app already accepts an external subtitle by file, by upload or by URL —
 * this just finds that URL automatically instead of asking the user to go hunting per film.
 *
 * ## Per-user key, on device only
 * There is no bundled key, exactly as for [TmdbClient]: each user pastes their own free
 * OpenSubtitles API key in Settings, it lives in [AppSettings] (SharedPreferences), and with no
 * key [isConfigured] is false so every lookup short-circuits to null. The feature is inert until
 * the user opts in — no traffic, nothing to leak.
 *
 * ## Quota
 * The free tier allows a small number of downloads a day against an API key alone. Running out
 * is not an error worth shouting about: [download] returns null and playback carries on without
 * subtitles, which is exactly what happened before this existed. Logging in to raise the quota
 * would mean storing a username and password on the box, which is a much bigger ask than a key,
 * so it is deliberately not done here.
 *
 * ## Blocking on purpose
 * Both calls block on the calling thread, matching [TmdbClient] and the Xtream client. Callers
 * are already inside `withContext(Dispatchers.IO)`, so another coroutine hop would buy nothing.
 */
class OpenSubtitlesClient(
    private val http: OkHttpClient,
    private val settings: AppSettings,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {

    /** True once the user has saved a key. Callers gate on this so nothing runs without one. */
    fun isConfigured(): Boolean = settings.openSubtitlesApiKey.value.isNotBlank()

    /**
     * The most-downloaded subtitle for [imdbId] in [language], or null if there is no key, no
     * match, or the request fails.
     *
     * [imdbId] is the `tt…` form every other part of the app uses; the API wants a bare integer,
     * so the prefix is stripped here rather than at each call site.
     */
    fun find(imdbId: String, language: String): RemoteSubtitle? {
        val key = settings.openSubtitlesApiKey.value.trim()
        if (key.isEmpty()) return null
        val numericId = numericImdbId(imdbId) ?: return null

        val url = API_BASE.newBuilder()
            .addPathSegment("subtitles")
            .addQueryParameter("imdb_id", numericId.toString())
            .addQueryParameter("languages", language)
            // Hand-made subtitles first: machine and AI translations are usually worse than
            // nothing on a TV, where there is no easy way to switch to another one mid-film.
            .addQueryParameter("machine_translated", "exclude")
            .addQueryParameter("ai_translated", "exclude")
            .addQueryParameter("order_by", "download_count")
            .addQueryParameter("order_direction", "desc")
            .build()

        val results = request(url, key, body = null)
            ?.jsonObject?.get("data")?.jsonArray ?: return null
        for (entry in results) {
            val attrs = entry.jsonObject["attributes"]?.jsonObject ?: continue
            val file = attrs["files"]?.jsonArray?.firstOrNull()?.jsonObject ?: continue
            val fileId = file["file_id"]?.jsonPrimitive?.longOrNull ?: continue
            val name = file["file_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val lang = attrs["language"]?.jsonPrimitive?.contentOrNull
            return download(fileId, key, name, lang) ?: continue
        }
        return null
    }

    /**
     * Turns a `file_id` into a temporary download link. Separate from [find] because this is the
     * call that spends quota: searching is free, downloading is not.
     */
    private fun download(
        fileId: Long,
        key: String,
        searchName: String,
        language: String?,
    ): RemoteSubtitle? {
        val url = API_BASE.newBuilder().addPathSegment("download").build()
        val payload = """{"file_id":$fileId}""".toRequestBody(JSON_MEDIA)
        val o = request(url, key, payload)?.jsonObject ?: return null

        val remaining = o["remaining"]?.jsonPrimitive?.intOrNull
        if (remaining != null && remaining <= 0) {
            Log.i(TAG, "OpenSubtitles daily quota reached; playing without subtitles")
        }
        val link = o["link"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val name = o["file_name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: searchName.takeIf { it.isNotBlank() }
            ?: DEFAULT_NAME
        return RemoteSubtitle(link = link, fileName = name, language = language)
    }

    /** One request. A non-2xx is a miss, not a crash: no subtitles is a worse day, not a broken one. */
    private fun request(url: HttpUrl, key: String, body: RequestBody?): JsonElement? {
        val builder = Request.Builder()
            .url(url)
            // OpenSubtitles rejects a generic agent and asks integrators to identify themselves.
            .header("User-Agent", USER_AGENT)
            .header("Api-Key", key)
            .header("Accept", "application/json")
        if (body != null) builder.post(body) else builder.get()
        return runCatching {
            http.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "OpenSubtitles ${url.pathSegments.last()} -> HTTP ${response.code}")
                    return null
                }
                val text = response.body?.string() ?: return null
                json.parseToJsonElement(text)
            }
        }.onFailure { Log.w(TAG, "OpenSubtitles request failed", it) }.getOrNull()
    }

    companion object {
        /**
         * The API wants `imdb_id` as a bare integer, while the rest of the app carries the
         * `tt…` form TMDB returns. Leading zeros matter: "tt0111161" is 111161, and sending
         * the zeros gets no results rather than an error, which is the sort of quiet miss
         * that is hard to spot from the outside.
         */
        fun numericImdbId(raw: String): Long? =
            raw.trim().removePrefix("tt").trimStart('0').toLongOrNull()?.takeIf { it > 0 }

        private const val TAG = "OpenSubtitlesClient"
        private val API_BASE: HttpUrl = "https://api.opensubtitles.com/api/v1".toHttpUrl()
        private val JSON_MEDIA = "application/json".toMediaType()
        private val USER_AGENT = "OpenTV v${BuildConfig.VERSION_NAME}"
        private const val DEFAULT_NAME = "subtitle.srt"
    }
}
