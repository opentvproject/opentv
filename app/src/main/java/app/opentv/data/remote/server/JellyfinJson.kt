/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reads a Jellyfin or Emby answer one field at a time, and never throws: a field that is missing,
 * or isn't what it should be, is null. So an odd row costs that row and not the whole library.
 *
 * These sit in an object, and are imported by name where they are used, because the other servers'
 * clients live in this package too.
 */
internal object JellyfinJson {

    /** Both servers count time in ticks of 100 nanoseconds. */
    const val TICKS_PER_MILLI = 10_000L

    val JsonElement?.fields: JsonObject? get() = this as? JsonObject

    fun JsonObject?.child(name: String): JsonObject? = this?.get(name) as? JsonObject

    fun JsonObject?.list(name: String): JsonArray? = this?.get(name) as? JsonArray

    fun JsonObject?.children(name: String): List<JsonObject> = list(name)?.filterIsInstance<JsonObject>().orEmpty()

    fun JsonObject?.text(name: String): String? = this?.get(name).words

    fun JsonObject?.texts(name: String): List<String> = list(name)?.mapNotNull { it.words }.orEmpty()

    fun JsonObject?.flag(name: String): Boolean = text(name).toBoolean()

    fun JsonObject?.int(name: String): Int? = text(name)?.substringBefore('.')?.toIntOrNull()

    fun JsonObject?.decimal(name: String): Double? = text(name)?.toDoubleOrNull()

    /** A length or position, from ticks to milliseconds. */
    fun JsonObject?.millis(name: String): Long? =
        text(name)?.substringBefore('.')?.toLongOrNull()?.div(TICKS_PER_MILLI)

    /**
     * A date and time, as milliseconds since 1970. Null for the year 1, which is how both servers
     * write "never". Dates come with up to seven digits after the seconds, and with or without a
     * time zone; one without is UTC.
     */
    fun JsonObject?.date(name: String): Long? {
        val written = text(name) ?: return null
        val at = runCatching { OffsetDateTime.parse(written).toInstant() }
            .recoverCatching { LocalDateTime.parse(written).toInstant(ZoneOffset.UTC) }
            .getOrNull()
        return at?.toEpochMilli()?.takeIf { it > 0 }
    }

    private val JsonElement?.words: String?
        get() = (this as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
}
