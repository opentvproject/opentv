/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Just enough of an HLS playlist for the recorder: which variant to pull, and which media
 * segments (with their init section, byte range and AES-128 key) make up the stream.
 */
sealed class HlsPlaylist {

    /** A master playlist: one entry per quality. */
    data class Master(val variants: List<Variant>) : HlsPlaylist() {
        /** The highest quality on offer. */
        fun bestVariant(): Variant? = variants.maxByOrNull { it.bandwidth }
    }

    /**
     * One quality. [audioUrl] is set when its sound comes as a playlist of its own rather than
     * inside the picture's segments; the two then have to be recorded side by side and joined.
     */
    data class Variant(val url: String, val bandwidth: Long, val audioUrl: String? = null)

    /** A media playlist: the segments themselves. */
    data class Media(
        val segments: List<Segment>,
        val targetDurationSeconds: Int,
        /** True when the playlist is complete and no more segments will be added. */
        val ended: Boolean,
    ) : HlsPlaylist()

    data class Segment(
        /** Media sequence number: unique and increasing, so a re-fetch can tell old from new. */
        val sequence: Long,
        val url: String,
        val range: ByteRange? = null,
        /** The fMP4 init section this segment needs first; null for MPEG-TS segments. */
        val init: Init? = null,
        val key: Key? = null,
        /** It doesn't join on to the one before: an advert, another programme, an encoder that has started again. */
        val afterBreak: Boolean = false,
        /** How long it lasts, as far as the playlist says so. */
        val seconds: Double = 0.0,
    )

    data class Init(val url: String, val range: ByteRange? = null)

    data class ByteRange(val offset: Long, val length: Long) {
        val header: String get() = "bytes=$offset-${offset + length - 1}"
    }

    /** An AES-128 key. [iv] is null when the playlist leaves it to the segment's sequence number. */
    data class Key(val url: String, val iv: ByteArray?) {
        override fun equals(other: Any?): Boolean =
            other is Key && url == other.url && (iv?.contentEquals(other.iv) ?: (other.iv == null))

        override fun hashCode(): Int = 31 * url.hashCode() + (iv?.contentHashCode() ?: 0)
    }

    /** The playlist can't be recorded as it stands (for example, DRM the recorder can't undo). */
    class Unsupported(message: String) : java.io.IOException(message)

    companion object {
        private const val HEADER = "#EXTM3U"

        /** True when a response's first bytes are an HLS playlist rather than video. */
        fun looksLikePlaylist(firstBytes: ByteArray): Boolean {
            // Skip a UTF-8 byte order mark and leading whitespace.
            var start = 0
            if (firstBytes.size >= 3 && firstBytes[0] == 0xEF.toByte() &&
                firstBytes[1] == 0xBB.toByte() && firstBytes[2] == 0xBF.toByte()
            ) {
                start = 3
            }
            while (start < firstBytes.size && firstBytes[start].toInt().toChar().isWhitespace()) start++
            if (firstBytes.size - start < HEADER.length) return false
            return HEADER.indices.all { firstBytes[start + it] == HEADER[it].code.toByte() }
        }

        /** Parse [text], resolving every address against [baseUrl] (the playlist's own, after redirects). */
        fun parse(text: String, baseUrl: String): HlsPlaylist {
            val lines = text.lineSequence().map { it.trim().removePrefix("\uFEFF") }.filter { it.isNotEmpty() }.toList()
            return if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) parseMaster(lines, baseUrl) else parseMedia(lines, baseUrl)
        }

        private fun parseMaster(lines: List<String>, baseUrl: String): Master {
            // The sound each audio group plays by default. A rendition without a URI is carried
            // inside the variant's own segments, so it maps to null.
            val audioByGroup = lines
                .filter { it.startsWith("#EXT-X-MEDIA:") }
                .map { attributes(it) }
                .filter { it["TYPE"] == "AUDIO" && it["GROUP-ID"] != null }
                .groupBy { it.getValue("GROUP-ID") }
                .mapValues { (_, renditions) ->
                    val chosen = renditions.firstOrNull { it["DEFAULT"] == "YES" } ?: renditions.first()
                    chosen["URI"]?.takeIf { it.isNotEmpty() }?.let { resolve(baseUrl, it) }
                }

            val variants = ArrayList<Variant>()
            var pending: Map<String, String>? = null
            for (line in lines) {
                when {
                    line.startsWith("#EXT-X-STREAM-INF:") -> pending = attributes(line)
                    line.startsWith("#") -> Unit
                    pending != null -> {
                        val url = resolve(baseUrl, line)
                        if (url != null) {
                            variants += Variant(
                                url = url,
                                bandwidth = pending["BANDWIDTH"]?.toLongOrNull() ?: 0L,
                                audioUrl = pending["AUDIO"]?.let { audioByGroup[it] },
                            )
                        }
                        pending = null
                    }
                }
            }
            return Master(variants)
        }

        private fun parseMedia(lines: List<String>, baseUrl: String): Media {
            val segments = ArrayList<Segment>()
            var sequence = 0L
            var targetDuration = 0
            var ended = false
            var init: Init? = null
            var key: Key? = null
            var range: ByteRange? = null
            var previousRangeEnd = 0L
            var broken = false
            var seconds = 0.0

            for (line in lines) {
                when {
                    line.startsWith("#EXT-X-MEDIA-SEQUENCE:") ->
                        sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                    line.startsWith("#EXT-X-TARGETDURATION:") ->
                        targetDuration = line.substringAfter(':').trim().toDoubleOrNull()?.toInt() ?: 0
                    line.startsWith("#EXTINF:") -> seconds = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                    line.startsWith("#EXT-X-ENDLIST") -> ended = true
                    line == "#EXT-X-DISCONTINUITY" -> broken = true
                    line.startsWith("#EXT-X-MAP:") -> {
                        val attrs = attributes(line)
                        val url = attrs["URI"]?.let { resolve(baseUrl, it) }
                        init = url?.let { Init(it, attrs["BYTERANGE"]?.let { r -> byteRange(r, 0L) }) }
                    }
                    line.startsWith("#EXT-X-KEY:") -> {
                        val attrs = attributes(line)
                        key = when (val method = attrs["METHOD"] ?: "NONE") {
                            "NONE" -> null
                            "AES-128" -> {
                                val url = attrs["URI"]?.let { resolve(baseUrl, it) }
                                    ?: throw Unsupported("AES-128 key without an address")
                                Key(url, attrs["IV"]?.let { hexBytes(it) })
                            }
                            else -> throw Unsupported("Protected stream ($method)")
                        }
                    }
                    line.startsWith("#EXT-X-BYTERANGE:") -> {
                        range = byteRange(line.substringAfter(':'), previousRangeEnd)
                    }
                    line.startsWith("#") -> Unit
                    else -> {
                        val url = resolve(baseUrl, line)
                        if (url != null) segments += Segment(sequence, url, range, init, key, broken, seconds)
                        previousRangeEnd = range?.let { it.offset + it.length } ?: 0L
                        range = null
                        broken = false
                        seconds = 0.0
                        sequence++
                    }
                }
            }
            return Media(segments, targetDuration, ended)
        }

        /** `length[@offset]`; without an offset the range carries on from where the last one ended. */
        private fun byteRange(raw: String, continueFrom: Long): ByteRange? {
            val parts = raw.trim().trim('"').split('@')
            val length = parts[0].trim().toLongOrNull() ?: return null
            val offset = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: continueFrom
            return ByteRange(offset, length)
        }

        /** The `NAME=value,NAME="quoted, value"` list after a tag's colon. */
        internal fun attributes(line: String): Map<String, String> {
            val raw = line.substringAfter(':', "")
            val out = LinkedHashMap<String, String>()
            var i = 0
            while (i < raw.length) {
                val eq = raw.indexOf('=', i)
                if (eq < 0) break
                val name = raw.substring(i, eq).trim()
                var end: Int
                val value: String
                if (eq + 1 < raw.length && raw[eq + 1] == '"') {
                    val close = raw.indexOf('"', eq + 2).let { if (it < 0) raw.length else it }
                    value = raw.substring(eq + 2, close)
                    end = raw.indexOf(',', close).let { if (it < 0) raw.length else it }
                } else {
                    end = raw.indexOf(',', eq + 1).let { if (it < 0) raw.length else it }
                    value = raw.substring(eq + 1, end).trim()
                }
                out[name] = value
                i = end + 1
            }
            return out
        }

        private fun hexBytes(raw: String): ByteArray? {
            val hex = raw.trim().removePrefix("0x").removePrefix("0X").padStart(32, '0')
            if (hex.length != 32) return null
            return runCatching { ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull()
        }

        private fun resolve(baseUrl: String, reference: String): String? =
            baseUrl.toHttpUrlOrNull()?.resolve(reference)?.toString()
    }
}
