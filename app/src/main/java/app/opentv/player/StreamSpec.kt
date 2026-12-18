/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * A stream address plus what it takes to open it: request headers and, for protected streams,
 * the DRM licence.
 *
 * Stored as one string in Kodi's own form — `url|Name=value&Name2=value` — which plenty of
 * playlists already use for headers, so a channel row needs no extra columns. The licence rides
 * along under two OpenTV-specific names, read from a playlist's `#KODIPROP` lines.
 *
 * Everything that opens a channel's stream goes through [parse], so a header or a key never
 * leaks into a URL that is fetched as-is.
 */
data class StreamSpec(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** `clearkey` or `com.widevine.alpha`, as Kodi's inputstream.adaptive names them. */
    val licenseType: String? = null,
    /**
     * A licence server URL, optionally followed by Kodi's `|Name=value&…` request headers; or
     * ClearKey keys: `kid:key[,kid:key]` in hex, a JSON key set, or a `data:` URI holding one.
     */
    val licenseKey: String? = null,
) {
    val isClearKey: Boolean get() = licenseType.equals("clearkey", ignoreCase = true) ||
        licenseType.equals("org.w3.clearkey", ignoreCase = true)
    val isWidevine: Boolean get() = licenseType.equals("com.widevine.alpha", ignoreCase = true) ||
        licenseType.equals("widevine", ignoreCase = true)

    /** The licence is a server to ask, rather than keys written into the playlist. */
    val licenseIsUrl: Boolean get() = licenseKey?.let {
        it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
    } == true

    /** The licence server to ask, without any `|headers` Kodi put after it. */
    val licenseUrl: String? get() = licenseKey?.takeIf { licenseIsUrl }?.substringBefore('|')?.trim()

    /**
     * Headers for the licence request: the channel's own (User-Agent, Origin, Referer… — a
     * licence server checks the same things the CDN does), then any written after the licence
     * URL, which win. Kodi's old `license_key` adds `|body|response` fields after the headers;
     * those are not supported and are dropped.
     */
    val licenseRequestHeaders: Map<String, String> get() {
        val extra = licenseKey?.takeIf { licenseIsUrl }?.split('|')?.getOrNull(1)
            ?.let(::parseHeaderList).orEmpty()
        return headers.filterKeys { name -> extra.keys.none { it.equals(name, ignoreCase = true) } } + extra
    }

    /** The header a player should send as its User-Agent, if the playlist set one for this channel. */
    val userAgent: String? get() = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value

    /** Every header to send: the playlist's own, with [defaultUserAgent] unless it set one. */
    fun requestHeaders(defaultUserAgent: String): Map<String, String> =
        mapOf("User-Agent" to (userAgent ?: defaultUserAgent)) +
            headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }

    fun encode(): String {
        val extras = buildList {
            headers.forEach { (k, v) -> add(enc(k) + "=" + enc(v)) }
            licenseType?.let { add("$LICENSE_TYPE=" + enc(it)) }
            licenseKey?.let { add("$LICENSE_KEY=" + enc(it)) }
        }
        return if (extras.isEmpty()) url else url + "|" + extras.joinToString("&")
    }

    /**
     * The JSON key set ClearKey wants (W3C EME form), built from the playlist's keys; null when
     * the keys aren't in a form we can read, or the licence is a server instead.
     */
    fun clearKeyJson(): String? {
        val raw = licenseKey?.trim()?.takeIf { it.isNotEmpty() && !licenseIsUrl } ?: return null
        if (raw.startsWith("{")) return raw
        if (raw.startsWith("data:", ignoreCase = true)) return dataUriJson(raw)
        val keys = raw.split(',').mapNotNull { pair ->
            val parts = pair.trim().split(':')
            if (parts.size != 2) return@mapNotNull null
            val kid = toBase64Url(parts[0]) ?: return@mapNotNull null
            val key = toBase64Url(parts[1]) ?: return@mapNotNull null
            """{"kty":"oct","kid":"$kid","k":"$key"}"""
        }
        if (keys.isEmpty()) return null
        return """{"keys":[${keys.joinToString(",")}],"type":"temporary"}"""
    }

    companion object {
        const val LICENSE_TYPE = "opentv-license-type"
        const val LICENSE_KEY = "opentv-license-key"

        fun parse(raw: String): StreamSpec {
            val bar = raw.indexOf('|')
            if (bar < 0) return StreamSpec(raw.trim())
            val url = raw.substring(0, bar).trim()
            val headers = LinkedHashMap<String, String>()
            var licenseType: String? = null
            var licenseKey: String? = null
            raw.substring(bar + 1).split('&').forEach { pair ->
                val eq = pair.indexOf('=')
                if (eq <= 0) return@forEach
                val name = dec(pair.substring(0, eq)).trim()
                val value = dec(pair.substring(eq + 1)).trim()
                when {
                    name.equals(LICENSE_TYPE, true) -> licenseType = value
                    name.equals(LICENSE_KEY, true) -> licenseKey = value
                    name.isNotEmpty() -> headers[name] = value
                }
            }
            return StreamSpec(url, headers, licenseType, licenseKey)
        }

        /** Kodi's `Name=value&Name2=value` header list (inputstream.adaptive.stream_headers). */
        fun parseHeaderList(raw: String): Map<String, String> {
            val headers = LinkedHashMap<String, String>()
            raw.split('&').forEach { pair ->
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val name = dec(pair.substring(0, eq)).trim()
                    if (name.isNotEmpty()) headers[name] = dec(pair.substring(eq + 1)).trim()
                }
            }
            return headers
        }

        /** `data:application/json;base64,…` (or percent-encoded) → the JSON key set in it. */
        private fun dataUriJson(uri: String): String? {
            val comma = uri.indexOf(',')
            if (comma < 0) return null
            val meta = uri.substring(5, comma)
            val payload = uri.substring(comma + 1)
            val text = if (meta.endsWith(";base64", ignoreCase = true)) {
                payload.replace('-', '+').replace('_', '/').decodeBase64()?.utf8()
            } else {
                dec(payload)
            }
            return text?.trim()?.takeIf { it.startsWith("{") }
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun dec(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

        /** A hex (32 chars) or base64 key id / key, as base64url without padding. */
        internal fun toBase64Url(value: String): String? {
            val v = value.trim()
            val bytes = if (v.length % 2 == 0 && v.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                ByteArray(v.length / 2) { i -> v.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
            } else {
                v.replace('-', '+').replace('_', '/').decodeBase64()?.toByteArray()
            } ?: return null
            if (bytes.size != 16) return null
            return bytes.toByteString().base64Url().trimEnd('=')
        }
    }
}
