/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.parser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * The DRM properties of inputstream.adaptive 21.5+ (#116), turned into the licence type and
 * licence string OpenTV already stores for the older `license_type` / `license_key` pair (see
 * [app.opentv.player.StreamSpec]), so playback takes the same path whichever form the playlist
 * used.
 *
 * - `#KODIPROP:inputstream.adaptive.drm_legacy=<key system>|<licence URL or kid:key,…>|<headers>`
 * - `#KODIPROP:inputstream.adaptive.drm={"<key system>":{"license":{…}}}`
 *
 * A licence server comes out as `url|Name=value&…` (headers URL-encoded, Kodi's own form);
 * ClearKey keys as `kid:key,kid:key`. Anything that can't be read gives null, and the channel
 * plays without DRM rather than the playlist failing to load.
 *
 * Reference: https://github.com/xbmc/inputstream.adaptive/wiki/Integration-DRM
 */
object KodiDrm {

    data class Licence(val type: String, val key: String?)

    private const val CLEARKEY = "org.w3.clearkey"
    private const val WIDEVINE = "com.widevine.alpha"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Key systems Media3 can use here, in Kodi's names. PlayReady and WisePlay are skipped. */
    private fun supported(keySystem: String): String? = when (keySystem.trim().lowercase()) {
        CLEARKEY, "clearkey" -> CLEARKEY
        WIDEVINE, "widevine" -> WIDEVINE
        else -> null
    }

    /** `inputstream.adaptive.drm_legacy`. */
    fun parseLegacy(value: String): Licence? {
        val parts = value.trim().split('|')
        val type = supported(parts[0]) ?: return null
        val licence = parts.getOrNull(1)?.trim().orEmpty()
        val headers = parts.getOrNull(2)?.trim().orEmpty()
        return when {
            licence.isEmpty() -> if (type == WIDEVINE) Licence(type, null) else null
            isUrl(licence) -> Licence(type, withHeaders(licence, headers))
            licence.startsWith("data:", ignoreCase = true) -> Licence(type, licence)
            type == CLEARKEY -> keyPairs(licence)?.let { Licence(type, it) }
            else -> null
        }
    }

    /** `inputstream.adaptive.drm`. Throws nothing; null when no usable key system is in it. */
    fun parseJson(value: String): Licence? {
        val root = runCatching { json.parseToJsonElement(value.trim()) }.getOrNull() as? JsonObject
            ?: return null
        // Kodi picks the "most suitable" system, and `priority` (1 = first) overrides that. Here:
        // lowest priority first, then the order the playlist wrote them in.
        val candidates = root.entries.mapIndexedNotNull { index, (name, config) ->
            val type = supported(name) ?: return@mapIndexedNotNull null
            val obj = config as? JsonObject ?: return@mapIndexedNotNull null
            val priority = (obj["priority"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 } ?: Int.MAX_VALUE
            Triple(priority, index, type to obj)
        }.sortedWith(compareBy({ it.first }, { it.second }))
        return candidates.firstNotNullOfOrNull { (_, _, entry) -> licenceOf(entry.first, entry.second) }
    }

    private fun licenceOf(type: String, config: JsonObject): Licence? {
        val license = config["license"] as? JsonObject
            // A key system with no licence block still says which DRM the manifest needs.
            ?: return if (type == WIDEVINE) Licence(type, null) else null
        val serverUrl = license.string("server_url")
        val keyIds = license["keyids"] as? JsonObject
        if (type == CLEARKEY && keyIds != null && keyIds.isNotEmpty()) {
            val pairs = keyIds.entries.joinToString(",") { (kid, key) ->
                "$kid:${(key as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()}"
            }
            keyPairs(pairs)?.let { return Licence(type, it) }
        }
        if (serverUrl != null) {
            if (serverUrl.startsWith("data:", ignoreCase = true)) {
                return if (type == CLEARKEY) Licence(type, serverUrl) else null
            }
            if (isUrl(serverUrl)) {
                val url = serverUrl + license.string("req_params").orEmpty()
                return Licence(type, withHeaders(url, license.string("req_headers").orEmpty()))
            }
        }
        return if (type == WIDEVINE && serverUrl == null && keyIds == null) Licence(type, null) else null
    }

    /** `kid:key,kid:key`, each half 32 hex digits (or base64 of 16 bytes); null if any is bad. */
    private fun keyPairs(raw: String): String? {
        val pairs = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (pairs.isEmpty()) return null
        val ok = pairs.all { pair ->
            val halves = pair.split(':')
            halves.size == 2 && halves.all { app.opentv.player.StreamSpec.toBase64Url(it) != null }
        }
        return if (ok) pairs.joinToString(",") else null
    }

    private fun withHeaders(url: String, headers: String): String =
        if (headers.isBlank()) url else "$url|$headers"

    private fun isUrl(s: String) =
        s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
}
