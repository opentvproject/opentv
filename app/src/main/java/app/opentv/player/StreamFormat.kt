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
import androidx.media3.common.Tracks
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

        /** A live playlist address returned media. Let the progressive extractors inspect it. */
        RETRY_AS_PROGRESSIVE,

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
     * @param wasOn a broadcast that has been playing from this address. Whatever comes in its place now
     *   says nothing about its format: the server isn't back yet.
     * @param allowProgressive the failing item is a direct live channel that has yet to start.
     */
    fun recoveryFor(
        errorCode: Int,
        cause: Throwable?,
        declaredMimeType: String?,
        isHlsFallback: Boolean = false,
        wasOn: Boolean = false,
        allowProgressive: Boolean = false,
    ): Recovery {
        // A tuner said what is wrong, and asking again would only get the same answer.
        if (PlaybackErrors.describeTuner(PlaybackErrors.tunerReason(cause)) != null) return Recovery.GIVE_UP
        if (wasOn) return Recovery.RESTART
        // Both readings have failed. Never bounce from one format fallback into the other.
        val alreadyRetried = isHlsFallback || declaredMimeType == MimeTypes.VIDEO_MP2T
        if (alreadyRetried && isParsingError(errorCode, cause)) return Recovery.GIVE_UP
        // A live playlist address can redirect straight to the broadcast (#216).
        if (allowProgressive && declaredMimeType == MimeTypes.APPLICATION_M3U8 &&
            errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
        ) return Recovery.RETRY_AS_PROGRESSIVE
        if (!isUnsupportedContainer(errorCode, cause)) return Recovery.RESTART
        // Nothing recognised the bytes as a file. If we guessed, the likeliest reason is an HLS
        // playlist behind an address with no extension: try once more as HLS. If the type was
        // declared, there is nothing else to try, and reconnecting reads the same bytes again.
        return if (declaredMimeType == null) Recovery.RETRY_AS_HLS else Recovery.GIVE_UP
    }

    /**
     * Whether this device has no way to play the stream, as opposed to something having gone wrong
     * with it. A version in another format would play.
     *
     * @param started the stream had been playing. A decoder that gives up then has usually been fed
     *   a damaged broadcast, and will do better on the next try. What no longer looks like a stream
     *   at all is a server in trouble.
     */
    fun isBeyondDevice(errorCode: Int, cause: Throwable?, started: Boolean): Boolean = when (errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> true
        PlaybackException.ERROR_CODE_DECODING_FAILED -> !started
        else -> !started && isUnsupportedContainer(errorCode, cause)
    }

    /** There is a picture, or sound, and this device can't decode any version of it that is there. */
    fun lacksDecoder(tracks: Tracks): Boolean = listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO).any { type ->
        tracks.containsType(type) && !tracks.isTypeSupported(type, /* allowExceedsCapabilities = */ true)
    }

    /** The stream arrived but could not be read: a container or playlist error. */
    fun isParsingError(errorCode: Int, cause: Throwable?): Boolean =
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
     * A tuner that gives its reason has thought about it for some seconds already, and is only
     * asked again while the channel that was on until now may still be letting go of it.
     * Returns null for HTTP statuses this policy has no opinion on, so Media3's default applies.
     *
     * @param linkWorked it was playing from a link that a portal or a server had given out for it. Those
     *   run out, and then it takes another one, and no patience, to go on.
     */
    fun loadRetryDelayMillis(exception: Throwable, httpStatus: Int?, errorCount: Int, linkWorked: Boolean = false): Long? {
        if (exception is ParserException) return C.TIME_UNSET
        val tunerReason = PlaybackErrors.tunerReason(exception)
        if (PlaybackErrors.describeTuner(tunerReason) != null) {
            return if (PlaybackErrors.isTunerTaken(tunerReason) && errorCount <= TUNER_RETRIES) backoffFor(errorCount) else C.TIME_UNSET
        }
        return when (httpStatus) {
            401, 404, 410 -> C.TIME_UNSET
            // The connection before this one may still count, for a second or so.
            403 -> if (linkWorked && errorCount > LINK_RETRIES) C.TIME_UNSET else backoffFor(errorCount)
            405, 429, 500, 502, 503, 504 -> backoffFor(errorCount)
            null -> backoffFor(errorCount) // network blips
            else -> null
        }
    }

    const val MAX_LOAD_RETRIES = 5
    private const val TUNER_RETRIES = 2
    private const val LINK_RETRIES = 2
    private const val INITIAL_BACKOFF_MILLIS = 500L
    private const val MAX_BACKOFF_MILLIS = 8_000L

    private fun backoffFor(errorCount: Int): Long =
        if (errorCount > MAX_LOAD_RETRIES) C.TIME_UNSET
        else minOf(INITIAL_BACKOFF_MILLIS * (1L shl (errorCount - 1)), MAX_BACKOFF_MILLIS)
}
