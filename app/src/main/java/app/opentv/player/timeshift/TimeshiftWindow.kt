/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.timeshift

import java.util.Locale
import kotlin.math.ceil

/** One finished chunk of the local buffer. */
data class TimeshiftChunk(
    val sequence: Long,
    val fileName: String,
    val durationMillis: Long,
    val bytes: Long,
    /** The channel broke off right before this chunk, which has a clock of its own. */
    val afterBreak: Boolean = false,
    /** How often it has broken off by now. */
    val breaks: Int = 0,
)

/**
 * The chunks the local timeshift buffer currently keeps, and the rule for letting old ones go.
 *
 * Two caps, whichever bites first: the viewer's buffer length (30 minutes by default) and a disk
 * budget worked out from the free space when buffering started. A high-bitrate 4K channel fills
 * the disk budget long before thirty minutes; a small SD channel never touches it.
 *
 * Pure bookkeeping — files are deleted by the caller with what [add] returns — so the capping can
 * be tested without a device.
 */
class TimeshiftWindow(
    private val maxDurationMillis: Long,
    private val maxBytes: Long,
    /** The longest a chunk can be, which the playlist must declare up front as its target duration. */
    private val maxChunkMillis: Long,
) {
    private val chunks = ArrayDeque<TimeshiftChunk>()
    private var nextSequence = 0L
    private var breaks = 0
    private var broken = false

    val durationMillis: Long get() = chunks.sumOf { it.durationMillis }
    val bytes: Long get() = chunks.sumOf { it.bytes }
    val size: Int get() = chunks.size
    val all: List<TimeshiftChunk> get() = chunks.toList()

    /** The channel broke off: the next chunk doesn't join on to the last. */
    fun interrupted() {
        if (nextSequence > 0) broken = true
    }

    /** The name the next chunk should be written under. */
    fun nextFileName(): String = fileNameFor(nextSequence)

    /**
     * Adds the chunk just finished and returns the chunks that now fall outside the caps, oldest
     * first, for the caller to delete. The newest chunk is always kept, even alone over a cap, so
     * the buffer never empties while the channel is still arriving.
     */
    fun add(chunkMillis: Long, chunkBytes: Long): List<TimeshiftChunk> {
        if (broken) breaks++
        chunks.addLast(TimeshiftChunk(nextSequence, fileNameFor(nextSequence), chunkMillis, chunkBytes, broken, breaks))
        broken = false
        nextSequence++
        val dropped = mutableListOf<TimeshiftChunk>()
        while (chunks.size > 1 && (durationMillis > maxDurationMillis || bytes > maxBytes)) {
            dropped += chunks.removeFirst()
        }
        return dropped
    }

    /**
     * The live HLS playlist for what is kept now: a sliding window with no end tag, so the player
     * treats it as live, reloads it, and follows the media sequence as old chunks drop off.
     *
     * @param over nothing will be added to it any more.
     */
    fun playlist(over: Boolean = false): String = buildString {
        append("#EXTM3U\n")
        append("#EXT-X-VERSION:3\n")
        append("#EXT-X-TARGETDURATION:").append(ceil(maxChunkMillis / 1000.0).toLong().coerceAtLeast(1)).append('\n')
        val first = chunks.firstOrNull()
        append("#EXT-X-MEDIA-SEQUENCE:").append(first?.sequence ?: nextSequence).append('\n')
        // The breaks that have left the window: the one right before its first chunk is listed.
        if (first != null && first.breaks > 0) {
            append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(first.breaks - if (first.afterBreak) 1 else 0).append('\n')
        }
        for (chunk in chunks) {
            if (chunk.afterBreak) append("#EXT-X-DISCONTINUITY\n")
            append("#EXTINF:")
            append(String.format(Locale.US, "%.3f", chunk.durationMillis / 1000.0))
            append(",\n")
            append(chunk.fileName).append('\n')
        }
        if (over) append("#EXT-X-ENDLIST\n")
    }

    companion object {
        fun fileNameFor(sequence: Long): String = String.format(Locale.US, "chunk_%06d.ts", sequence)
    }
}

/**
 * The arithmetic behind pausing and rewinding live TV, kept apart from the player so it can be
 * tested.
 */
object TimeshiftMath {

    enum class Mode {
        /** Nothing to rewind into: the setting is off, or this isn't live TV. */
        OFF,

        /** The stream's own window (HLS/DASH) is long enough to pause and rewind in. */
        NATIVE,

        /** OpenTV keeps its own rolling copy of the channel on disk. */
        LOCAL,
    }

    /** With timeshift off, even a short native window can report a seek without a disk buffer. */
    internal fun canObserveNativeSeek(
        enabled: Boolean,
        isLive: Boolean,
        isDynamic: Boolean,
        isSeekable: Boolean,
        windowMillis: Long,
    ): Boolean = !enabled && isLive && isDynamic && isSeekable && windowMillis > 0

    /** A stream's own rewind window counts once it is this long, or the whole buffer asked for. */
    const val MIN_NATIVE_WINDOW_MILLIS = 5L * 60_000L

    /**
     * Which way to give this stream pause and rewind. The provider's own window wins when it is
     * long enough to matter — it costs nothing and may reach back further — and the local buffer
     * covers everything else.
     */
    fun mode(
        enabled: Boolean,
        isLive: Boolean,
        isDynamic: Boolean,
        isSeekable: Boolean,
        windowMillis: Long,
        requestedBufferMillis: Long,
    ): Mode = when {
        !enabled || !isLive -> Mode.OFF
        // A file in a list of channels. All of it is there to go back and forth in, and it isn't live.
        !isDynamic && isSeekable && windowMillis > 0 -> Mode.OFF
        isDynamic && isSeekable && windowMillis >= minOf(MIN_NATIVE_WINDOW_MILLIS, requestedBufferMillis) -> Mode.NATIVE
        else -> Mode.LOCAL
    }

    /**
     * How far behind live the picture is, in what the viewer would call "behind": the distance
     * from the live edge, less the cushion the player always keeps there ([baselineMillis]). Never
     * negative.
     */
    fun behindLive(windowMillis: Long, positionMillis: Long, baselineMillis: Long): Long =
        (windowMillis - positionMillis - baselineMillis).coerceAtLeast(0L)

    /** Behind by less than this reads as "live": a stall or two is not timeshifting. */
    const val AT_LIVE_SLACK_MILLIS = 8_000L

    fun isAtLive(behindMillis: Long): Boolean = behindMillis <= AT_LIVE_SLACK_MILLIS

    /**
     * Where a seek by [deltaMillis] lands, kept inside what can actually be played: not so near the
     * start of the window that it slides away before the seek completes, and not past the live
     * position. Null when the jump goes past live: the caller goes live instead.
     */
    fun seekTarget(
        positionMillis: Long,
        deltaMillis: Long,
        windowMillis: Long,
        baselineMillis: Long,
        safetyMillis: Long,
    ): Long? {
        val livePosition = (windowMillis - baselineMillis).coerceAtLeast(0L)
        val target = positionMillis + deltaMillis
        if (deltaMillis > 0 && target >= livePosition) return null
        val floor = safetyMillis.coerceAtMost(livePosition)
        return target.coerceIn(floor, livePosition)
    }

    /**
     * The disk the local buffer may use, from the free space when it starts: never more than a
     * quarter of what's free, always leaving [reserveBytes] for everything else, and never more
     * than [ceilingBytes]. Zero means there isn't room to buffer at all.
     */
    fun diskBudget(freeBytes: Long, reserveBytes: Long = 512L * MB, ceilingBytes: Long = 8L * 1024 * MB): Long {
        val usable = (freeBytes - reserveBytes).coerceAtLeast(0L)
        return minOf(usable, freeBytes / 4, ceilingBytes).coerceAtLeast(0L)
    }

    private const val MB = 1024L * 1024L
}
