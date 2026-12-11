/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException

/**
 * Which kind of stream a channel address is, and what to do when the guess is wrong.
 *
 * Media3 picks HLS only when the address ends in `.m3u8` or the item says so; anything else is
 * opened as a plain file and sniffed. Plenty of IPTV addresses carry no extension at all
 * (`/play?id=1`, a short link that redirects to a playlist), so an HLS channel gets sniffed as a
 * file and fails with "unsupported container" while VLC plays it. (#43)
 *
 * Pure functions, so the decisions are unit-tested without a player.
 */
@OptIn(UnstableApi::class)
internal object StreamFormat {

    /** Query names playlists and panels use to say which container they want back. */
    private val FORMAT_PARAMS = setOf("type", "output", "extension", "ext", "format", "container")

    /** What to do after a playback error. */
    enum class Recovery {
        /** Open the same address again, declared as HLS. */
        RETRY_AS_HLS,

        /** Reconnect the same way: the provider may have dropped us. */
        RESTART,

        /** Show the error. Reconnecting would only fail the same way. */
        GIVE_UP,
    }

    /**
     * The MIME type to declare for [url] up front, or null to let Media3 work it out.
     *
     * HLS is declared when the path ends in `.m3u8` or a query parameter asks for it
     * (`?type=m3u8`, `output=hls`, `extension=m3u8`), which is how Xtream-style panels and
     * proxies spell it when the path itself has no extension.
     */
    fun declaredMimeType(url: String): String? = if (isHls(url)) MimeTypes.APPLICATION_M3U8 else null

    /** The address says it is an HLS playlist, by its path or by a format parameter. */
    fun isHls(url: String): Boolean {
        val withoutFragment = url.substringBefore('#')
        val path = withoutFragment.substringBefore('?')
        if (path.endsWith(".m3u8", ignoreCase = true)) return true
        val query = withoutFragment.substringAfter('?', missingDelimiterValue = "")
        if (query.isEmpty()) return false
        return query.split('&').any { pair ->
            val name = pair.substringBefore('=').lowercase()
            val value = pair.substringAfter('=', missingDelimiterValue = "").lowercase()
            name in FORMAT_PARAMS && (value == "m3u8" || value == "hls")
        }
    }

    /**
     * What to do after a playback error.
     *
     * @param errorCode the [PlaybackException.errorCode].
     * @param cause the exception behind it.
     * @param declaredMimeType the MIME type the failing item was prepared with; null when Media3
     *   was left to guess.
     * @param isHlsFallback the failing item was already the retry as HLS.
     */
    fun recoveryFor(
        errorCode: Int,
        cause: Throwable?,
        declaredMimeType: String?,
        isHlsFallback: Boolean = false,
    ): Recovery {
        // Read as HLS it could not be parsed either: the stream is neither, and reading it again
        // either way gives the same bytes.
        if (isHlsFallback && isParsingError(errorCode, cause)) return Recovery.GIVE_UP
        if (!isUnsupportedContainer(errorCode, cause)) return Recovery.RESTART
        // Nothing recognised the bytes as a file. If we guessed, the likeliest reason is an HLS
        // playlist behind an address with no extension: try once more as HLS. If the type was
        // declared, there is nothing else to try, and reconnecting reads the same bytes again.
        return if (declaredMimeType == null) Recovery.RETRY_AS_HLS else Recovery.GIVE_UP
    }

    /** The stream arrived but could not be read: a container or playlist error. */
    private fun isParsingError(errorCode: Int, cause: Throwable?): Boolean =
        errorCode in PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED..
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
            cause is ParserException

    /** No extractor recognised the stream's bytes. */
    fun isUnsupportedContainer(errorCode: Int, cause: Throwable?): Boolean =
        errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            cause is UnrecognizedInputFormatException

    /**
     * How long to wait before loading again after [exception], or [C.TIME_UNSET] to fail now.
     *
     * A stream that could not be parsed reads the same bytes on every retry, so those fail at
     * once instead of after five backed-off retries; the error handler then decides whether
     * another container is worth trying. Network errors (no HTTP status) back off and retry.
     * Returns null for HTTP statuses this policy has no opinion on, so Media3's default applies.
     */
    fun loadRetryDelayMillis(exception: Throwable, httpStatus: Int?, errorCount: Int): Long? {
        if (exception is ParserException) return C.TIME_UNSET
        return when (httpStatus) {
            401, 404, 410 -> C.TIME_UNSET
            403, 405, 429, 500, 502, 503, 504 -> backoffFor(errorCount)
            null -> backoffFor(errorCount) // network blips
            else -> null
        }
    }

    const val MAX_LOAD_RETRIES = 5
    private const val INITIAL_BACKOFF_MILLIS = 500L
    private const val MAX_BACKOFF_MILLIS = 8_000L

    private fun backoffFor(errorCount: Int): Long =
        if (errorCount > MAX_LOAD_RETRIES) C.TIME_UNSET
        else minOf(INITIAL_BACKOFF_MILLIS * (1L shl (errorCount - 1)), MAX_BACKOFF_MILLIS)
}
