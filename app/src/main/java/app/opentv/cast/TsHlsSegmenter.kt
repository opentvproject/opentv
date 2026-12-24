/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import app.opentv.player.TsClock

/**
 * Turns an endless MPEG-TS stream into the pieces of an HLS playlist.
 *
 * A Chromecast will not play a raw `.ts` live stream, which is what most IPTV channels are. It
 * does play HLS whose segments are MPEG-TS, and a segment is nothing more than a stretch of the
 * same packets that starts on a keyframe with the programme tables in front. So the phone reads
 * the provider's stream, cuts it at keyframes every few seconds, and offers the last few pieces
 * as a live playlist. Nothing is re-encoded.
 *
 * The playlist is said to be one that only grows (EVENT). In any other live one a Chromecast keeps
 * to where the clock on the wall says that the channel must be by now, and that goes wrong twice.
 * It doesn't start before it has ten seconds in hand, and never gets them if it was offered less at
 * first: it shows a still picture that jumps every three seconds. And a channel that breaks off, if
 * only for a moment, is behind the clock from then on, and stays a still picture. This way it plays
 * what it is given when it is given it. That the oldest pieces do go is nothing it minds.
 *
 * Feed it bytes with [feed]. It keeps the newest [keepSegments] segments, and all that the television
 * hasn't had yet: many a provider begins with half a minute at once, and a television may be paused.
 * There is an end to that, and then the television is [leftBehind] and has to be given the channel
 * again. Not thread safe for feeding, but the rest may be called from other threads.
 */
class TsHlsSegmenter(
    private val targetSeconds: Double = 4.0,
    private val keepSegments: Int = 6,
    /** A segment is closed at this length even without a keyframe, so a stream with none still flows. */
    private val maxSeconds: Double = 10.0,
    /** And at this size, in case the stream carries no usable clock either. */
    private val maxSegmentBytes: Int = 24 * 1024 * 1024,
    /** The most that is kept for a television that is behind. */
    private val maxHeldSeconds: Double = 300.0,
    private val maxHeldBytes: Long = minOf(96L shl 20, Runtime.getRuntime().maxMemory() / 4),
) {
    class Segment(
        val sequence: Long,
        val seconds: Double,
        val bytes: ByteArray,
        /** The stream was interrupted before this segment; the player must reset its clocks. */
        val discontinuity: Boolean,
        /** How many interruptions there have been up to and including this segment. */
        val discontinuities: Int,
    )

    private val lock = Any()
    private val segments = ArrayDeque<Segment>()
    private var nextSequence = 0L

    /** The segment that the television will ask for next; null until it has seen the playlist. */
    private var wanted: Long? = null
    private var discontinuities = 0
    private var pendingDiscontinuity = false

    // Reassembly of 188-byte packets across feed() calls.
    private val carry = ByteArray(TS_PACKET)
    private var carried = 0
    private var synced = false

    private var pat: ByteArray? = null
    private var pmt: ByteArray? = null
    private var pmtPid = -1
    private var videoPid = -1
    private var videoType = 0
    private var hasVideo = true

    /** A stream comes in somewhere between two keyframes, and up to the next one there is nothing to show. */
    private var joining = true
    private var skipped = 0

    /** How much of the segment being collected is whole pictures, and how long those take. */
    private var wholeBytes = 0
    private var wholeSeconds = 0.0

    /** The first segments are short: whoever waits for them has nothing in hand, or little. */
    private var hurried = 0

    private var current = java.io.ByteArrayOutputStream(1 shl 20)

    /** What the stream's own clock said when the segment began, and what it said last. */
    private val clock = TsClock()
    private var began: Long? = null
    private var now: Long? = null

    /**
     * The source stream dropped and has been reopened. What has come in is made a segment, however
     * short, and the next one is marked so the player does not try to join the two clocks up.
     */
    fun interrupted() {
        if (wholeSeconds >= SHORTEST_SECONDS) finishSegment(wholeSeconds, wholeBytes)
        current.reset()
        wholeBytes = 0
        wholeSeconds = 0.0
        hurried = 0
        carried = 0
        synced = false
        clock.reset()
        began = null
        now = null
        joining = true
        skipped = 0
        breakHere()
    }

    /** What comes next has a clock of its own, which the player has to be told. */
    private fun breakHere() = synchronized(lock) { if (nextSequence > 0) pendingDiscontinuity = true }

    /** Segments finished so far, counting ones already dropped from the window. */
    val producedCount: Long get() = synchronized(lock) { nextSequence }

    fun feed(data: ByteArray, offset: Int = 0, length: Int = data.size - offset) {
        var at = offset
        val end = offset + length
        while (at < end) {
            if (carried > 0 || !synced) {
                if (!synced) {
                    // Find a sync byte that is followed by another one a packet later, when we can see that far.
                    while (at < end && data[at] != SYNC) at++
                    if (at >= end) return
                    if (at + TS_PACKET < end && data[at + TS_PACKET] != SYNC) { at++; continue }
                    synced = true
                }
                val take = minOf(TS_PACKET - carried, end - at)
                System.arraycopy(data, at, carry, carried, take)
                carried += take
                at += take
                if (carried == TS_PACKET) {
                    carried = 0
                    if (carry[0] == SYNC) packet(carry, 0) else synced = false
                }
                continue
            }
            if (end - at < TS_PACKET) {
                System.arraycopy(data, at, carry, 0, end - at)
                carried = end - at
                return
            }
            if (data[at] != SYNC) { synced = false; continue }
            packet(data, at)
            at += TS_PACKET
        }
    }

    private fun packet(b: ByteArray, o: Int) {
        val pid = ((b[o + 1].toInt() and 0x1F) shl 8) or (b[o + 2].toInt() and 0xFF)
        val unitStart = b[o + 1].toInt() and 0x40 != 0
        val hasAdaptation = b[o + 3].toInt() and 0x20 != 0
        val hasPayload = b[o + 3].toInt() and 0x10 != 0
        val adaptationLength = if (hasAdaptation) b[o + 4].toInt() and 0xFF else 0
        val flags = if (hasAdaptation && adaptationLength > 0) b[o + 5].toInt() and 0xFF else 0

        when (pid) {
            PID_PAT -> if (unitStart && hasPayload) {
                pat = b.copyOfRange(o, o + TS_PACKET)
                parsePat(b, o, payloadOffset(o, hasAdaptation, adaptationLength))
            }
            pmtPid -> if (unitStart && hasPayload) {
                pmt = b.copyOfRange(o, o + TS_PACKET)
                parsePmt(b, o, payloadOffset(o, hasAdaptation, adaptationLength))
            }
        }

        clock.read(b, o)?.let { time ->
            // The provider's encoder has started again, or changed to another source, and the
            // connection stayed. The television stands still unless it is told.
            if (now?.let { TsClock.jumps(it, time) } == true) {
                if (current.size() > 0) finishSegment(elapsed().coerceAtLeast(SHORTEST_SECONDS))
                began = time
                breakHere()
            }
            now = time
            if (began == null) began = time
        }

        // A keyframe: the encoder marks it with the random-access flag on the packet that starts
        // the picture. For audio-only streams (radio) any audio packet start will do.
        val cutPoint = unitStart && when {
            hasVideo && videoPid >= 0 -> pid == videoPid && (flags and 0x40 != 0 ||
                (hasPayload && startsKeyframe(b, payloadOffset(o, hasAdaptation, adaptationLength), o + TS_PACKET)))
            !hasVideo -> pid != PID_PAT && pid != pmtPid
            else -> false
        }
        val elapsed = elapsed()
        val tooLong = elapsed >= maxSeconds || current.size() >= maxSegmentBytes
        val target = if (hurried < HURRIED) targetSeconds / 2 else targetSeconds
        // Keyframes come at exact intervals, and a clock sample a hair early must not push the cut
        // a whole interval later.
        if (current.size() > 0 && ((cutPoint && elapsed >= target - CUT_SLACK_SECONDS) || (tooLong && unitStart))) {
            finishSegment(elapsed)
            hurried++
        }

        // Nothing is kept until the tables are known: a segment has to start with them.
        val p = pat ?: return
        val m = pmt ?: return
        if (current.size() == 0) {
            if (pid == PID_PAT || pid == pmtPid) return
            if (joining) {
                skipped += TS_PACKET
                if (!cutPoint && !(unitStart && (elapsed >= maxSeconds || skipped >= maxSegmentBytes))) return
                joining = false
                began = now
            }
            current.write(p)
            current.write(m)
        } else if (unitStart && (pid == videoPid || !hasVideo)) {
            wholeBytes = current.size()
            wholeSeconds = elapsed()
        }
        current.write(b, o, TS_PACKET)
    }

    private fun elapsed(): Double {
        val from = began ?: return 0.0
        return TsClock.millis(from, now ?: return 0.0) / 1000.0
    }

    private fun finishSegment(elapsed: Double, size: Int = current.size()) {
        val seconds = if (elapsed > 0) elapsed.coerceAtMost(maxSeconds) else targetSeconds
        val bytes = current.toByteArray().copyOf(size)
        current.reset()
        wholeBytes = 0
        wholeSeconds = 0.0
        began = now
        synchronized(lock) {
            val broken = pendingDiscontinuity
            pendingDiscontinuity = false
            if (broken) discontinuities++
            segments.addLast(Segment(nextSequence++, seconds, bytes, broken, discontinuities))
            // Keep a few behind the window: a receiver may still be fetching one that just left it.
            while (segments.first().sequence < firstListed() - EXTRA_KEPT || (segments.size > FEWEST_KEPT && tooMuch())) segments.removeFirst()
        }
    }

    private fun firstListed(): Long = minOf(nextSequence - keepSegments, wanted ?: Long.MAX_VALUE)

    private fun tooMuch() = segments.sumOf { it.seconds } > maxHeldSeconds || segments.sumOf { it.bytes.size.toLong() } > maxHeldBytes

    /**
     * Whether the picture starting in this packet is a keyframe, for encoders that do not set the
     * random-access flag. An H.264 keyframe is announced by a parameter set or an IDR slice, an
     * HEVC one by a VPS/SPS or an IRAP slice, and those sit right at the start of the picture.
     */
    private fun startsKeyframe(b: ByteArray, from: Int, end: Int): Boolean {
        if (videoType != STREAM_H264 && videoType != STREAM_HEVC) return false
        var at = from
        while (at + 4 < end) {
            if (b[at].toInt() == 0 && b[at + 1].toInt() == 0 && b[at + 2].toInt() == 1) {
                val header = b[at + 3].toInt() and 0xFF
                if (videoType == STREAM_H264) {
                    when (header and 0x1F) { 5, 7 -> return true; 1 -> return false }
                } else {
                    when ((header ushr 1) and 0x3F) { in 16..21, 32, 33 -> return true; in 0..9 -> return false }
                }
                at += 3
            } else at++
        }
        return false
    }

    private fun payloadOffset(o: Int, hasAdaptation: Boolean, adaptationLength: Int): Int =
        o + 4 + (if (hasAdaptation) 1 + adaptationLength else 0)

    private fun parsePat(b: ByteArray, o: Int, payload: Int) {
        val end = o + TS_PACKET
        var at = payload
        if (at >= end) return
        at += 1 + (b[at].toInt() and 0xFF) // pointer field
        if (at + 8 > end || b[at].toInt() and 0xFF != 0x00) return
        val sectionLength = ((b[at + 1].toInt() and 0x0F) shl 8) or (b[at + 2].toInt() and 0xFF)
        val sectionEnd = minOf(end, at + 3 + sectionLength - 4)
        at += 8
        while (at + 4 <= sectionEnd) {
            val program = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
            val pid = ((b[at + 2].toInt() and 0x1F) shl 8) or (b[at + 3].toInt() and 0xFF)
            if (program != 0) { // 0 is the network table, not a programme
                if (pid != pmtPid) { pmtPid = pid; pmt = null; videoPid = -1; hasVideo = true }
                return
            }
            at += 4
        }
    }

    private fun parsePmt(b: ByteArray, o: Int, payload: Int) {
        val end = o + TS_PACKET
        var at = payload
        if (at >= end) return
        at += 1 + (b[at].toInt() and 0xFF)
        if (at + 12 > end || b[at].toInt() and 0xFF != 0x02) return
        val sectionLength = ((b[at + 1].toInt() and 0x0F) shl 8) or (b[at + 2].toInt() and 0xFF)
        val sectionEnd = minOf(end, at + 3 + sectionLength - 4)
        val programInfoLength = ((b[at + 10].toInt() and 0x0F) shl 8) or (b[at + 11].toInt() and 0xFF)
        at += 12 + programInfoLength
        var video = -1
        var streams = 0
        while (at + 5 <= sectionEnd) {
            val type = b[at].toInt() and 0xFF
            val pid = ((b[at + 1].toInt() and 0x1F) shl 8) or (b[at + 2].toInt() and 0xFF)
            val infoLength = ((b[at + 3].toInt() and 0x0F) shl 8) or (b[at + 4].toInt() and 0xFF)
            streams++
            if (video < 0 && type in VIDEO_STREAM_TYPES) { video = pid; videoType = type }
            at += 5 + infoLength
        }
        // A table that ran past this packet may hide the video entry; only call it radio when
        // the whole table was read and held no video.
        val complete = sectionEnd < end
        if (video >= 0) { videoPid = video; hasVideo = true } else if (complete && streams > 0) hasVideo = false
    }

    /** The live playlist, or null while there is nothing to offer. */
    fun playlist(segmentName: (Long) -> String): String? {
        val window = synchronized(lock) {
            segments.filter { it.sequence >= firstListed() }.also { if (wanted == null) wanted = it.firstOrNull()?.sequence }
        }
        if (window.isEmpty()) return null
        val target = Math.ceil(window.maxOf { it.seconds }).toInt().coerceAtLeast(1)
        return buildString {
            append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-PLAYLIST-TYPE:EVENT\n")
            append("#EXT-X-TARGETDURATION:").append(target).append('\n')
            append("#EXT-X-MEDIA-SEQUENCE:").append(window.first().sequence).append('\n')
            val first = window.first()
            append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(first.discontinuities - if (first.discontinuity) 1 else 0).append('\n')
            for (s in window) {
                if (s.discontinuity) append("#EXT-X-DISCONTINUITY\n")
                append("#EXTINF:").append(String.format(java.util.Locale.US, "%.3f", s.seconds)).append(",\n")
                append(segmentName(s.sequence)).append('\n')
            }
        }
    }

    /**
     * The segment to begin with for a television that is to have so many [seconds] in hand, or all that there
     * are. It is what it will want next, and is kept for it from now on.
     */
    fun startWith(seconds: Double): Long? = synchronized(lock) {
        var inHand = 0.0
        val first = segments.lastOrNull { inHand += it.seconds; inHand >= seconds } ?: segments.firstOrNull()
        first?.sequence?.also { wanted = it }
    }

    /** How many seconds there are from this segment on. */
    fun secondsFrom(sequence: Long): Double = synchronized(lock) { segments.sumOf { if (it.sequence >= sequence) it.seconds else 0.0 } }

    /** The longest segment there is: a new one may take that long to come. */
    val longestSeconds: Double get() = synchronized(lock) { segments.maxOfOrNull { it.seconds } ?: 0.0 }

    /** Nothing is to go before the television has had it, although it hasn't asked for anything yet. */
    fun holdAll() = synchronized(lock) { if (wanted == null) wanted = nextSequence }

    /** Whether there are so many [seconds] that the television hasn't had yet, or as much as there is room for. */
    fun isAhead(seconds: Double): Boolean = synchronized(lock) {
        val waiting = segments.filter { it.sequence >= (wanted ?: 0) }
        waiting.sumOf { it.seconds } > seconds || waiting.sumOf { it.bytes.size.toLong() } > maxHeldBytes / 2
    }

    fun segment(sequence: Long): Segment? = synchronized(lock) { segments.firstOrNull { it.sequence == sequence } }

    /** The television asks for a segment. The one after it is what it will want next. */
    fun handOut(sequence: Long): Segment? = synchronized(lock) {
        segment(sequence).also { if (sequence in 0 until nextSequence) wanted = if (it == null) sequence else sequence + 1 }
    }

    /**
     * What the television would go on with isn't kept any more, after a long pause for example. It doesn't
     * ask for it then, nor for anything else.
     */
    val leftBehind: Boolean get() = synchronized(lock) { wanted?.let(::isGone) == true }

    /** This segment was there once and isn't kept any more, unlike one that is still to come. */
    fun isGone(sequence: Long): Boolean = synchronized(lock) { sequence < (segments.firstOrNull()?.sequence ?: 0) }

    private companion object {
        const val TS_PACKET = 188
        const val SYNC: Byte = 0x47
        const val PID_PAT = 0
        const val SHORTEST_SECONDS = 0.04
        const val HURRIED = 2
        const val EXTRA_KEPT = 3
        const val FEWEST_KEPT = 4
        const val CUT_SLACK_SECONDS = 0.25
        const val STREAM_H264 = 0x1B
        const val STREAM_HEVC = 0x24
        // MPEG-2, MPEG-4 part 2, H.264, HEVC.
        val VIDEO_STREAM_TYPES = setOf(0x01, 0x02, 0x10, 0x1B, 0x24)
    }
}
