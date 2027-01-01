/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.timeshift

import app.opentv.player.TsClock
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
        assertThat(playlist).doesNotContain("DISCONTINUITY")
        // Unless there is nothing more to come.
        assertThat(window.playlist(over = true)).isEqualTo(playlist + "#EXT-X-ENDLIST\n")
    }

    /** Without the mark the player waits for ever for the picture that would have followed. */
    @Test
    fun `a break is marked, and still counted when it has left the window`() {
        val window = TimeshiftWindow(maxDurationMillis = 12_000, maxBytes = Long.MAX_VALUE, maxChunkMillis = 8_000)
        // Nothing was there to break off.
        window.interrupted()
        window.add(4_000, 1)
        window.interrupted()
        window.interrupted()
        window.add(4_000, 1)
        window.add(4_000, 1)
        assertThat(window.playlist()).endsWith(
            "#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:4.000,\nchunk_000000.ts\n" +
                "#EXT-X-DISCONTINUITY\n#EXTINF:4.000,\nchunk_000001.ts\n#EXTINF:4.000,\nchunk_000002.ts\n",
        )

        // The break is right in front now. It is still in the list, so it hasn't been left behind.
        window.add(4_000, 1)
        assertThat(window.playlist()).contains("#EXT-X-MEDIA-SEQUENCE:1\n#EXT-X-DISCONTINUITY-SEQUENCE:0\n#EXT-X-DISCONTINUITY\n#EXTINF")
        window.add(4_000, 1)
        assertThat(window.playlist()).contains("#EXT-X-MEDIA-SEQUENCE:2\n#EXT-X-DISCONTINUITY-SEQUENCE:1\n#EXTINF")
    }
}

class TimeshiftMathTest {

    private val thirtyMinutes = 30 * 60_000L

    @Test
    fun `observing a short native seek leaves local buffering off`() {
        assertThat(TimeshiftMath.canObserveNativeSeek(false, true, true, true, 30_000)).isTrue()
        assertThat(TimeshiftMath.mode(false, true, true, true, 30_000, thirtyMinutes)).isEqualTo(TimeshiftMath.Mode.OFF)
        assertThat(TimeshiftMath.canObserveNativeSeek(true, true, true, true, 30_000)).isFalse()
    }

    @Test
    fun `a native seek requires live video and a known moving seekable window`() {
        assertThat(TimeshiftMath.canObserveNativeSeek(false, false, true, true, 30_000)).isFalse()
        assertThat(TimeshiftMath.canObserveNativeSeek(false, true, false, true, 30_000)).isFalse()
        assertThat(TimeshiftMath.canObserveNativeSeek(false, true, true, false, 30_000)).isFalse()
        assertThat(TimeshiftMath.canObserveNativeSeek(false, true, true, true, 0)).isFalse()
        assertThat(TimeshiftMath.canObserveNativeSeek(false, true, true, true, -1)).isFalse()
    }

    @Test
    fun `a long rewind window of the stream's own is used, anything else is buffered here`() {
        fun mode(dynamic: Boolean, seekable: Boolean, window: Long, enabled: Boolean = true, live: Boolean = true) =
            TimeshiftMath.mode(enabled, live, dynamic, seekable, window, thirtyMinutes)

        assertThat(mode(dynamic = true, seekable = true, window = 2 * 60 * 60_000L)).isEqualTo(TimeshiftMath.Mode.NATIVE)
        assertThat(mode(dynamic = true, seekable = true, window = 6 * 60_000L)).isEqualTo(TimeshiftMath.Mode.NATIVE)
        // The usual IPTV HLS window of a minute or so is not worth pausing in.
        assertThat(mode(dynamic = true, seekable = true, window = 60_000L)).isEqualTo(TimeshiftMath.Mode.LOCAL)
        // A file in the list of channels has all of itself to go back in, and nothing in it is live.
        assertThat(mode(dynamic = false, seekable = true, window = 30_000L)).isEqualTo(TimeshiftMath.Mode.OFF)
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
    private fun packet(pcrMillis: Long? = null, randomAccess: Boolean = false, pid: Int = 0x100): ByteArray {
        val p = ByteArray(TsChunker.PACKET) { 0xff.toByte() }
        p[0] = 0x47
        p[1] = ((if (randomAccess) 0x40 else 0x00) or (pid shr 8)).toByte()
        p[2] = pid.toByte()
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

        /** Which chunks have a clock of their own. */
        val jumps = mutableListOf<Int>()
        override fun write(bytes: ByteArray, offset: Int, length: Int) = chunks.last().write(bytes, offset, length)
        override fun cut(durationMillis: Long) {
            cuts += durationMillis
            chunks += ByteArrayOutputStream()
        }
        override fun jumped() {
            jumps += chunks.lastIndex
        }

        /** What kinds of packets a chunk has, in order. */
        fun pids(chunk: Int): List<Int> = chunks[chunk].toByteArray().toList().chunked(TsChunker.PACKET)
            .map { ((it[1].toInt() and 0x1f) shl 8) or (it[2].toInt() and 0xff) }
    }

    @Test
    fun `reads the PCR and the random-access flag`() {
        assertThat(TsClock.timeIn(packet(pcrMillis = 12_345))).isEqualTo(12_345L * 90)
        assertThat(TsClock.timeIn(packet())).isNull()
        assertThat(TsChunker.isRandomAccess(packet(randomAccess = true))).isTrue()
        assertThat(TsChunker.isRandomAccess(packet(pcrMillis = 1))).isFalse()
        assertThat(TsClock.millis(from = (1L shl 33) - 90, to = 90)).isEqualTo(2)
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
    fun `a jump in the stream's clock starts a chunk, and doesn't make one look hours long`() {
        for (elsewhere in listOf(3_600_000L, 500L)) {
            val sink = Recorder()
            val chunker = TsChunker(targetMillis = 4_000, sink = sink, clock = { 0L })
            chunker.feed(packet(pcrMillis = 10_000, randomAccess = true))
            chunker.feed(packet(pcrMillis = 12_000))
            // The provider's encoder starts again, and the connection stays.
            chunker.feed(packet(pcrMillis = elsewhere, randomAccess = true))
            chunker.feed(packet(pcrMillis = elsewhere + 3_000))
            chunker.feed(packet(pcrMillis = elsewhere + 4_500, randomAccess = true))
            assertThat(sink.cuts).containsExactly(2_000L, 4_500L).inOrder()
            assertThat(sink.jumps).containsExactly(1)
        }
    }

    @Test
    fun `what comes over a new connection starts a chunk of its own`() {
        val sink = Recorder()
        val chunker = TsChunker(targetMillis = 4_000, sink = sink, clock = { 0L })
        chunker.feed(packet(pcrMillis = 0, randomAccess = true))
        chunker.feed(packet(pcrMillis = 2_500))
        // Broken off in the middle of a packet, which nobody will ever see the rest of.
        chunker.feed(packet(), 0, 100)
        chunker.interrupted()
        assertThat(sink.cuts).containsExactly(2_500L)
        chunker.feed(packet(pcrMillis = 2_600, randomAccess = true))
        chunker.feed(packet(pcrMillis = 6_600, randomAccess = true))
        assertThat(sink.cuts).containsExactly(2_500L, 4_000L).inOrder()
        assertThat(sink.jumps).containsExactly(1)
        assertThat(sink.chunks.map { it.size() / TsChunker.PACKET }).containsExactly(2, 1, 1).inOrder()
        // Twice in a row leaves no empty chunk behind.
        chunker.interrupted()
        chunker.interrupted()
        assertThat(sink.cuts).hasSize(3)
    }

    /** A player that starts at a chunk without them throws its first picture away. */
    @Test
    fun `the tables go into the chunk of the picture that they are sent for`() {
        val sink = Recorder()
        val chunker = TsChunker(targetMillis = 4_000, sink = sink, clock = { 0L })
        val tables = listOf(packet(pid = 0), packet(pid = 0x1000), packet(pid = 0x101))
        for (ms in listOf(0L, 2_000L, 4_000L)) {
            tables.forEach { chunker.feed(it) }
            chunker.feed(packet(pcrMillis = ms, randomAccess = true))
            chunker.feed(packet())
        }
        // The encoder starts again, which only shows once its first clock is there.
        tables.forEach { chunker.feed(it) }
        chunker.feed(packet(pcrMillis = 100, randomAccess = true))
        chunker.interrupted()

        val each = listOf(0, 0x1000, 0x101, 0x100, 0x100)
        assertThat(sink.pids(0)).isEqualTo(each + each)
        assertThat(sink.pids(1)).isEqualTo(each)
        assertThat(sink.pids(2)).isEqualTo(each.dropLast(1))
        assertThat(sink.jumps).containsExactly(2, 3).inOrder()
    }

    @Test
    fun `tables that no picture follows are kept in their place`() {
        val sink = Recorder()
        val chunker = TsChunker(targetMillis = 4_000, sink = sink, clock = { 0L })
        chunker.feed(packet(pcrMillis = 0, randomAccess = true))
        chunker.feed(packet(pid = 0))
        repeat(2_000) { chunker.feed(packet(pid = 0x101)) }
        assertThat(sink.pids(0)).hasSize(2_002)
        assertThat(sink.pids(0).indexOf(0)).isEqualTo(1)
    }

    @Test
    fun `several programmes in one stream have a clock each, and one of them is followed`() {
        val sink = Recorder()
        val chunker = TsChunker(targetMillis = 4_000, sink = sink, clock = { 0L })
        for (ms in 0L..8_000L step 100) {
            chunker.feed(packet(pcrMillis = ms, randomAccess = true))
            chunker.feed(packet(pcrMillis = 9_000_000 - ms, pid = 0x200))
        }
        assertThat(sink.cuts).containsExactly(4_000L, 4_000L).inOrder()
        assertThat(sink.jumps).isEmpty()

        // Another source, and the first clock doesn't come any more.
        repeat(60) {
            chunker.feed(packet(pcrMillis = 100L * it, randomAccess = true, pid = 0x200))
            repeat(99) { chunker.feed(packet(pid = 0x201)) }
        }
        assertThat(sink.jumps).hasSize(1)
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
