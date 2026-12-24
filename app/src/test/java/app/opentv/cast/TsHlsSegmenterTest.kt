package app.opentv.cast

import app.opentv.player.TsClock
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TsHlsSegmenterTest {

    private fun resource(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("cast/$name")!!.use { it.readBytes() }

    /** Feeds [data] in awkward chunk sizes, as a socket would deliver it. */
    private fun TsHlsSegmenter.feedInChunks(data: ByteArray, chunk: Int) {
        var at = 0
        while (at < data.size) {
            val n = minOf(chunk, data.size - at)
            feed(data, at, n)
            at += n
        }
    }

    private fun pid(b: ByteArray, o: Int) = ((b[o + 1].toInt() and 0x1F) shl 8) or (b[o + 2].toInt() and 0xFF)

    @Test
    fun `a stream is cut into segments that each start with the tables and a keyframe`() {
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 20)
        segmenter.feedInChunks(resource("sample.ts"), 1000) // not a multiple of 188
        assertThat(segmenter.producedCount).isAtLeast(4)
        for (n in 0 until segmenter.producedCount) {
            val s = segmenter.segment(n)!!
            assertThat(s.bytes.size % 188).isEqualTo(0)
            assertThat(s.bytes[0]).isEqualTo(0x47.toByte())
            assertThat(pid(s.bytes, 0)).isEqualTo(0) // PAT first
            assertThat(pid(s.bytes, 188)).isNotEqualTo(0) // then the PMT
            // Third packet starts the keyframe: payload-unit-start with the random-access flag.
            val o = 376
            assertThat(s.bytes[o + 1].toInt() and 0x40).isNotEqualTo(0)
            assertThat(s.bytes[o + 5].toInt() and 0x40).isNotEqualTo(0)
            // The first two are short: whoever waits for them has nothing in hand yet.
            assertThat(s.seconds).isWithin(0.6).of(if (n < 2) 1.0 else 2.0)
        }
    }

    @Test
    fun `no packet is lost or repeated across segments`() {
        val data = resource("sample.ts")
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 50)
        segmenter.feedInChunks(data, 4096)
        // Media packets (everything but the tables) in the segments must be a prefix of the input's.
        fun media(bytes: ByteArray): List<Int> {
            val out = ArrayList<Int>()
            var o = 0
            while (o + 188 <= bytes.size) {
                val p = pid(bytes, o)
                if (p != 0 && p != 4096) out += java.util.Arrays.hashCode(bytes.copyOfRange(o, o + 188))
                o += 188
            }
            return out
        }
        val joined = (0 until segmenter.producedCount).flatMap { media(segmenter.segment(it)!!.bytes) }
        val input = media(data)
        assertThat(joined.size).isGreaterThan(input.size / 2)
        // The first segment starts at the first keyframe, so allow a short lead-in to be skipped.
        val start = input.indexOf(joined.first())
        assertThat(start).isAtLeast(0)
        assertThat(input.subList(start, start + joined.size)).isEqualTo(joined)
    }

    @Test
    fun `the playlist is a sliding live window`() {
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 2)
        val data = resource("sample.ts")
        assertThat(segmenter.playlist({ "seg$it.ts" })).isNull()
        segmenter.feedInChunks(data, 7 * 188)
        val playlist = segmenter.playlist({ "seg$it.ts" })!!
        val last = segmenter.producedCount - 1
        assertThat(last).isAtLeast(5)
        assertThat(playlist).startsWith("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-PLAYLIST-TYPE:EVENT\n")
        assertThat(playlist).contains("#EXT-X-MEDIA-SEQUENCE:${last - 1}\n")
        assertThat(playlist).contains("seg${last - 1}.ts\n")
        assertThat(playlist).endsWith("seg$last.ts\n")
        assertThat(playlist).doesNotContain("#EXT-X-ENDLIST")
        assertThat(playlist).doesNotContain("seg${last - 2}.ts")
        // Old segments are dropped, but a few just outside the window are still served.
        assertThat(segmenter.segment(last - 2)).isNotNull()
        assertThat(segmenter.segment(0)).isNull()
        val target = Regex("TARGETDURATION:(\\d+)").find(playlist)!!.groupValues[1].toInt()
        Regex("#EXTINF:([0-9.]+),").findAll(playlist).forEach {
            assertThat(it.groupValues[1].toDouble()).isAtMost(target.toDouble())
        }
    }

    /** Many a provider begins with half a minute at once, and the television has only seen the first of it. */
    @Test
    fun `nothing goes that the television hasn't had yet`() {
        val data = resource("sample.ts")
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 2)
        var at = 0
        while (segmenter.producedCount == 0L) { segmenter.feed(data, at, 188); at += 188 }
        fun listed() = Regex("seg(\\d+)").findAll(segmenter.playlist({ "seg$it.ts" })!!).map { it.groupValues[1].toLong() }.toList()
        assertThat(listed()).containsExactly(0L)
        assertThat(segmenter.handOut(0)).isNotNull()
        segmenter.feed(data, at)
        val last = segmenter.producedCount - 1
        assertThat(last).isAtLeast(6)
        assertThat(listed()).isEqualTo((1..last).toList())
        // It takes them one after the other, and what it has had goes.
        for (n in 1..last - 1) assertThat(segmenter.handOut(n)).isNotNull()
        segmenter.interrupted()
        segmenter.feed(data)
        assertThat(listed().first()).isEqualTo(last)
        assertThat(segmenter.leftBehind).isFalse()
        assertThat(segmenter.segment(1)).isNull()
    }

    @Test
    fun `a television that is paused for long is left behind`() {
        val data = resource("sample.ts")
        for (limits in listOf(30.0 to Long.MAX_VALUE, 1e9 to data.size * 2L)) {
            val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 2, maxHeldSeconds = limits.first, maxHeldBytes = limits.second)
            fun more() { segmenter.feed(data); segmenter.interrupted() }
            more()
            segmenter.playlist({ "$it" })
            segmenter.handOut(segmenter.producedCount - 2)
            more()
            assertThat(segmenter.leftBehind).isFalse()
            repeat(3) { more() }
            assertThat(segmenter.leftBehind).isTrue()
            val held = segmenter.all(from = segmenter.producedCount - 12).filterNotNull()
            assertThat(held.sumOf { it.seconds }).isAtMost(limits.first)
            assertThat(held.sumOf { it.bytes.size.toLong() }).isAtMost(limits.second)
            // From the start of the list on it is fine again.
            segmenter.handOut(held.first().sequence)
            assertThat(segmenter.leftBehind).isFalse()
        }
    }

    @Test
    fun `one that hasn't asked for anything yet starts near the end`() {
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 3)
        repeat(5) { segmenter.feed(resource("sample.ts")); segmenter.interrupted() }
        assertThat(segmenter.leftBehind).isFalse()
        assertThat(segmenter.playlist({ "seg$it.ts" })).contains("#EXT-X-MEDIA-SEQUENCE:${segmenter.producedCount - 3}\n")
        assertThat(segmenter.leftBehind).isFalse()
    }

    /** A television that gets the channel as one stream is given one piece after the other, without a list. */
    @Test
    fun `what a television is to begin with is kept until it has had it`() {
        val segmenter = TsHlsSegmenter(targetSeconds = 1.0, keepSegments = 3)
        segmenter.feed(resource("sample.ts"))
        val first = segmenter.startWith(4.0)!!
        assertThat(segmenter.secondsFrom(first)).isAtLeast(4.0)
        assertThat(segmenter.secondsFrom(first + 1)).isLessThan(4.0)
        // A lot more comes in before it gets to that.
        repeat(5) { segmenter.interrupted(); segmenter.feed(resource("sample.ts")) }
        assertThat(segmenter.isGone(first)).isFalse()
        assertThat(segmenter.handOut(first)).isNotNull()
    }

    @Test
    fun `a piece that is still to come isn't taken for one that was dropped`() {
        val segmenter = TsHlsSegmenter(targetSeconds = 1.0, keepSegments = 3)
        assertThat(segmenter.isGone(0)).isFalse()
        repeat(3) { segmenter.feed(resource("sample.ts")); segmenter.interrupted() }
        assertThat(segmenter.isGone(0)).isTrue()
        val newest = segmenter.producedCount - 1
        for (n in listOf(newest, newest + 1, newest + 2)) assertThat(segmenter.isGone(n)).isFalse()
        assertThat(segmenter.segment(newest)).isNotNull()
        assertThat(segmenter.segment(newest + 1)).isNull()
    }

    /** A television starts to load with the first piece; it waits by itself until it has enough. */
    @Test
    fun `one piece is enough for a playlist`() {
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0)
        val data = resource("sample.ts")
        var at = 0
        while (segmenter.producedCount == 0L) { segmenter.feed(data, at, 188); at += 188 }
        assertThat(segmenter.playlist({ "seg$it.ts" })).endsWith(",\nseg0.ts\n")
    }

    @Test
    fun `a stream that comes in between two keyframes begins with the next`() {
        val data = resource("sample.ts")
        // Sound has the flag as well, on nearly every packet that begins some.
        fun isKeyframe(b: ByteArray, o: Int) = pid(b, o) == 0x100 && b[o + 1].toInt() and 0x40 != 0 && b[o + 3].toInt() and 0x20 != 0 &&
            b[o + 4].toInt() and 0xff > 0 && b[o + 5].toInt() and 0x40 != 0
        val keyframes = (0 until data.size / 188).filter { isKeyframe(data, it * 188) }
        assertThat(keyframes.size).isAtLeast(3)
        val between = (keyframes[1] + keyframes[2]) / 2
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 20)
        segmenter.feed(data, between * 188)
        val first = segmenter.segment(0)!!.bytes
        // After the two tables.
        assertThat(first.copyOfRange(2 * 188, 3 * 188)).isEqualTo(data.copyOfRange(keyframes[2] * 188, (keyframes[2] + 1) * 188))
        assertThat(segmenter.segment(0)!!.seconds).isWithin(0.6).of(1.0)
        // The same after a break.
        segmenter.interrupted()
        val before = segmenter.producedCount
        assertThat(segmenter.segment(before - 1)!!.discontinuity).isFalse()
        segmenter.feed(data, between * 188)
        assertThat(segmenter.segment(before)!!.bytes).isEqualTo(first)
    }

    @Test
    fun `junk before the first packet is skipped`() {
        val data = ByteArray(301) { 0x11 } + resource("sample.ts")
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0)
        segmenter.feedInChunks(data, 999)
        assertThat(segmenter.producedCount).isAtLeast(4)
    }

    @Test
    fun `a radio stream with no video still flows`() {
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 20)
        segmenter.feedInChunks(resource("radio.ts"), 1500)
        assertThat(segmenter.producedCount).isAtLeast(4)
        assertThat(segmenter.segment(0)!!.seconds).isWithin(1.0).of(2.0)
    }

    @Test
    fun `a stream with no keyframe flags or clock is still cut, by size`() {
        // Null packets with a PAT and PMT every so often: no video, no PCR.
        val source = resource("sample.ts")
        fun firstWithPid(wanted: Int): ByteArray {
            var o = 0
            while (pid(source, o) != wanted) o += 188
            return source.copyOfRange(o, o + 188)
        }
        val pat = firstWithPid(0)
        val pmt = firstWithPid(4096)
        val filler = ByteArray(188).also { it[0] = 0x47; it[1] = 0x41; it[2] = 0x00; it[3] = 0x10 } // pid 0x100, unit start
        val stream = java.io.ByteArrayOutputStream()
        repeat(40) { stream.write(pat); stream.write(pmt); repeat(100) { stream.write(filler) } }
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0, maxSegmentBytes = 188 * 500, keepSegments = 50)
        segmenter.feed(stream.toByteArray())
        assertThat(segmenter.producedCount).isAtLeast(5)
    }

    /** The same packets with their clock moved on by [seconds], and where asked for on other [pids]. */
    private fun later(data: ByteArray, seconds: Long, pids: Int = 0): ByteArray {
        val out = data.copyOf()
        for (o in out.indices step 188) {
            if (pids != 0) {
                val pid = pid(out, o) + pids
                out[o + 1] = ((out[o + 1].toInt() and 0xE0) or (pid shr 8)).toByte()
                out[o + 2] = pid.toByte()
            }
            val time = (TsClock.timeIn(out, o) ?: continue) + seconds * 90_000
            out[o + 6] = (time shr 25).toByte()
            out[o + 7] = (time shr 17).toByte()
            out[o + 8] = (time shr 9).toByte()
            out[o + 9] = (time shr 1).toByte()
            out[o + 10] = ((out[o + 10].toInt() and 0x7F) or ((time and 1).toInt() shl 7)).toByte()
        }
        return out
    }

    private fun TsHlsSegmenter.all() = (0 until producedCount).map { segment(it)!! }
    private fun TsHlsSegmenter.all(from: Long) = (from until producedCount).map { segment(it) }

    @Test
    fun `a clock that starts again within one connection is marked as well`() {
        val data = resource("sample.ts")
        for (jump in listOf(0L, 3_600L)) { // back to the start, and an hour on
            val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 30)
            segmenter.feedInChunks(data, 2000)
            val before = segmenter.producedCount
            segmenter.feedInChunks(later(data, jump), 2000)
            val all = segmenter.all()
            val marked = all.filter { it.discontinuity }
            assertThat(marked).hasSize(1)
            // The end of what was before gets a segment of its own, and the mark comes right after that.
            assertThat(marked.single().sequence).isEqualTo(before + 1)
            assertThat(all.maxOf { it.seconds }).isLessThan(3.0)
            assertThat(all.sumOf { it.seconds }).isWithin(2.5).of(2.0 * CLIP_SECONDS)
        }
    }

    @Test
    fun `a clock that goes on is no break, also when its counter starts again`() {
        val data = resource("sample.ts")
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 30)
        val wrap = (1L shl 33) / 90_000 - 5 // the counter is full in the middle of the clip
        segmenter.feedInChunks(later(data, wrap), 2000)
        segmenter.feedInChunks(later(data, wrap + CLIP_SECONDS), 2000)
        assertThat(segmenter.producedCount).isAtLeast(12)
        assertThat(segmenter.all().none { it.discontinuity }).isTrue()
        assertThat(segmenter.all().maxOf { it.seconds }).isLessThan(3.0)
    }

    @Test
    fun `the clock of another programme in the same stream doesn't count`() {
        val data = resource("sample.ts")
        val other = later(data, seconds = 50_000, pids = 0x700)
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 30)
        for (o in data.indices step 188) {
            segmenter.feed(data, o, 188)
            if (pid(data, o) >= 0x100 && pid(data, o) != 4096) segmenter.feed(other, o, 188)
        }
        assertThat(segmenter.producedCount).isAtLeast(4)
        assertThat(segmenter.all().none { it.discontinuity }).isTrue()
    }

    @Test
    fun `a dropped and reopened stream is marked as a discontinuity`() {
        val data = resource("sample.ts")
        val segmenter = TsHlsSegmenter(targetSeconds = 2.0, keepSegments = 3)
        segmenter.feedInChunks(data, 2000)
        val before = segmenter.producedCount
        assertThat(segmenter.playlist({ "s$it" })).contains("#EXT-X-DISCONTINUITY-SEQUENCE:0\n")
        assertThat(segmenter.playlist({ "s$it" })).doesNotContain("#EXT-X-DISCONTINUITY\n")

        segmenter.interrupted()
        // What had come in since the last cut is there as well, up to the last whole picture.
        val rest = segmenter.segment(before)!!
        assertThat(rest.discontinuity).isFalse()
        assertThat(rest.seconds).isLessThan(2.5)
        assertThat(segmenter.producedCount).isEqualTo(before + 1)
        val kept = rest.bytes.copyOfRange(rest.bytes.size - 188, rest.bytes.size)
        val next = (0 until data.size step 188).last { data.copyOfRange(it, it + 188).contentEquals(kept) } + 188
        assertThat(pid(data, next)).isEqualTo(0x100)
        assertThat(data[next + 1].toInt() and 0x40).isNotEqualTo(0)

        val half = data.size / 188 / 5 * 188 // two short segments' worth
        segmenter.feedInChunks(data.copyOfRange(0, half), 2000)
        val playlist = segmenter.playlist({ "s$it" })!!
        assertThat(segmenter.segment(before + 1)!!.discontinuity).isTrue()
        assertThat(playlist).contains("#EXT-X-DISCONTINUITY\n#EXTINF")
        assertThat(playlist).contains("#EXT-X-DISCONTINUITY-SEQUENCE:0\n")

        // Once the marked segment has left the window, the counter says one has gone by.
        segmenter.handOut(segmenter.producedCount - 1)
        segmenter.feedInChunks(data.copyOfRange(half, data.size), 2000)
        val later = segmenter.playlist({ "s$it" })!!
        assertThat(later).doesNotContain("#EXT-X-DISCONTINUITY\n")
        assertThat(later).contains("#EXT-X-DISCONTINUITY-SEQUENCE:1\n")
    }

    private companion object {
        /** How long sample.ts is. */
        const val CLIP_SECONDS = 14L
    }
}
