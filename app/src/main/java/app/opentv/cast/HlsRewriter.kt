/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Rewrites an HLS playlist so every address in it points back at the phone.
 *
 * A Chromecast fetches HLS the way a web page does, so the provider's server has to allow
 * cross-origin requests, and almost none do. It also cannot send the User-Agent or Referer a
 * provider insists on. Passing the playlist and its segments through the phone fixes both: the
 * phone asks the provider with the right headers and answers the Chromecast with the
 * permission it wants. The provider's address, login included, never reaches the television.
 */
object HlsRewriter {

    /**
     * [playlist] as fetched from [baseUrl], with each segment, variant, key, map and rendition
     * address replaced by [proxied] of its absolute form.
     */
    fun rewrite(playlist: String, baseUrl: String, proxied: (String) -> String): String {
        val base = baseUrl.toHttpUrlOrNull()
        // What isn't a web address, such as a key that is in the playlist itself, stays as it is.
        fun through(ref: String): String = base?.resolve(ref.trim())?.let { proxied(it.toString()) } ?: ref.trim()
        return playlist.lineSequence().joinToString("\n") { raw ->
            val line = raw.trimEnd('\r')
            when {
                line.isBlank() -> line
                line.startsWith("#") ->
                    if (URI_TAGS.any { line.startsWith(it) }) {
                        URI_ATTRIBUTE.replace(line) { m -> "URI=\"" + through(m.groupValues[1]) + "\"" }
                    } else line
                else -> through(line)
            }
        }
    }

    /**
     * [playlist] with a word on how far from its end to stay, if that is too little to play on.
     *
     * A Chromecast stays three pieces away from the end of a channel, and doesn't start before it has
     * ten seconds in hand. With short pieces it would wait for those for ever.
     */
    fun withEnoughInHand(playlist: String): String {
        if (FIXED_TAGS.any { it in playlist }) return playlist
        val pieces = PIECE.findAll(playlist).mapNotNull { it.groupValues[1].toDoubleOrNull() }.toList()
        if (pieces.isEmpty() || pieces.takeLast(3).sum() >= ENOUGH_SECONDS) return playlist
        // The standard asks for three times the target duration at the least.
        val target = TARGET.find(playlist)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val away = String.format(java.util.Locale.US, "%.1f", maxOf(ENOUGH_SECONDS, 3 * target))
        return playlist.replaceFirst("#EXTM3U", "#EXTM3U\n#EXT-X-SERVER-CONTROL:HOLD-BACK=$away")
    }

    /** Whether [body] is a playlist at all, rather than an error page served with a 200. */
    fun looksLikePlaylist(body: String): Boolean = body.trimStart('﻿', ' ', '\n', '\r', '\t').startsWith("#EXTM3U")

    private const val ENOUGH_SECONDS = 12.0
    private val PIECE = Regex("#EXTINF:([0-9.]+)")
    private val TARGET = Regex("#EXT-X-TARGETDURATION:([0-9.]+)")
    /** It has an end, only grows, or says itself how far to stay away. */
    private val FIXED_TAGS = listOf("#EXT-X-ENDLIST", "#EXT-X-PLAYLIST-TYPE", "#EXT-X-SERVER-CONTROL")

    private val URI_ATTRIBUTE = Regex("URI=\"([^\"]*)\"")
    private val URI_TAGS = listOf(
        "#EXT-X-KEY", "#EXT-X-SESSION-KEY", "#EXT-X-MAP", "#EXT-X-MEDIA", "#EXT-X-I-FRAME-STREAM-INF",
        "#EXT-X-PRELOAD-HINT", "#EXT-X-RENDITION-REPORT", "#EXT-X-PART", "#EXT-X-SESSION-DATA",
    )
}
