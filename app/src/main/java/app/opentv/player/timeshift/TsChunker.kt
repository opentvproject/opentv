/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.timeshift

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
    }

    private val packet = ByteArray(PACKET)
    private var filled = 0

    private var bytesInChunk = 0L
    private var chunkStartClock = clock()

    /** PCR (90 kHz ticks) the current chunk is measured from, once one has been seen. */
    private var basePcr: Long? = null
    private var lastPcr: Long? = null

    /** Stream time banked across a PCR discontinuity within the current chunk. */
    private var bankedMillis = 0L

    /** Bytes dropped while hunting for the 0x47 sync byte; exposed for tests. */
    var droppedBytes = 0L
        private set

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
        return if (base != null && last != null) bankedMillis + pcrDeltaMillis(base, last)
        else bankedMillis + (clock() - chunkStartClock)
    }

    private fun onPacket(p: ByteArray) {
        val pcr = readPcr(p)
        if (pcr != null) {
            val last = lastPcr
            if (last != null && basePcr != null) {
                val step = pcrDeltaMillis(last, pcr)
                // A jump backwards (the 33-bit counter wrapping reads as a small step) or forwards
                // by more than a few seconds is a discontinuity: a new programme, a reconnect.
                if (step > MAX_PCR_STEP_MILLIS) {
                    bankedMillis += pcrDeltaMillis(basePcr!!, last)
                    basePcr = pcr
                }
            }
            if (basePcr == null) basePcr = pcr
            lastPcr = pcr
        }

        if (bytesInChunk > 0) {
            val elapsed = currentChunkMillis()
            val randomAccess = isRandomAccess(p)
            if ((randomAccess && elapsed >= targetMillis) || elapsed >= targetMillis * FORCE_FACTOR) {
                sink.cut(elapsed.coerceAtLeast(1L))
                bytesInChunk = 0
                bankedMillis = 0
                chunkStartClock = clock()
                // The next chunk starts where this one ended, so the durations add up to the stream.
                basePcr = lastPcr
            }
        }
        sink.write(p, 0, PACKET)
        bytesInChunk += PACKET
    }

    companion object {
        const val PACKET = 188
        private const val SYNC: Byte = 0x47

        /** A chunk this many times the target is cut even without a random-access point. */
        const val FORCE_FACTOR = 2L

        private const val MAX_PCR_STEP_MILLIS = 5_000L
        private const val PCR_WRAP = 1L shl 33

        /** The PCR base (90 kHz) in [p]'s adaptation field, or null when it carries none. */
        fun readPcr(p: ByteArray): Long? {
            val control = (p[3].toInt() shr 4) and 0x3
            if (control != 2 && control != 3) return null
            val length = p[4].toInt() and 0xff
            if (length < 7) return null
            val flags = p[5].toInt() and 0xff
            if (flags and 0x10 == 0) return null
            return ((p[6].toLong() and 0xff) shl 25) or
                ((p[7].toLong() and 0xff) shl 17) or
                ((p[8].toLong() and 0xff) shl 9) or
                ((p[9].toLong() and 0xff) shl 1) or
                ((p[10].toLong() and 0xff) shr 7)
        }

        /** The encoder marked this packet as where a decoder can start: a new picture begins here. */
        fun isRandomAccess(p: ByteArray): Boolean {
            val payloadStart = p[1].toInt() and 0x40 != 0
            val control = (p[3].toInt() shr 4) and 0x3
            if (!payloadStart || (control != 2 && control != 3)) return false
            val length = p[4].toInt() and 0xff
            return length > 0 && (p[5].toInt() and 0x40) != 0
        }

        /** Milliseconds from PCR [from] to [to], allowing for the 33-bit counter wrapping. */
        fun pcrDeltaMillis(from: Long, to: Long): Long = Math.floorMod(to - from, PCR_WRAP) / 90L
    }
}
