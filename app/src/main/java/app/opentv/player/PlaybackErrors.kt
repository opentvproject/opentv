/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import app.opentv.R
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Turns a [PlaybackException] into something a person can act on.
 *
 * "ERROR_CODE_IO_BAD_HTTP_STATUS" tells a user nothing. Worse, the habit of showing a raw
 * error code on screen is what led one player to *remove* its 403 display entirely as a
 * "fix" — hiding the symptom while the stream still failed. The right answer is to say what
 * probably went wrong and what to try.
 */
@OptIn(UnstableApi::class)
object PlaybackErrors {

    fun describe(context: Context, error: PlaybackException): String {
        (error.cause as? HttpDataSource.InvalidResponseCodeException)?.let {
            return describeTuner(tunerReason(it)) ?: describeHttpStatus(it.responseCode)
        }
        describeNetwork(error.cause)?.let { return it }

        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> LOST_CONNECTION

            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> WEB_PAGE

            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> unsupportedContainer(context)

            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
                "This stream is malformed and can't be played."

            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ->
                "This device has no decoder for that format."

            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                "This device can't decode that video format. A different quality may work."

            PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED ->
                "This channel is protected with DRM this device doesn't support."

            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
            PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
            PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION,
            PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
            PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
            PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED,
            PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED,
            PlaybackException.ERROR_CODE_DRM_UNSPECIFIED ->
                "This channel is protected and its key didn't work. The keys in the playlist may " +
                    "have expired — refresh the playlist."

            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ->
                "Playback fell too far behind the live edge. Reloading."

            else -> "Playback failed (${error.errorCodeName})."
        }
    }

    const val LOST_CONNECTION = "Lost connection to the server."

    const val WEB_PAGE = "The server sent a web page instead of a stream. The link may have expired."

    /** How much of an answer [isWebPage] should see: at least one packet of a transport stream. */
    const val TELLING_BYTES = 256L

    /**
     * For whatever copies a stream without looking into it: whether the answer is a web page instead, or
     * a line of text. What the server calls it doesn't settle that. Scripts that pass a channel on often
     * leave it at "text/html", so it also has to begin like text.
     */
    fun isWebPage(contentType: String?, beginning: ByteArray): Boolean =
        contentType?.trimStart()?.startsWith("text/html", ignoreCase = true) == true &&
            beginning.none { it in 0..31 && !it.toInt().toChar().isWhitespace() }

    /** Whether the other channels are likely to have the same trouble. */
    enum class Reach { CHANNEL, PERHAPS_ALL, ALL }

    fun reachOf(error: PlaybackException): Reach {
        val answer = error.cause as? HttpDataSource.InvalidResponseCodeException
        return when {
            isTunerTaken(tunerReason(answer)) -> Reach.ALL
            // Some panels also give these for a channel that is merely off.
            answer != null -> if (answer.responseCode in LIMIT_CODES) Reach.PERHAPS_ALL else Reach.CHANNEL
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> Reach.PERHAPS_ALL
            else -> Reach.CHANNEL
        }
    }

    /** HTTP answers panels give a client over its stream allowance. */
    val LIMIT_CODES = setOf(401, 403, 429, 456, 458, 503, 509)

    /** What went wrong on the way to the server, or null if [error] doesn't tell. */
    fun describeNetwork(error: Throwable?): String? = when (error) {
        is UnknownHostException -> "Can't reach the server. Check this device is online and the address is right."
        is SocketTimeoutException -> "The server stopped responding. It may be overloaded — try again in a moment."
        else -> null
    }

    /** A server was asked for a stream and gave neither an address nor a reason. */
    fun notOpened(): String = "The server couldn't open this. Try again in a moment."

    /**
     * Nothing recognised the stream, as a file or as HLS (#43). Said plainly, because VLC playing
     * the same address otherwise looks like an OpenTV bug with no way forward.
     */
    fun unsupportedContainer(context: Context): String =
        context.getString(R.string.player_error_unsupported_container)

    /** The header in which an HDHomeRun tuner says why it won't play a channel. */
    const val TUNER_ERROR = "X-HDHomeRun-Error"

    /** The reason a tuner gave for not playing a channel (`805 All Tuners In Use`), or null. */
    fun tunerReason(error: Throwable?): String? = (error as? HttpDataSource.InvalidResponseCodeException)
        ?.headerFields?.entries?.firstOrNull { (name, _) -> name.equals(TUNER_ERROR, ignoreCase = true) }
        ?.value?.firstOrNull()

    /** All of its tuners are taken. One may be ours, by the channel that was on until a moment ago. */
    fun isTunerTaken(reason: String?): Boolean = reasonNumber(reason) in TUNERS_TAKEN

    private val TUNERS_TAKEN = setOf(804, 805, 809)

    private fun reasonNumber(reason: String?) = reason?.trim()?.take(3)?.toIntOrNull()

    /** What the tuner's own reason means, or null if it didn't give one. */
    fun describeTuner(reason: String?): String? = when (reasonNumber(reason)) {
        801 -> "The tuner doesn't have this channel any more. Refresh the channel list."
        803 -> "The tuner is busy, most likely looking for channels. Try again in a few minutes."
        in TUNERS_TAKEN -> "All tuners are in use. Stop a channel, here or on another device, and try again."
        806, 807 -> "The tuner isn't getting a picture for this channel. Check the aerial, or try later: some channels don't broadcast all day."
        811 -> "This channel is copy protected. The tuner only passes it on to its maker's own app."
        else -> null
    }

    fun describeHttpStatus(code: Int): String = when (code) {
        401 -> "The server rejected these credentials. Check the username and password."
        403 -> "The server refused this stream (403). Often this means the account is already " +
            "streaming on another device, or the provider is blocking this app's User-Agent — " +
            "you can change it in the source's advanced settings."
        404 -> "That channel no longer exists on the server. Refresh the channel list."
        405 -> "The server rejected the request (405). The stream address looks wrong for this " +
            "provider — try switching the source between Xtream and playlist mode."
        429 -> "Too many requests. The provider is rate-limiting this device."
        451 -> "Blocked for legal reasons in this region."
        in 500..599 -> "The provider's server is having problems ($code)."
        else -> "The server returned HTTP $code."
    }
}
