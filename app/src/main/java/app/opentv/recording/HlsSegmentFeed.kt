/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import java.io.IOException
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** How the HLS recorder reaches the network. Both calls block, and throw [IOException] on failure. */
internal interface HlsFetcher {
    fun playlist(url: String): Fetched

    /** The bytes at [url]; the caller closes the stream. */
    fun open(url: String, range: HlsPlaylist.ByteRange? = null): InputStream

    /** A playlist's text, and the address it finally came from once redirects were followed. */
    data class Fetched(val text: String, val url: String)
}

/** What lets a long-running HLS capture be stopped, and wait without tying up a test. */
internal interface HlsControl {
    /** True once the user stopped the recording or its scheduled end has passed. */
    fun shouldStop(): Boolean

    fun sleep(millis: Long)
}

/**
 * Follows one live media playlist and hands out its segments one at a time, in order and each only
 * once. A live playlist is a sliding window that the server keeps rewriting, so this re-reads it
 * whenever it runs out and waits for the next segment to be published.
 */
internal class HlsSegmentFeed(
    private val fetcher: HlsFetcher,
    private val playlistUrl: String,
    private val control: HlsControl,
    /** A copy of the playlist that has already been fetched, to save asking twice. */
    private val first: HlsPlaylist.Media? = null,
) {
    /** Start from this segment if the playlist still has it (keeps picture and sound in step). */
    var preferredStart: Long? = null

    /** A downloaded segment. [init] is set when the fMP4 init section before it is new. */
    class Loaded(val segment: HlsPlaylist.Segment, val bytes: ByteArray, val init: ByteArray?)

    private val queue = ArrayDeque<HlsPlaylist.Segment>()
    private var prefetched = first
    private var lastInit: HlsPlaylist.Init? = null
    private var nextSequence = -1L
    private var ended = false
    private var idlePolls = 0
    private var pollMillis = DEFAULT_POLL_MILLIS
    private val keys = HashMap<String, ByteArray>()

    /** The sequence number of the first segment this feed handed out, or -1 before then. */
    var startSequence = -1L
        private set

    /** The next segment, waiting for it if need be. Null when the stream is over or was stopped. */
    fun next(): HlsPlaylist.Segment? {
        while (true) {
            if (control.shouldStop()) return null
            queue.removeFirstOrNull()?.let { return it }
            if (ended) return null

            val media = prefetched ?: refresh() ?: return null
            val hadPrefetched = prefetched != null
            prefetched = null
            accept(media)
            if (queue.isNotEmpty()) {
                idlePolls = 0
                continue
            }
            if (ended) return null
            // Nothing new yet. A playlist that never moves on is a stream that has stopped.
            if (++idlePolls > MAX_IDLE_POLLS) return null
            if (!hadPrefetched || idlePolls > 1) control.sleep(pollMillis)
        }
    }

    /**
     * The next segment, downloaded whole. A segment that won't download is skipped — a short gap
     * in a recording beats losing the rest of it — until several in a row fail, which ends the feed.
     */
    fun nextLoaded(): Loaded? {
        var failures = 0
        while (true) {
            val segment = next() ?: return null
            try {
                val init = segment.init?.takeIf { it != lastInit }
                val initBytes = init?.let { open(it).use { stream -> stream.readBytes() } }
                val bytes = open(segment).use { it.readBytes() }
                if (init != null) lastInit = init
                return Loaded(segment, bytes, initBytes)
            } catch (e: IOException) {
                if (control.shouldStop() || ++failures >= MAX_SEGMENT_FAILURES) return null
                control.sleep(RETRY_MILLIS)
            }
        }
    }

    /** Open [segment]'s bytes, decrypted if the playlist says they are AES-128 encrypted. */
    private fun open(segment: HlsPlaylist.Segment): InputStream {
        val key = segment.key ?: return fetcher.open(segment.url, segment.range)
        val keyBytes = keys.getOrPut(key.url) { fetcher.open(key.url).use { it.readBytes() } }
        if (keyBytes.size != 16) throw IOException("Bad AES-128 key")
        // Without an IV of its own, a segment is encrypted with its sequence number.
        val iv = key.iv ?: ByteArray(16).also { bytes ->
            for (i in 0 until 8) bytes[15 - i] = (segment.sequence ushr (8 * i)).toByte()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv))
        return CipherInputStream(fetcher.open(segment.url, segment.range), cipher)
    }

    /** The init section's bytes. */
    private fun open(init: HlsPlaylist.Init): InputStream = fetcher.open(init.url, init.range)

    private fun accept(media: HlsPlaylist.Media) {
        ended = media.ended
        if (media.targetDurationSeconds > 0) {
            pollMillis = (media.targetDurationSeconds * 500L).coerceIn(MIN_POLL_MILLIS, MAX_POLL_MILLIS)
        }
        val segments = media.segments
        if (segments.isEmpty()) return

        if (nextSequence < 0) {
            nextSequence = when {
                preferredStart?.let { wanted -> segments.any { it.sequence == wanted } } == true -> preferredStart!!
                // A finished playlist (or a recording of one) is taken from the top.
                media.ended -> segments.first().sequence
                // A live one is joined a few segments back from the edge, the way a player does,
                // so there is something to write straight away without recording stale video.
                else -> segments[(segments.size - LIVE_START_SEGMENTS).coerceAtLeast(0)].sequence
            }
            startSequence = nextSequence
        } else if (segments.last().sequence + RESTART_GAP < nextSequence) {
            // The numbering went backwards a long way: the server restarted the stream.
            nextSequence = segments.first().sequence
        }
        for (segment in segments) {
            if (segment.sequence >= nextSequence) {
                queue.addLast(segment)
                nextSequence = segment.sequence + 1
            }
        }
    }

    /** Re-read the playlist, riding out a few failed attempts. Null when it is really gone. */
    private fun refresh(): HlsPlaylist.Media? {
        var failures = 0
        while (!control.shouldStop()) {
            try {
                val fetched = fetcher.playlist(playlistUrl)
                val parsed = HlsPlaylist.parse(fetched.text, fetched.url)
                if (parsed is HlsPlaylist.Media) return parsed
                throw IOException("Not a media playlist")
            } catch (e: HlsPlaylist.Unsupported) {
                throw e
            } catch (e: IOException) {
                if (++failures >= MAX_REFRESH_FAILURES) return null
                control.sleep(RETRY_MILLIS)
            }
        }
        return null
    }

    companion object {
        private const val LIVE_START_SEGMENTS = 3
        private const val RESTART_GAP = 30
        private const val DEFAULT_POLL_MILLIS = 2_000L
        private const val MIN_POLL_MILLIS = 500L
        private const val MAX_POLL_MILLIS = 5_000L
        private const val RETRY_MILLIS = 1_500L
        private const val MAX_REFRESH_FAILURES = 5
        private const val MAX_SEGMENT_FAILURES = 5
        // With the longest poll this is a little over a minute and a half of a frozen playlist.
        private const val MAX_IDLE_POLLS = 20
    }
}
