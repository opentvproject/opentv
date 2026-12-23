/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * One JSON object from Plex, read without trusting its shape.
 *
 * Plex writes the same field as a number in one answer and as text in the next, and leaves out
 * whatever it has nothing to say about. Nothing here throws: a field that is missing, empty or of
 * the wrong type is null, so an odd row costs that row and never the whole library.
 */
internal class PlexJson private constructor(private val fields: JsonObject) {

    /** Text, or a number or true/false written as text. Null when there is nothing in it. */
    fun text(name: String): String? =
        (fields[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    fun long(name: String): Long? = text(name)?.toLongOrNull() ?: double(name)?.toLong()

    fun int(name: String): Int? = long(name)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

    fun double(name: String): Double? = text(name)?.toDoubleOrNull()?.takeIf { it.isFinite() }

    /** Plex says yes as `true` in some places and as `1` in others. */
    fun flag(name: String): Boolean = text(name).let { it == "1" || it.equals("true", ignoreCase = true) }

    fun child(name: String): PlexJson? = (fields[name] as? JsonObject)?.let(::PlexJson)

    /** The objects in a list. Empty when there is no such list; anything in it that isn't an object is left out. */
    fun list(name: String): List<PlexJson> = objects(fields[name])

    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        /** Null when [body] isn't a JSON object: an error page, say, or nothing at all. */
        fun parse(body: String): PlexJson? = (element(body) as? JsonObject)?.let(::PlexJson)

        /** The same for an answer that is a bare list, which is how plex.tv sends its servers. */
        fun parseList(body: String): List<PlexJson>? = (element(body) as? JsonArray)?.let(::objects)

        private fun objects(element: JsonElement?): List<PlexJson> =
            (element as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::PlexJson) }

        private fun element(body: String): JsonElement? = try {
            json.parseToJsonElement(body)
        } catch (e: SerializationException) {
            null
        }
    }
}
