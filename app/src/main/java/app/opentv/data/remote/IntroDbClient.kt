/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.data.model.SkipKind
import app.opentv.player.skip.SkipSegment
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Reads intro, recap and end-credit times from IntroDB (introdb.app), a public database people add
 * to. Asked only when the viewer has switched the lookup on: each question tells IntroDB which show
 * and episode someone at this address is watching.
 *
 * Its data is under the Open Database Licence, which asks for the credit shown next to the switch.
 */
class IntroDbClient(
    http: OkHttpClient,
    private val baseUrl: String = "https://api.introdb.app",
) {
    // Playback has already started by the time this is asked, so an answer that is slow is no use.
    private val http = http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * Times for one episode, or for a film when [season] and [episode] are null. An empty list means
     * the database answered and has none.
     *
     * @throws IOException when it could not be asked, so the caller tries again another time.
     */
    suspend fun segments(imdbId: String, season: Int?, episode: Int?): List<SkipSegment> = withContext(Dispatchers.IO) {
        val url = "$baseUrl/segments".toHttpUrl().newBuilder().apply {
            addQueryParameter("imdb_id", imdbId)
            if (season != null && episode != null) {
                addQueryParameter("season", season.toString())
                addQueryParameter("episode", episode.toString())
            } else {
                addQueryParameter("is_movie", "true")
            }
        }.build()
        val request = Request.Builder().url(url).header("User-Agent", "OpenTV").build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404) return@withContext emptyList()
            if (!response.isSuccessful) throw IOException("IntroDB answered ${response.code}")
            val body = response.body?.string().orEmpty()
            val answer = runCatching { json.parseToJsonElement(body).jsonObject }
                .getOrElse { throw IOException("IntroDB's answer could not be read") }
            listOfNotNull(
                answer.segment("intro", SkipKind.INTRO),
                answer.segment("recap", SkipKind.RECAP),
                answer.segment("outro", SkipKind.CREDITS),
            )
        }
    }

    private fun JsonObject.segment(name: String, kind: SkipKind): SkipSegment? {
        val found = this[name] as? JsonObject ?: return null
        fun millis(key: String) = runCatching { found[key]?.jsonPrimitive?.longOrNull }.getOrNull()
        val start = millis("start_ms") ?: return null
        val end = millis("end_ms") ?: return null
        return if (start >= 0 && end > start) SkipSegment(kind, start, end) else null
    }
}
