/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.timeshift

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayOutputStream

class TimeshiftWindowTest {

    @Test
    fun `the buffer is capped by duration, dropping the oldest chunks first`() {
        val window = TimeshiftWindow(maxDurationMillis = 30_000, maxBytes = Long.MAX_VALUE, maxChunkMillis = 8_000)
        val dropped = mutableListOf<TimeshiftChunk>()
        repeat(10) { dropped += window.add(chunkMillis = 4_000, chunkBytes = 1_000) }
        // 10 chunks of 4 s is 40 s; 30 s keeps 7 (28 s), and the first three went, oldest first.
        assertThat(window.durationMillis).isEqualTo(28_000)
        assertThat(dropped.map { it.sequence }).containsExactly(0L, 1L, 2L).inOrder()
        assertThat(window.all.first().sequence).isEqualTo(3)
    }

    @Test
    fun `the buffer is capped by disk use too, whichever bites first`() {
        val window = TimeshiftWindow(maxDurationMillis = 30 * 60_000L, maxBytes = 10_000, maxChunkMillis = 8_000)
        repeat(20) { window.add(4_000, 3_000) }
        assertThat(window.bytes).isAtMost(10_000)
        assertThat(window.size).isEqualTo(3)
    }

    @Test
    fun `the newest chunk is kept even when it alone is over the cap`() {
        val window = TimeshiftWindow(maxDurationMillis = 1_000, maxBytes = 10, maxChunkMillis = 8_000)
        window.add(4_000, 5_000)
        val dropped = window.add(4_000, 5_000)
        assertThat(dropped).hasSize(1)
        assertThat(window.size).isEqualTo(1)
        assertThat(window.all.single().sequence).isEqualTo(1)
    }

    @Test
    fun `the playlist is a sliding live window the player can follow`() {
        val window = TimeshiftWindow(maxDurationMillis = 8_000, maxBytes = Long.MAX_VALUE, maxChunkMillis = 8_000)
        assertThat(window.nextFileName()).isEqualTo("chunk_000000.ts")
        window.add(4_000, 1)
        window.add(4_040, 1)
        window.add(3_960, 1)
        val playlist = window.playlist()
        assertThat(playlist).startsWith("#EXTM3U\n")
        assertThat(playlist).contains("#EXT-X-TARGETDURATION:8\n")
        // The first chunk was let go, so the sequence moves on with it.
        assertThat(playlist).contains("#EXT-X-MEDIA-SEQUENCE:1\n")
        assertThat(playlist).contains("#EXTINF:4.040,\nchunk_000001.ts\n")
        assertThat(playlist).contains("#EXTINF:3.960,\nchunk_000002.ts\n")
        assertThat(playlist).doesNotContain("chunk_000000.ts")
        // Live: never ends.
        assertThat(playlist).doesNotContain("ENDLIST")
    }
}

class TimeshiftMathTest {

    private val thirtyMinutes = 30 * 60_000L

    @Test
    fun `a long rewind window of the stream's own is used, anything else is buffered here`() {
        fun mode(dynamic: Boolean, seekable: Boolean, window: Long, enabled: Boolean = true, live: Boolean = true) =
            TimeshiftMath.mode(enabled, live, dynamic, seekable, window, thirtyMinutes)

        assertThat(mode(dynamic = true, seekable = true, window = 2 * 60 * 60_000L)).isEqualTo(TimeshiftMath.Mode.NATIVE)
        assertThat(mode(dynamic = true, seekable = true, window = 6 * 60_000L)).isEqualTo(TimeshiftMath.Mode.NATIVE)
        // The usual IPTV HLS window of a minute or so is not worth pausing in.
        assertThat(mode(dynamic = true, seekable = true, window = 60_000L)).isEqualTo(TimeshiftMath.Mode.LOCAL)
        // A raw .ts feed can't be seeked at all.
        assertThat(mode(dynamic = false, seekable = false, window = 0)).isEqualTo(TimeshiftMath.Mode.LOCAL)
        assertThat(mode(dynamic = true, seekable = true, window = 60 * 60_000L, enabled = false)).isEqualTo(TimeshiftMath.Mode.OFF)
        assertThat(mode(dynamic = false, seekable = true, window = 0, live = false)).isEqualTo(TimeshiftMath.Mode.OFF)
        // A short buffer setting is satisfied by a shorter window.
        assertThat(TimeshiftMath.mode(true, true, true, true, 3 * 60_000L, requestedBufferMillis = 2 * 60_000L))
            .isEqualTo(TimeshiftMath.Mode.NATIVE)
    }

    @Test
    fun `behind live discounts the cushion the player always keeps`() {
        assertThat(TimeshiftMath.behindLive(windowMillis = 600_000, positionMillis = 570_000, baselineMillis = 30_000)).isEqualTo(0)
        assertThat(TimeshiftMath.behindLive(600_000, 450_000, 30_000)).isEqualTo(120_000)
        assertThat(TimeshiftMath.behindLive(600_000, 590_000, 30_000)).isEqualTo(0)
        assertThat(TimeshiftMath.isAtLive(5_000)).isTrue()
        assertThat(TimeshiftMath.isAtLive(60_000)).isFalse()
    }

    @Test
    fun `seeks stay inside what can be played, and past live means live`() {
        fun seek(position: Long, delta: Long) =
            TimeshiftMath.seekTarget(position, delta, windowMillis = 600_000, baselineMillis = 6_000, safetyMillis = 8_000)
        assertThat(seek(300_000, -30_000)).isEqualTo(270_000)
        assertThat(seek(20_000, -30_000)).isEqualTo(8_000)
        assertThat(seek(300_000, 30_000)).isEqualTo(330_000)
        assertThat(seek(580_000, 30_000)).isNull()
    }

    @Test
    fun `the disk budget leaves room for everything else`() {
        val mb = 1024L * 1024L
        assertThat(TimeshiftMath.diskBudget(freeBytes = 100 * mb)).isEqualTo(0)
        assertThat(TimeshiftMath.diskBudget(freeBytes = 4_000 * mb)).isEqualTo(1_000 * mb)
        assertThat(TimeshiftMath.diskBudget(freeBytes = 200_000 * mb)).isEqualTo(8 * 1024 * mb)
        assertThat(TimeshiftMath.diskBudget(freeBytes = 600 * mb)).isEqualTo(88 * mb)
    }
}

class TsChunkerTest {

    /** A TS packet; with [pcrMillis] it carries a PCR, with [randomAccess] it starts a picture. */
    private fun packet(pcrMillis: Long? = null, randomAccess: Boolean = false): ByteArray {
        val p = ByteArray(TsChunker.PACKET) { 0xff.toByte() }
        p[0] = 0x47
        p[1] = (if (randomAccess) 0x40 else 0x00).toByte()
        p[2] = 0x100.toByte()
        if (pcrMillis == null && !randomAccess) {
            p[3] = 0x10 // payload only
            return p
        }
        p[3] = 0x30 // adaptation field and payload
        p[4] = 7
        var flags = 0
        if (randomAccess) flags = flags or 0x40
        if (pcrMillis != null) flags = flags or 0x10
        p[5] = flags.toByte()
        if (pcrMillis != null) {
            val base = pcrMillis * 90
            p[6] = (base shr 25).toByte()
            p[7] = (base shr 17).toByte()
            p[8] = (base shr 9).toByte()
            p[9] = (base shr 1).toByte()
            p[10] = ((base and 1) shl 7).toByte()
        }
        return p
    }

    private class Recorder : TsChunker.Sink {
        val cuts = mutableListOf<Long>()
        val chunks = mutableListOf<ByteArrayOutputStream>(ByteArrayOutputStream())
        override fun write(bytes: ByteArray, offset: Int, length: Int) = chunks.last().write(bytes, offset, length)
        override fun cut(durationMillis: Long) {
            cuts += durationMillis
            chunks += ByteArrayOutputStream()
        }
    }

    @Test
    fun `reads the PCR and the random-access flag`() {
        assertThat(TsChunker.readPcr(packet(pcrMillis = 12_345))).isEqualTo(12_345L * 90)
        assertThat(TsChunker.readPcr(packet())).isNull()
        assertThat(TsChunker.isRandomAccess(packet(randomAccess = true))).isTrue()
        assertThat(TsChunker.isRandomAccess(packet(pcrMillis = 1))).isFalse()
        assertThat(TsChunker.pcrDeltaMillis(from = (1L shl 33) - 90, to = 90)).isEqualTo(2)
    }

    @Test
    fun `cuts at the first picture start after the target, timed by the stream's clock`() {
        val sink = Recorder()
        // The wall clock never moves: only the PCR can time the chunks.
        val chunker = TsChunker(targetMillis = 4_000, sink = sink, clock = { 0L })
        for (ms in 0L..12_000L step 500) {
            chunker.feed(packet(pcrMillis = ms, randomAccess = ms % 2_000 == 0L))
            chunker.feed(packet())
        }
        assertThat(sink.cuts).containsExactly(4_000L, 4_000L, 4_000L).inOrder()
        // Every chunk is whole packets.
        sink.chunks.forEach { assertThat(it.size() % TsChunker.PACKET).isEqualTo(0) }
        // The cut lands just before a random-access packet.
        val second = sink.chunks[1].toByteArray()
        assertThat(TsChunker.isRandomAccess(second.copyOfRange(0, TsChunker.PACKET))).isTrue()
    }

    @Test
    fun `cuts anyway when the encoder never marks a picture start`() {
        val sink = Recorder()
        val chunker = TsChunker(targetMillis = 4_000, sink = sink, clock = { 0L })
        for (ms in 0L..20_000L step 500) chunker.feed(packet(pcrMillis = ms))
        assertThat(sink.cuts).isNotEmpty()
        sink.cuts.forEach { assertThat(it).isEqualTo(4_000L * TsChunker.FORCE_FACTOR) }
    }

    @Test
    fun `packets split across reads are put back together, and junk before a sync byte is skipped`() {
        val sink = Recorder()
        val chunker = TsChunker(targetMillis = 4_000, sink = sink, clock = { 0L })
        val stream = ByteArrayOutputStream()
        stream.write(byteArrayOf(1, 2, 3))
        for (ms in 0L..9_000L step 1_000) stream.write(packet(pcrMillis = ms, randomAccess = true))
        val bytes = stream.toByteArray()
        var i = 0
        while (i < bytes.size) {
            val n = minOf(77, bytes.size - i)
            chunker.feed(bytes, i, n)
            i += n
        }
        assertThat(chunker.droppedBytes).isEqualTo(3)
        assertThat(sink.cuts).containsExactly(4_000L, 4_000L).inOrder()
        assertThat(sink.chunks.sumOf { it.size() }).isEqualTo(10 * TsChunker.PACKET)
    }

    @Test
    fun `a jump in the stream's clock doesn't make a chunk look hours long`() {
        val sink = Recorder()
        val chunker = TsChunker(targetMillis = 4_000, sink = sink, clock = { 0L })
        chunker.feed(packet(pcrMillis = 0, randomAccess = true))
        chunker.feed(packet(pcrMillis = 2_000))
        // A reconnect: the clock restarts far away.
        chunker.feed(packet(pcrMillis = 3_600_000))
        chunker.feed(packet(pcrMillis = 3_601_000))
        chunker.feed(packet(pcrMillis = 3_602_500, randomAccess = true))
        assertThat(sink.cuts).containsExactly(4_500L)
    }

    @Test
    fun `without any PCR the wall clock times the chunks`() {
        val sink = Recorder()
        var now = 0L
        val chunker = TsChunker(targetMillis = 4_000, sink = sink, clock = { now })
        repeat(10) {
            chunker.feed(packet(randomAccess = true))
            now += 1_000
        }
        assertThat(sink.cuts).containsExactly(4_000L, 4_000L).inOrder()
    }
}
