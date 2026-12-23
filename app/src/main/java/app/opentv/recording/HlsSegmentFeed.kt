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

    /** How long to wait after so many [tries] in a row that brought nothing, or null to leave it at what there is. */
    fun waitMillis(tries: Int): Long? = if (tries < 5) 1_500L else null

    /** Whether to go on when the server marks a broadcast as over. It also does so when it only starts it again. */
    val outlastsEnd: Boolean get() = false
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
    /** The last segment that an earlier feed of the same channel handed out: this one carries on after it. */
    private val after: Long? = null,
    /** Segments known from elsewhere. A server keeps them for a while after the playlist has dropped them. */
    private val known: List<HlsPlaylist.Segment> = emptyList(),
) {
    /** Start from this segment if the playlist still has it (keeps picture and sound in step). */
    var preferredStart: Long? = null

    /** Some [segments] of the playlist at [url]. */
    class Known(val url: String, val segments: List<HlsPlaylist.Segment>)

    /** A downloaded segment. [init] is set when the fMP4 init section before it is new. */
    class Loaded(val segment: HlsPlaylist.Segment, val bytes: ByteArray, val init: ByteArray?)

    private val queue = ArrayDeque<HlsPlaylist.Segment>()
    private var prefetched = first
    private var lastInit: HlsPlaylist.Init? = null
    private var nextSequence = -1L
    private var ended = false

    /** Where the playlist began when it was first read. */
    private var listedFrom = -1L

    /** It was a broadcast when it was opened, and not a file. */
    private var wasLive = false

    /** It has been away, marked as over or without one of its segments, since the last new one was listed. */
    private var interrupted = false
    private var idlePolls = 0
    private var idleTries = 0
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
            if (isOver()) return null

            val media = prefetched ?: refresh() ?: return null
            val hadPrefetched = prefetched != null
            prefetched = null
            accept(media)
            if (queue.isNotEmpty()) {
                idlePolls = 0
                idleTries = 0
                interrupted = false
                continue
            }
            if (isOver()) return null
            // Nothing new yet. A playlist that never moves on is a stream that has stopped.
            if (ended || ++idlePolls > MAX_IDLE_POLLS) {
                interrupted = true
                control.sleep(control.waitMillis(++idleTries) ?: return null)
            } else if (!hadPrefetched || idlePolls > 1) {
                control.sleep(pollMillis)
            }
        }
    }

    private fun isOver() = ended && !(wasLive && control.outlastsEnd)

    /**
     * The next segment, downloaded whole. One that won't download is tried once more, if it is still
     * listed by then, and skipped after that — a short gap in a recording beats losing the rest of
     * it — until several in a row fail, which ends the feed.
     */
    fun nextLoaded(): Loaded? {
        var failures = 0
        var triedAgain = -1L
        while (true) {
            val segment = next() ?: return null
            try {
                val init = segment.init?.takeIf { it != lastInit }
                val initBytes = init?.let { open(it).use { stream -> stream.readBytes() } }
                val bytes = open(segment).use { it.readBytes() }
                if (init != null) lastInit = init
                return Loaded(segment, bytes, initBytes)
            } catch (e: IOException) {
                if (control.shouldStop()) return null
                // It was only worth a try, or has had its second.
                if (segment.sequence < listedFrom || segment.sequence == triedAgain) continue
                control.sleep(control.waitMillis(++failures) ?: return null)
                triedAgain = segment.sequence
                queue.addFirst(segment)
                if (ended) continue
                interrupted = true
                try {
                    accept(read())
                } catch (e: IOException) {
                    // There may be more in the queue. After that it is waited for.
                }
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
        if (!ended) wasLive = true
        if (media.targetDurationSeconds > 0) {
            pollMillis = (media.targetDurationSeconds * 500L).coerceIn(MIN_POLL_MILLIS, MAX_POLL_MILLIS)
        }
        val segments = media.segments
        if (segments.isEmpty()) return

        if (nextSequence < 0) {
            listedFrom = segments.first().sequence
            val dropped = if (after == null) emptyList() else known.filter { it.sequence in after + 1 until listedFrom }
            queue.addAll(dropped)
            nextSequence = when {
                preferredStart?.let { wanted -> segments.any { it.sequence == wanted } } == true -> preferredStart!!
                dropped.isNotEmpty() -> dropped.first().sequence
                after != null && after in segments.first().sequence - 1..segments.last().sequence -> after + 1
                // The playlist no longer goes back that far, so there is nothing in it that isn't wanted.
                after != null && segments.first().sequence - after in 1..MOST_MISSED_SEGMENTS ->
                    segments[(segments.size - CATCH_UP_SEGMENTS).coerceAtLeast(0)].sequence
                // A finished playlist (or a recording of one) is taken from the top.
                media.ended -> segments.first().sequence
                // A live one is joined a few segments back from the edge, the way a player does,
                // so there is something to write straight away without recording stale video.
                else -> segments[(segments.size - LIVE_START_SEGMENTS).coerceAtLeast(0)].sequence
            }
            startSequence = nextSequence
        } else if (segments.last().sequence + (if (interrupted) RESTART_GAP_AFTER_BREAK else RESTART_GAP) < nextSequence) {
            // The numbering went backwards a long way: the server restarted the stream.
            nextSequence = segments.first().sequence
            queue.clear()
        } else {
            // What it no longer lists is as good as gone.
            queue.removeAll { it.sequence < segments.first().sequence }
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
                return read()
            } catch (e: HlsPlaylist.Unsupported) {
                throw e
            } catch (e: IOException) {
                interrupted = true
                control.sleep(control.waitMillis(++failures) ?: return null)
            }
        }
        return null
    }

    private fun read(): HlsPlaylist.Media {
        val fetched = fetcher.playlist(playlistUrl)
        return HlsPlaylist.parse(fetched.text, fetched.url) as? HlsPlaylist.Media ?: throw IOException("Not a media playlist")
    }

    companion object {
        private const val LIVE_START_SEGMENTS = 3
        private const val CATCH_UP_SEGMENTS = 10
        // Further on than that it is another count, and not the same one later.
        private const val MOST_MISSED_SEGMENTS = 1_000L
        // One of several servers behind the same address may lag behind the others.
        private const val RESTART_GAP = 30
        private const val RESTART_GAP_AFTER_BREAK = 3
        private const val DEFAULT_POLL_MILLIS = 2_000L
        private const val MIN_POLL_MILLIS = 500L
        private const val MAX_POLL_MILLIS = 5_000L
        // With the longest poll this is a little over a minute and a half of a frozen playlist.
        private const val MAX_IDLE_POLLS = 20
    }
}
