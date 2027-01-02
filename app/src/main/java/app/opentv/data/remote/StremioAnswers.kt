/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.data.model.AddonCatalog
import app.opentv.data.model.AddonDetails
import app.opentv.data.model.AddonExtra
import app.opentv.data.model.AddonManifest
import app.opentv.data.model.AddonResource
import app.opentv.data.model.AddonSubtitle
import app.opentv.data.model.AddonTitle
import app.opentv.data.model.AddonVideo
import app.opentv.data.model.StremioStream
import app.opentv.player.StreamSpec
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Makes sense of what add-ons send. Anybody can write one, and they do it freely: numbers as text and
 * text as numbers, one name where a list should be, fields under names from years ago. What can't be
 * used is passed over, never the whole answer because of it.
 */
internal object StremioAnswers {

    /** Null if it isn't a manifest. */
    fun manifest(answer: JsonObject): AddonManifest? {
        val id = answer.text("id") ?: return null
        val name = answer.text("name") ?: return null
        val types = answer.texts("types")
        val prefixes = answer.texts("idPrefixes")
        return AddonManifest(
            id = id,
            name = name,
            catalogs = answer.objects("catalogs").mapNotNull(::catalog).distinctBy { it.key },
            resources = (answer["resources"] as? JsonArray).orEmpty().mapNotNull { offer ->
                when (offer) {
                    is JsonPrimitive -> offer.contentOrNull?.let { AddonResource(it, types, prefixes) }
                    is JsonObject -> offer.text("name")?.let {
                        AddonResource(
                            it,
                            offer.texts("types").ifEmpty { types },
                            if ("idPrefixes" in offer) offer.texts("idPrefixes") else prefixes,
                        )
                    }
                    else -> null
                }
            },
            needsSetUp = (answer["behaviorHints"] as? JsonObject)?.flag("configurationRequired") == true,
        )
    }

    private fun catalog(entry: JsonObject): AddonCatalog? {
        val type = entry.text("type") ?: return null
        val id = entry.text("id") ?: return null
        val extras = entry.objects("extra").mapNotNull { extra ->
            extra.text("name")?.let { AddonExtra(it, extra.flag("isRequired") == true, extra.texts("options")) }
        }.ifEmpty {
            // The short form, from before there was the other.
            val required = entry.texts("extraRequired")
            (entry.texts("extraSupported") + required).distinct()
                .map { AddonExtra(it, it in required, if (it == AddonCatalog.GENRE) entry.texts("genres") else emptyList()) }
        }
        return AddonCatalog(type, id, entry.text("name") ?: id.replace('_', ' '), extras)
    }

    fun titles(answer: JsonObject, type: String): List<AddonTitle> =
        answer.objects("metas").ifEmpty { answer.objects("metasDetailed") }.mapNotNull { title(it, type) }

    private fun title(entry: JsonObject, type: String): AddonTitle? {
        val id = entry.text("id") ?: return null
        return AddonTitle(
            type = entry.text("type") ?: type,
            id = id,
            name = entry.text("name") ?: return null,
            poster = entry.address("poster"),
            posterIsWhole = entry.text("posterShape").let { it == "square" || it == "landscape" },
            years = entry.text("releaseInfo", "year")?.trimEnd('-', '–', ' ') ?: entry.text("released")?.take(4),
            rating = entry.text("imdbRating")?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it > 0 },
            backdrop = entry.address("background"),
            plot = entry.text("description"),
            cast = entry.names("cast").ifEmpty { entry.links("actor", "cast") },
            directors = entry.names("director").ifEmpty { entry.links("director", "directors") },
            genres = entry.names("genres", "genre").ifEmpty { entry.links("genres", "genre") },
            runtime = entry.text("runtime")?.let { if (it.all(Char::isDigit)) "$it min" else it },
        )
    }

    fun details(answer: JsonObject, type: String): AddonDetails? {
        // The protocol's own example puts it in a list, and somebody will have copied that.
        val entry = answer["meta"].let { it as? JsonObject ?: (it as? JsonArray)?.firstOrNull() as? JsonObject } ?: return null
        val title = title(entry, type) ?: return null
        val videos = entry.objects("videos").mapNotNull(::video).distinctBy { it.id }
        return AddonDetails(
            title = title,
            videos = if (videos.any { it.season != null }) {
                // The specials, if any, come after everything else.
                videos.sortedWith(compareBy({ it.season == 0 }, { it.season ?: Int.MAX_VALUE }, { it.number ?: Int.MAX_VALUE }))
            } else {
                // Not episodes, but what somebody puts out from time to time: the latest is what one is after.
                videos.sortedByDescending { it.releasedAtMillis ?: Long.MIN_VALUE }
            },
            defaultVideo = (entry["behaviorHints"] as? JsonObject)?.text("defaultVideoId"),
        )
    }

    private fun video(entry: JsonObject): AddonVideo? {
        val id = entry.text("id") ?: return null
        return AddonVideo(
            id = id,
            name = entry.text("title", "name"),
            season = entry.text("season")?.toIntOrNull(),
            number = entry.text("episode", "number")?.toIntOrNull(),
            releasedAtMillis = entry.text("released", "firstAired")?.let(::moment),
            plot = entry.text("overview", "description"),
            picture = entry.address("thumbnail"),
            streams = if (entry["streams"] is JsonArray) streams(entry, null).playable.ifEmpty { null } else null,
        )
    }

    fun streams(answer: JsonObject, addonName: String?): AddonStreams {
        val all = answer.objects("streams")
        val playable = all.mapNotNull { entry -> stream(entry, addonName.orEmpty()) }
        return AddonStreams(playable, elsewhere = all.size - playable.size)
    }

    private fun stream(entry: JsonObject, addonName: String): StremioStream? {
        // Without one it is a torrent, a video on YouTube or a page for a browser.
        val url = entry.text("url")?.takeIf { it.substringBefore("://", "").lowercase() in PLAYABLE } ?: return null
        val hints = entry["behaviorHints"] as? JsonObject
        val headers = ((hints?.get("proxyHeaders") as? JsonObject)?.get("request") as? JsonObject).orEmpty()
            .mapNotNull { (name, value) -> (value as? JsonPrimitive)?.contentOrNull?.let { name to it } }.toMap()
        val lines = entry.text("description", "title").orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        val name = entry.text("name")?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.joinToString(" ")
        return StremioStream(
            // What comes after a "|" is headers to the player.
            url = StreamSpec(url.replace("|", "%7C"), headers).encode(),
            title = name ?: lines.firstOrNull().orEmpty(),
            addonName = addonName,
            details = lines.drop(if (name == null) 1 else 0).joinToString("\n").ifEmpty { null },
            group = hints?.text("bingeGroup"),
            subtitles = entry.objects("subtitles").mapNotNull { file ->
                file.address("url")?.let { AddonSubtitle(it, file.text("lang")) }
            },
        )
    }

    /** "2013-01-20T05:00:00.000Z", with or without its time. */
    private fun moment(text: String): Long? =
        runCatching { DateTimeFormatter.ISO_OFFSET_DATE_TIME.parse(text, Instant::from).toEpochMilli() }
            .recoverCatching { LocalDate.parse(text.take(10)).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
            .getOrNull()

    // ---- The pieces ---------------------------------------------------------------------------

    private fun JsonObject.text(vararg names: String): String? =
        names.firstNotNullOfOrNull { (this[it] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } }

    private fun JsonObject.flag(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.address(name: String): String? =
        text(name)?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }

    private fun JsonObject.objects(name: String): List<JsonObject> =
        (this[name] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

    private fun JsonObject.texts(name: String): List<String> = this[name].texts()

    private fun JsonElement?.texts(): List<String> = when (this) {
        is JsonArray -> mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } }.distinct()
        is JsonPrimitive -> listOfNotNull(contentOrNull?.trim()?.ifEmpty { null })
        else -> emptyList()
    }

    /** People or genres. A single text can be several of them. */
    private fun JsonObject.names(vararg names: String): List<String> =
        names.map { this[it] }.firstNotNullOfOrNull { found ->
            (if (found is JsonPrimitive) found.contentOrNull.orEmpty().split(',').map { it.trim() } else found.texts())
                .filter { it.isNotEmpty() }.distinct().ifEmpty { null }
        }.orEmpty()

    /** Where newer add-ons put them. */
    private fun JsonObject.links(vararg categories: String): List<String> =
        objects("links").filter { it.text("category")?.lowercase() in categories }.mapNotNull { it.text("name") }.distinct()

    private val PLAYABLE = setOf("http", "https", "rtmp", "rtsp")
}
