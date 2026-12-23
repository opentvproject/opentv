/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okio.ByteString.Companion.decodeBase64

/**
 * Reads the films, shows and episodes in a portal's answers.
 *
 * There are three sorts of portal, and they tell a show from a film differently: the oldest lists the
 * numbers of its episodes with it (`"series":[1,2,3]`), a newer one says `is_series` and has seasons
 * and episodes to go through, and the ones that provider panels imitate keep shows in a list of their
 * own, each season with the numbers of its episodes. Whether a number comes as text or as a number is
 * anybody's guess, so nothing but an id and a name is insisted on.
 *
 * @param picture turns the address of a picture into one that can be fetched.
 */
internal class PortalRows(private val source: Source, private val picture: (String) -> String) {

    fun item(o: JsonObject, shelf: PortalShelf): PortalItem? {
        val id = o.text("id") ?: return null
        val name = name(o) ?: return null
        val numbers = o.numbers("series")
        val poster = POSTERS.firstNotNullOfOrNull { o.text(it) }?.takeIf { it.length > 1 }?.let(picture)
        val rating = RATINGS.firstNotNullOfOrNull { key -> o.text(key)?.toDoubleOrNull()?.takeIf { it > 0 } }
        val year = o.text("year")?.take(4)?.toIntOrNull()?.takeIf { it in 1880..2200 }
        val tmdbId = o.text("tmdb_id")?.takeIf { (it.toLongOrNull() ?: 0) > 0 }
        val added = millis(o.text("added"))
        if (shelf == PortalShelf.SHOWS || o.yes("is_series") || numbers.isNotEmpty()) {
            val show = Series(
                sourceId = source.id,
                seriesId = id,
                name = name,
                categoryId = o.text("category_id"),
                posterUrl = poster,
                rating = rating,
                year = year,
                plot = o.text("description"),
                addedMillis = added,
                cast = o.text("actors"),
                genre = o.text("genres_str"),
                tmdbId = tmdbId,
            )
            return PortalItem(show, numbered(id, season = 1, numbers, o.text("cmd")))
        }
        val cmd = o.text("cmd")
        return PortalItem(
            Movie(
                sourceId = source.id,
                streamId = id,
                name = name,
                categoryId = o.text("category_id"),
                posterUrl = poster,
                rating = rating,
                year = year,
                plot = o.text("description"),
                durationSeconds = o.text("time")?.toIntOrNull()?.takeIf { it > 0 }?.times(60),
                containerExtension = inside(cmd)?.container(),
                streamUrl = PortalTitle(source.id, id, cmd, inFiles = (o.text("has_files")?.toIntOrNull() ?: 0) > 0).address,
                addedMillis = added,
                cast = o.text("actors"),
                genre = o.text("genres_str"),
                director = o.text("director"),
                tmdbId = tmdbId,
            ),
        )
    }

    /** The episodes of a season that comes with their numbers; null if [o] isn't a season of [show]. */
    fun numberedSeason(o: JsonObject, show: Series, place: Int): List<Episode>? {
        val showId = show.seriesId
        val cmd = o.text("cmd")
        val id = o.text("id")
        if (id != showId && id?.startsWith("$showId:") != true && inside(cmd)?.text("series_id") != showId) return null
        // The show itself has a number in its name for other reasons.
        val season = if (id == showId && name(o) == show.name) 1 else seasonNumber(o, place)
        return numbered(showId, season, o.numbers("series"), cmd)
    }

    /** Which season [o] is, the [place]th of its list. */
    fun seasonNumber(o: JsonObject, place: Int): Int =
        o.text("season_number")?.toIntOrNull()
            ?: inside(o.text("cmd"))?.text("season_num")?.toIntOrNull()
            ?: o.text("id")?.substringAfter(':', "")?.toIntOrNull()
            ?: o.text("name")?.let { DIGITS.find(it)?.value?.toIntOrNull() }
            ?: (place + 1)

    /** An episode that the portal has an entry of its own for. */
    fun episode(o: JsonObject, showId: String, seasonId: String?, season: Int, place: Int): Episode? {
        val id = o.text("id") ?: return null
        val number = o.text("series_number")?.toIntOrNull() ?: (place + 1)
        return Episode(
            sourceId = source.id,
            seriesId = showId,
            episodeId = "$showId:$season:$number",
            season = season,
            episodeNumber = number,
            title = o.text("series_name") ?: o.text("series_original_name").orEmpty(),
            plot = o.text("description"),
            durationSeconds = o.text("time")?.toIntOrNull()?.takeIf { it > 0 }?.times(60),
            stillUrl = null,
            streamUrl = PortalTitle(source.id, showId, number = number, seasonId = seasonId, episodeId = id, inFiles = true).address,
        )
    }

    private fun numbered(showId: String, season: Int, numbers: List<Int>, cmd: String?) = numbers.distinct().map { number ->
        Episode(
            sourceId = source.id,
            seriesId = showId,
            episodeId = "$showId:$season:$number",
            season = season,
            episodeNumber = number,
            title = "",
            plot = null,
            durationSeconds = null,
            stillUrl = null,
            streamUrl = PortalTitle(source.id, showId, cmd, number).address,
        )
    }

    /** A portal says "name / original name", even when they are the same or there is no original one. */
    private fun name(o: JsonObject): String? {
        val original = o.text("o_name")
        val name = o.text("name")?.removeSuffix(" / ${original.orEmpty()}")?.removeSuffix(" /")?.trim()
        return name?.ifEmpty { null } ?: original
    }

    /** When it was added, by the portal's own clock, which it doesn't say more about. */
    private fun millis(added: String?): Long = try {
        added?.let { LocalDateTime.parse(it, ADDED).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }?.takeIf { it > 0 } ?: 0
    } catch (e: DateTimeParseException) {
        0
    }

    companion object {
        private val ADDED: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        private val POSTERS = listOf("screenshot_uri", "pic")
        private val RATINGS = listOf("rating_imdb", "rating_im", "rating_kinopoisk")
        private val DIGITS = Regex("""\d+""")
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        /** What is written inside a [cmd] that is JSON in Base64, as panels make them. */
        private fun inside(cmd: String?): JsonObject? = cmd?.takeIf { it.startsWith("ey") }?.decodeBase64()
            ?.let { runCatching { json.parseToJsonElement(it.utf8()) as? JsonObject }.getOrNull() }

        /** `"mkv"`, or a list with one in it: `"[\"mkv\"]"`. */
        private fun JsonObject.container(): String? =
            text("target_container")?.trim('[', ']', '"', ' ')?.takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }
    }
}

// ---- What portals make of JSON ----

/** The text or number called [key], or null if there is none worth the name. */
internal fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" && it != "N/a" }

internal fun JsonObject.yes(key: String): Boolean = text(key).let { it == "1" || it == "true" }

/** A list of numbers, however it is written: `[1,2]`, `["1","2"]` or `{"0":1,"1":2}`. */
internal fun JsonObject.numbers(key: String): List<Int> = when (val list = this[key]) {
    is JsonArray -> list
    is JsonObject -> list.values
    else -> emptyList()
}.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.toIntOrNull() }
