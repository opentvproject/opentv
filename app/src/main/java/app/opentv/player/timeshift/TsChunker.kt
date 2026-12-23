/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.timeshift

import app.opentv.player.TsClock
import java.io.ByteArrayOutputStream

/**
 * Cuts a live MPEG-TS byte stream into chunks of a few seconds each, for the local timeshift
 * buffer to list as an HLS playlist.
 *
 * ## Why chunks, and why cut here
 *
 * One ever-growing file is what a recording is, and it cannot be capped: the oldest minutes can't
 * be cut off the front of a file that is being read. A rolling set of short files can — the oldest
 * is simply deleted — and listed as a live HLS playlist, ExoPlayer seeks, pauses and finds the live
 * edge in it with no help.
 *
 * A chunk is only ever cut on a 188-byte packet boundary, and preferably just before a packet that
 * the encoder flagged as a random-access point, so a seek into the chunk starts on a picture.
 * Plenty of IPTV encoders never set that flag; then the chunk is cut anyway once it is
 * [FORCE_FACTOR] times too long, and the decoder waits for the next keyframe after a seek.
 *
 * Durations come from the stream's own clock (PCR), not the wall clock: an HLS source arrives a
 * whole segment at a time, so wall-clock time between cuts says nothing about how much video a
 * chunk holds. The wall clock is only the fallback for a stream that carries no PCR at all.
 *
 * That clock starts again when the channel is opened again, and sometimes without that: when the
 * provider's encoder restarts, or changes to another source. A player can't join the two up by
 * itself and stands still, so what comes next gets a chunk of its own, and the [Sink] is told.
 */
class TsChunker(
    private val targetMillis: Long,
    private val sink: Sink,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    interface Sink {
        /** Bytes for the chunk being written. */
        fun write(bytes: ByteArray, offset: Int, length: Int)

        /** The chunk being written is complete and holds [durationMillis] of video; start the next. */
        fun cut(durationMillis: Long)

        /** What comes next has a clock of its own. */
        fun jumped()
    }

    private val packet = ByteArray(PACKET)
    private var filled = 0

    private var bytesInChunk = 0L
    private var chunkStartClock = clock()

    /** What the stream's own clock said when the current chunk began, once it has said something. */
    private val streamClock = TsClock()
    private var basePcr: Long? = null
    private var lastPcr: Long? = null

    /**
     * The tables that say what is in the stream, and what has come since. They are usually sent
     * right before a picture, and it takes both to start playing from there.
     */
    private val held = ByteArrayOutputStream()

    /** Bytes dropped while hunting for the 0x47 sync byte; exposed for tests. */
    var droppedBytes = 0L
        private set

    /** The stream broke off. What comes next is from a new connection, and may start in the middle of a picture. */
    fun interrupted() {
        filled = 0
        release()
        startAgain()
        streamClock.reset()
    }

    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        var i = offset
        val end = offset + length
        while (i < end) {
            if (filled == 0) {
                // Resynchronise: a packet starts with 0x47. Anything else is a torn packet.
                if (bytes[i] != SYNC) {
                    droppedBytes++
                    i++
                    continue
                }
            }
            val take = minOf(PACKET - filled, end - i)
            System.arraycopy(bytes, i, packet, filled, take)
            filled += take
            i += take
            if (filled == PACKET) {
                onPacket(packet)
                filled = 0
            }
        }
    }

    /** How much video the chunk being written holds so far. */
    fun currentChunkMillis(): Long {
        val base = basePcr
        val last = lastPcr
        return if (base != null && last != null) TsClock.millis(base, last) else clock() - chunkStartClock
    }

    private fun onPacket(p: ByteArray) {
        val pcr = streamClock.read(p)
        if (pcr != null) {
            if (lastPcr?.let { TsClock.jumps(it, pcr) } == true) startAgain()
            if (basePcr == null) basePcr = pcr
            lastPcr = pcr
        }

        val randomAccess = isRandomAccess(p)
        if (bytesInChunk > 0) {
            val elapsed = currentChunkMillis()
            if ((randomAccess && elapsed >= targetMillis) || elapsed >= targetMillis * FORCE_FACTOR) cut(elapsed)
        }

        val table = pidOf(p) == TABLES_PID
        if (table || pcr != null || randomAccess || held.size() >= MOST_HELD) release()
        if (table || held.size() > 0) held.write(p, 0, PACKET) else write(p, PACKET)
    }

    /** Whatever was held back isn't followed by a picture, or the picture is here. */
    private fun release() {
        if (held.size() == 0) return
        val bytes = held.toByteArray()
        held.reset()
        write(bytes, bytes.size)
    }

    private fun write(bytes: ByteArray, length: Int) {
        if (bytesInChunk == 0L) chunkStartClock = clock()
        sink.write(bytes, 0, length)
        bytesInChunk += length
    }

    private fun startAgain() {
        if (bytesInChunk > 0) cut(currentChunkMillis().coerceAtMost(targetMillis * FORCE_FACTOR))
        sink.jumped()
        basePcr = null
        lastPcr = null
    }

    private fun cut(elapsedMillis: Long) {
        sink.cut(elapsedMillis.coerceAtLeast(1L))
        bytesInChunk = 0
        // The next chunk starts where this one ended, so the durations add up to the stream.
        basePcr = lastPcr
    }

    companion object {
        const val PACKET = 188
        private const val SYNC: Byte = 0x47

        /** A chunk this many times the target is cut even without a random-access point. */
        const val FORCE_FACTOR = 2L

        /** Where the list of what is in the stream comes. */
        private const val TABLES_PID = 0

        /** Much more than there is between the tables and the picture that they are sent for. */
        private const val MOST_HELD = 512 * PACKET

        private fun pidOf(p: ByteArray): Int = ((p[1].toInt() and 0x1f) shl 8) or (p[2].toInt() and 0xff)

        /** The encoder marked this packet as where a decoder can start: a new picture begins here. */
        fun isRandomAccess(p: ByteArray): Boolean {
            val payloadStart = p[1].toInt() and 0x40 != 0
            val control = (p[3].toInt() shr 4) and 0x3
            if (!payloadStart || (control != 2 && control != 3)) return false
            val length = p[4].toInt() and 0xff
            return length > 0 && (p[5].toInt() and 0x40) != 0
        }
    }
}
