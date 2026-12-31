/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** HD channels as broadcasters send them: many a picture in two halves, and only the first says when it is due (#156). */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class InterlacedStreamsTest {

    // ---- H.264 -------------------------------------------------------------------------------

    @Test
    fun `both halves arrive as one picture`() {
        val stream = Ts(H264)
        for (n in 0 until 6) {
            stream.packet(h264(n, half = TOP), timeMs = n * 40)
            stream.packet(h264(n, half = BOTTOM), timeMs = null)
        }
        assertThat(read(stream).times()).containsExactly(0, 40, 80, 120, 160, 200).inOrder()
        assertNothingLost(stream)

        // Media3 on its own. If this ever fails, it has learnt it, and InterlacedStreams.kt may no longer be needed for H.264.
        val alone = read(stream, usual).video
        assertThat(alone.samples.sumOf { it.data.size }).isLessThan(alone.received * 6 / 10)
    }

    @Test
    fun `a half that fills many packets arrives whole`() {
        val stream = Ts(H264)
        for (n in 0 until 4) {
            // Two pictures with one number, as those have that no other picture needs.
            stream.packet(h264(n, half = TOP, bytes = 5_000), timeMs = n * 40, saysLength = true)
            stream.packet(h264(n, half = BOTTOM, bytes = 70_000), timeMs = null, saysLength = false)
            stream.packet(h264(n, half = TOP, bytes = 5_000), timeMs = n * 40 + 20, saysLength = true)
            stream.packet(h264(n, half = BOTTOM, bytes = 5_000), timeMs = null, saysLength = true)
        }
        assertNothingLost(stream)
        assertThat(read(stream).times()).isEqualTo((0 until 8).map { it * 20 })
        assertThat(read(stream).video.samples.map { it.data.size > 75_000 }).isEqualTo((0 until 8).map { it % 2 == 0 })
    }

    @Test
    fun `halves with times of their own are one picture too`() {
        val stream = Ts(H264)
        for (n in 0 until 6) {
            stream.packet(h264(n, half = BOTTOM, starts = n == 0), timeMs = n * 40)
            stream.packet(h264(n, half = TOP, starts = false), timeMs = n * 40 + 20)
        }
        assertThat(read(stream).times()).containsExactly(0, 40, 80, 120, 160, 200).inOrder()
        assertNothingLost(stream)
    }

    @Test
    fun `halves and whole pictures take turns`() {
        val stream = Ts(H264)
        for (n in 0 until 12) {
            if (n % 3 == 1) {
                stream.packet(h264(n / 2, half = WHOLE), timeMs = n * 40)
            } else {
                stream.packet(h264(n / 2, half = TOP), timeMs = n * 40)
                // Hardly anything moves, so there is little to send.
                stream.packet(h264(n / 2, half = BOTTOM, bytes = 6), timeMs = null)
            }
        }
        assertThat(read(stream).times()).isEqualTo((0 until 12).map { it * 40 })
        assertNothingLost(stream)
    }

    @Test
    fun `whole pictures are left alone`() {
        for (description in listOf(INTERLACED, PROGRESSIVE)) {
            val stream = Ts(H264)
            for (n in 0 until 8) stream.packet(h264(n, half = WHOLE, description = description), timeMs = n * 40)
            assertSameAsUsual(stream)
        }
    }

    // Pictures are sent in another order than they are shown in, here in groups of 12: 0, 3, 1, 2, 6, 4, 5 and so on.
    private val sendingOrder = (0 until 60).map { n -> n / 12 * 12 + listOf(0, 3, 1, 2, 6, 4, 5, 9, 7, 8, 11, 10)[n % 12] }

    /** Each picture as h264 has it, with the place it says it has. */
    private fun pictures(description: String, step: Int = 2, half: Int = WHOLE) = sendingOrder.map { shown ->
        h264(shown, half, description = description, starts = shown % 12 == 0 && half != BOTTOM, place = shown % 12 * step + if (half == BOTTOM) 1 else 0, key = shown % 12 == 0)
    }

    /** The first pictures come before it is known how long one lasts. The first time of all counts as zero. */
    private fun assertRightFrom(first: Int, stream: Ts, order: List<Int> = sendingOrder) {
        val times = read(stream).times()
        assertThat(times).hasSize(order.size)
        assertThat(times.drop(first)).isEqualTo(order.drop(first).map { (it - order[0]) * 40 })
        assertNothingLost(stream)
    }

    @Test
    fun `several pictures in one packet are each shown when they are due`() {
        for (description in listOf(INTERLACED, PROGRESSIVE)) for (together in 2..5) for (step in 1..2) {
            val stream = Ts(H264)
            pictures(description, step).chunked(together).zip(sendingOrder.chunked(together)) { data, shown ->
                stream.packet(data.reduce(ByteArray::plus), timeMs = shown.first() * 40)
            }
            assertRightFrom(first = 2 * together, stream)
        }
    }

    @Test
    fun `pictures without a time are shown when they are due`() {
        for (description in listOf(INTERLACED, PROGRESSIVE)) {
            val stream = Ts(H264)
            pictures(description).zip(sendingOrder) { data, shown ->
                // Only those that others are made from say when they are due.
                stream.packet(data, timeMs = if (shown % 12 % 3 == 0 || shown % 12 == 11) shown * 40 else null)
            }
            assertRightFrom(first = 4, stream)
        }
    }

    @Test
    fun `one time for a whole group is enough`() {
        val stream = Ts(H264)
        pictures(PROGRESSIVE).zip(sendingOrder) { data, shown -> stream.packet(data, timeMs = if (shown % 12 == 0) shown * 40 else null) }
        assertRightFrom(first = 12, stream)
    }

    @Test
    fun `a channel may stop saying when its pictures are due`() {
        for (description in listOf(INTERLACED, PROGRESSIVE)) {
            val stream = Ts(H264)
            val order = sendingOrder + sendingOrder.map { it + 60 } + sendingOrder.map { it + 120 }
            val pictures = pictures(description).let { it + it + it }
            // After the first 120, only every fourth does.
            pictures.zip(order).forEachIndexed { n, (data, shown) -> stream.packet(data, timeMs = if (n < 120 || n % 4 == 0) shown * 40 else null) }
            val wrong = read(stream).times().zip(order.map { it * 40 }).withIndex().filter { (_, both) -> both.first != both.second }
            // Those that come before it is noticed, and before the next one that says it.
            assertThat(wrong.map { it.index } - (121..123).toSet()).isEmpty()
        }
    }

    @Test
    fun `several pictures in halves in one packet are each shown when they are due`() {
        val stream = Ts(H264)
        val halves = pictures(INTERLACED, half = TOP).zip(pictures(INTERLACED, half = BOTTOM), ByteArray::plus)
        halves.chunked(3).zip(sendingOrder.chunked(3)) { data, shown -> stream.packet(data.reduce(ByteArray::plus), timeMs = shown.first() * 40) }
        assertRightFrom(first = 6, stream)
        assertThat(read(stream).halves().distinct()).containsExactly(2)
    }

    @Test
    fun `after a gap the pictures go by the next time there is`() {
        val stream = Ts(H264)
        val packets = pictures(PROGRESSIVE).chunked(3).zip(sendingOrder.chunked(3)).filterIndexed { n, _ -> n !in 7..9 }
        packets.forEachIndexed { n, (data, shown) ->
            if (n == 7) stream.lose()
            stream.packet(data.reduce(ByteArray::plus), timeMs = shown.first() * 40)
        }
        val order = packets.flatMap { it.second }
        val times = read(stream).times()
        // The last picture before the gap was cut off.
        assertThat(times).hasSize(order.size - 1)
        assertThat(times.drop(6)).isEqualTo((order.take(20) + order.drop(21)).drop(6).map { it * 40 })
    }

    @Test
    fun `few places are enough to know which picture comes when`() {
        val stream = Ts(H264)
        // Without a new count for four seconds, and only 16 places: two for each picture, so they begin again after eight.
        val order = (0 until 99).map { n -> n / 3 * 3 + listOf(3, 1, 2)[n % 3] }
        order.chunked(2).forEach { shown ->
            val data = shown.map { h264(it, WHOLE, description = FEW_PLACES, starts = it == 3, place = it * 2 % 16, placeBits = 4, basis = it % 3 == 0) }
            stream.packet(data.reduce(ByteArray::plus), timeMs = shown.first() * 40)
        }
        assertRightFrom(first = 4, stream, order)
    }

    @Test
    fun `a lost packet leaves no time behind`() {
        val stream = Ts(H264)
        stream.packet(h264(0, half = TOP), timeMs = 0)
        stream.packet(h264(0, half = BOTTOM), timeMs = null)
        stream.lose()
        stream.packet(h264(1, half = BOTTOM), timeMs = null)
        stream.packet(h264(2, half = TOP), timeMs = 80)
        stream.packet(h264(2, half = BOTTOM), timeMs = null)
        // The one before the gap was cut off, and nobody knows when the one after it was due.
        assertThat(read(stream).times()).containsExactly(0, 80).inOrder()
        assertThat(read(stream).halves()).containsExactly(1, 2).inOrder()
    }

    @Test
    fun `halves of different pictures are never put together`() {
        val stream = Ts(H264)
        stream.packet(h264(0, half = TOP), timeMs = 0)
        stream.packet(h264(0, half = BOTTOM), timeMs = 20)
        stream.lose()
        // The first half of the next one is lost, and the two after it have the same number.
        stream.packet(h264(1, half = BOTTOM), timeMs = 60)
        stream.packet(h264(1, half = TOP), timeMs = 80)
        stream.packet(h264(1, half = BOTTOM), timeMs = 100)
        for (n in 3 until 6) {
            stream.packet(h264(n, half = TOP), timeMs = n * 40)
            stream.packet(h264(n, half = BOTTOM), timeMs = n * 40 + 20)
        }
        assertThat(read(stream).times()).containsExactly(0, 60, 80, 100, 120, 160, 200).inOrder()
        assertThat(read(stream).halves()).containsExactly(1, 1, 1, 1, 2, 2, 2).inOrder()
    }

    @Test
    fun `captions in a second half are not lost`() {
        val stream = Ts(H264, captions = true)
        for (n in 0 until 5) {
            stream.packet(h264(n, half = TOP, captions = true), timeMs = n * 40)
            stream.packet(h264(n, half = BOTTOM, captions = true), timeMs = null)
        }
        val captions = read(stream).tracks.single { it.type == C.TRACK_TYPE_TEXT }
        assertThat(captions.samples.map { Math.round(it.timeUs / 1000.0).toInt() }).isEqualTo((0 until 5).flatMap { listOf(it * 40, it * 40) })
        assertThat(read(stream).times()).containsExactly(0, 40, 80, 120, 160).inOrder()
        // Media3 on its own can't play such a channel at all.
        assertThat(runCatching { read(stream, usual) }.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
    }

    // ---- MPEG-2 ------------------------------------------------------------------------------

    @Test
    fun `MPEG-2 - both halves arrive as one picture`() {
        val stream = Ts(MPEG2)
        for (n in 0 until 5) stream.packet(mpeg2(n, TOP) + mpeg2(n, BOTTOM), timeMs = n * 40)
        assertThat(read(stream).times()).containsExactly(0, 40, 80, 120, 160).inOrder()
        assertNothingLost(stream)
        // Media3 on its own gives the second half the time of the next picture.
        assertThat(read(stream, usual).times().take(4)).containsExactly(0, 40, 40, 80).inOrder()
    }

    @Test
    fun `MPEG-2 - halves and whole pictures take turns without a jump`() {
        val stream = Ts(MPEG2)
        for (n in 0 until 9) stream.packet(if (n % 3 == 0) mpeg2(n, WHOLE) else mpeg2(n, BOTTOM) + mpeg2(n, TOP), timeMs = n * 40)
        assertThat(read(stream).times()).isEqualTo((0 until 9).map { it * 40 })
        assertNothingLost(stream)
    }

    @Test
    fun `MPEG-2 - halves in packets of their own are one picture too`() {
        val stream = Ts(MPEG2)
        for (n in 0 until 5) {
            stream.packet(mpeg2(n, TOP), timeMs = n * 40)
            stream.packet(mpeg2(n, BOTTOM), timeMs = if (n % 2 == 0) null else n * 40 + 20)
        }
        assertThat(read(stream).times()).containsExactly(0, 40, 80, 120, 160).inOrder()
        assertNothingLost(stream)
    }

    @Test
    fun `MPEG-2 - a missing half does not bring the pairs out of step`() {
        for (gap in listOf(false, true)) {
            val stream = Ts(MPEG2)
            stream.packet(mpeg2(0, TOP) + mpeg2(0, BOTTOM), timeMs = 0)
            if (gap) stream.lose()
            stream.packet(mpeg2(1, BOTTOM), timeMs = 50)
            for (n in 2 until 5) stream.packet(mpeg2(n, TOP) + mpeg2(n, BOTTOM), timeMs = n * 40)
            assertWithMessage("with a gap: $gap").that(read(stream).times()).containsExactly(0, 50, 80, 120, 160).inOrder()
            assertWithMessage("with a gap: $gap").that(read(stream).halves().drop(1)).containsExactly(1, 2, 2, 2).inOrder()
        }
    }

    @Test
    fun `MPEG-2 - several pictures in one packet, or without a time, are shown when they are due`() {
        // In groups of 12 that begin with two pictures made from the group before as well: 2, 0, 1, 5, 3, 4 and so on.
        val order = (0 until 60).map { n -> n / 3 * 3 + listOf(2, 0, 1)[n % 3] }
        val pictures = order.map { mpeg2(it % 12, WHOLE, starts = it == 2, group = it % 12 == 2) }
        for (together in 2..5) {
            val stream = Ts(MPEG2)
            pictures.chunked(together).zip(order.chunked(together)) { data, shown -> stream.packet(data.reduce(ByteArray::plus), timeMs = shown.first() * 40) }
            assertRightFrom(first = 2 * together, stream, order)
        }
        val stream = Ts(MPEG2)
        pictures.zip(order) { data, shown -> stream.packet(data, timeMs = if (shown % 3 == 2) shown * 40 else null) }
        assertRightFrom(first = 4, stream, order)
    }

    @Test
    fun `MPEG-2 - whole pictures are left alone`() {
        val stream = Ts(MPEG2)
        // One without a time is taken to follow the one before, as ever.
        for (n in 0 until 8) stream.packet(mpeg2(n, WHOLE), timeMs = if (n == 5) null else n * 40)
        assertSameAsUsual(stream)
        assertThat(read(stream).times()).isEqualTo((0 until 8).map { it * 40 })
    }

    // ---- Both --------------------------------------------------------------------------------

    @Test
    fun `captions stay what they are`() {
        for (kind in listOf(H264, MPEG2)) {
            val stream = Ts(kind, captions = true)
            for (n in 0 until 5) stream.packet(if (kind == H264) h264(n, WHOLE, captions = true) else mpeg2(n, WHOLE, captions = true), timeMs = n * 40)
            assertSameAsUsual(stream)
            assertThat(read(stream).tracks.single { it.type == C.TRACK_TYPE_TEXT }.samples).isNotEmpty()
        }
    }

    @Test
    fun `a recording that was cut off ends with a whole picture`() {
        for (kind in listOf(H264, MPEG2)) {
            val stream = Ts(kind)
            for (n in 0 until 4) {
                stream.packet(if (kind == H264) h264(n, TOP) else mpeg2(n, TOP), timeMs = n * 40)
                if (n < 3) stream.packet(if (kind == H264) h264(n, BOTTOM) else mpeg2(n, BOTTOM), timeMs = null)
            }
            assertWithMessage("$kind").that(read(stream).times()).containsExactly(0, 40, 80).inOrder()
            assertWithMessage("$kind").that(read(stream).halves()).containsExactly(2, 2, 2).inOrder()
        }
    }

    @Test
    fun `whoever goes elsewhere in a recording takes no half along`() {
        for (kind in listOf(H264, MPEG2)) {
            val stream = Ts(kind)
            for (n in 0 until 4) {
                stream.packet(if (kind == H264) h264(n, TOP) else mpeg2(n, TOP), timeMs = n * 40)
                stream.packet(if (kind == H264) h264(n, BOTTOM) else mpeg2(n, BOTTOM), timeMs = null)
            }
            val fresh = read(stream).video.samples.map { it.timeUs to it.data.size }
            for (reads in 1..stream.bytes().size / 188) {
                val tracks = sortedMapOf<Int, Track>()
                val extractor = ours.ts()
                extractor.init(into(tracks))
                val before = input(stream.bytes())
                repeat(reads) { extractor.read(before, PositionHolder()) }
                val had = tracks.values.sumOf { it.samples.size }
                extractor.seek(0, 0)
                val again = input(stream.bytes())
                while (extractor.read(again, PositionHolder()) == Extractor.RESULT_CONTINUE) Unit
                assertWithMessage("$kind after $reads").that(tracks.values.single().samples.drop(had).map { it.timeUs to it.data.size }).isEqualTo(fresh)
            }
        }
    }

    // ---- Its place in the player -------------------------------------------------------------

    @Test
    fun `it takes the place of Media3's own`() {
        for (address in listOf("http://127.0.0.1/live/1.ts", "http://127.0.0.1/stream/channel", "http://127.0.0.1/film.mkv")) {
            val uri = Uri.parse(address)
            val kinds = { factory: ExtractorsFactory -> factory.createExtractors(uri, emptyMap()).map { it.underlyingImplementation.javaClass } }
            assertWithMessage(address).that(kinds(ours)).isEqualTo(kinds(usual))
        }
        val stream = Ts(MPEG2).apply { repeat(9) { packet(mpeg2(it, WHOLE), it * 40) } }
        assertThat(ours.ts().sniff(input(stream.bytes()))).isTrue()
    }

    // ---- What reads it -----------------------------------------------------------------------

    private val ours get() = InterlacedExtractors(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)
    private val usual get() = DefaultExtractorsFactory().setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)

    private fun ExtractorsFactory.ts() = createExtractors(Uri.parse("http://127.0.0.1/1.ts"), emptyMap()).single { it.underlyingImplementation is TsExtractor }

    private class Sample(val timeUs: Long, val flags: Int, val data: ByteArray)

    private class Track(val type: Int) : TrackOutput {
        val samples = mutableListOf<Sample>()
        val formats = mutableListOf<Format>()
        private val data = ByteArrayOutputStream()
        val received get() = data.size()

        override fun format(format: Format) {
            formats += format
        }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = error("not how TS is read")

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val bytes = ByteArray(length)
            data.readBytes(bytes, 0, length)
            this.data.write(bytes)
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            val end = data.size() - offset
            samples += Sample(timeUs, flags, data.toByteArray().copyOfRange(end - size, end))
        }
    }

    private class Result(val tracks: List<Track>) {
        val video get() = tracks.single { it.type == C.TRACK_TYPE_VIDEO }

        /** In milliseconds from the start. */
        fun times() = video.samples.map { Math.round(it.timeUs / 1000.0).toInt() }

        /** How many pieces each picture was handed over with. */
        fun halves() = video.samples.map { sample ->
            val h264 = video.formats.first().sampleMimeType == MimeTypes.VIDEO_H264
            // Every slice, or every picture's header.
            (0..sample.data.size - 4).count { i ->
                sample.data[i].toInt() == 0 && sample.data[i + 1].toInt() == 0 && sample.data[i + 2].toInt() == 1 && sample.data[i + 3].toInt() in if (h264) listOf(0x41, 0x65) else listOf(0)
            }
        }
    }

    private fun input(bytes: ByteArray): DefaultExtractorInput {
        val data = ByteArrayInputStream(bytes)
        val reader = DataReader { buffer, offset, length -> data.read(buffer, offset, length).let { if (it < 0) C.RESULT_END_OF_INPUT else it } }
        return DefaultExtractorInput(reader, 0, C.LENGTH_UNSET.toLong())
    }

    private fun read(stream: Ts, factory: ExtractorsFactory = ours): Result {
        val tracks = sortedMapOf<Int, Track>()
        val extractor = factory.ts()
        extractor.init(into(tracks))
        val input = input(stream.bytes())
        while (extractor.read(input, PositionHolder()) == Extractor.RESULT_CONTINUE) Unit
        return Result(tracks.values.toList())
    }

    private fun into(tracks: MutableMap<Int, Track>) = object : ExtractorOutput {
        override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) { Track(type) }
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) = Unit
    }

    private fun assertNothingLost(stream: Ts) {
        val video = read(stream).video
        assertThat(video.samples.sumOf { it.data.size }).isEqualTo(video.received)
    }

    private fun assertSameAsUsual(stream: Ts) {
        val (mine, theirs) = read(stream).tracks to read(stream, usual).tracks
        assertThat(mine.map { it.type }).isEqualTo(theirs.map { it.type })
        for ((a, b) in mine.zip(theirs)) {
            assertThat(a.formats).isEqualTo(b.formats)
            assertThat(a.samples.map { it.timeUs to it.flags }).isEqualTo(b.samples.map { it.timeUs to it.flags })
            for ((one, other) in a.samples.zip(b.samples)) assertThat(one.data).isEqualTo(other.data)
        }
    }

    // ---- A channel, only as real as its reader needs it --------------------------------------

    private fun hex(text: String) = text.filterNot { it == ' ' }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** [bits] as bytes, with ones to fill the last. */
    private fun bits(bits: String) = bits.padEnd((bits.length + 7) / 8 * 8, '1').chunked(8).map { it.toInt(2).toByte() }.toByteArray()

    private fun number(value: Int, length: Int) = value.toString(2).padStart(length, '0')

    private fun h264(
        n: Int, half: Int, bytes: Int = 300, description: String = INTERLACED, captions: Boolean = false, starts: Boolean = n == 0 && half != BOTTOM,
        place: Int = 0, placeBits: Int = 8, key: Boolean = false, basis: Boolean = true,
    ): ByteArray {
        val start = hex("00000001")
        var out = start + hex("09f0")
        if (starts) out += start + hex(description) + start + hex(H264_REST)
        if (captions) out += start + hex("06 04 0e b5 0031 47413934 03 c1 ff fc 9420 ff 80")
        // The first row, only pictures of their own, the description to use, the number, and which half.
        var slice = "1" + "0001000" + "1" + number(n, 8)
        if (description == INTERLACED) slice += if (half == WHOLE) "0" else "1" + (if (half == BOTTOM) "1" else "0")
        if (key) slice += "1"
        slice += number(place, placeBits)
        out += start + hex(if (key) "65" else if (basis) "41" else "01") + bits(slice) + ByteArray(bytes) { 0x55 }
        return out
    }

    private fun mpeg2(
        n: Int, part: Int, captions: Boolean = false, starts: Boolean = n == 0 && (part == WHOLE || part == TOP), group: Boolean = starts,
    ): ByteArray {
        var out = ByteArray(0)
        // 320 x 192, 25 pictures a second.
        if (starts) out += hex("000001b3 1400c0 33 ffffe0a0 000001b5 148200010000")
        if (group) out += hex("000001b8 00080040")
        out += hex("00000100") + bits(number(n, 10) + "001" + "1".repeat(16) + "0")
        out += hex("000001b5") + bits("1000" + "1".repeat(16) + "00" + number(part, 2) + "0".repeat(12))
        if (captions) out += hex("000001b2 47413934 03 c1 ff fc 9420 ff")
        for (row in 1..3) out += hex("000001") + byteArrayOf(row.toByte()) + ByteArray(90) { 0x55 }
        return out
    }

    private class Ts(kind: Int, captions: Boolean = false) {
        private val out = ByteArrayOutputStream()
        private var count = 0

        init {
            table(0, byteArrayOf(0, 0xB0.toByte(), 13, 0, 1, 0xC1.toByte(), 0, 0, 0, 1, 0xF0.toByte(), 0))
            // What the channel is made of: one video, which may announce English captions.
            val extra = if (captions) byteArrayOf(0x86.toByte(), 7, 0xC1.toByte(), 'e'.code.toByte(), 'n'.code.toByte(), 'g'.code.toByte(), 0x7E, 0x3F, -1) else ByteArray(0)
            val head = byteArrayOf(2, 0xB0.toByte(), (18 + extra.size).toByte(), 0, 1, 0xC1.toByte(), 0, 0, 0xE1.toByte(), 0, 0xF0.toByte(), 0)
            table(0x1000, head + byteArrayOf(kind.toByte(), 0xE1.toByte(), 0, 0xF0.toByte(), extra.size.toByte()) + extra)
        }

        fun bytes(): ByteArray = out.toByteArray()

        /** Three packets go missing on the way. */
        fun lose() {
            count += 3
        }

        fun packet(data: ByteArray, timeMs: Int?, saysLength: Boolean = false) {
            val time = timeMs?.let { ms ->
                val t = 900_000L + ms * 90L
                byteArrayOf(
                    (0x21 or (t shr 29).toInt().and(0xE)).toByte(), (t shr 22).toByte(), ((t shr 14).toInt() or 1).toByte(),
                    (t shr 7).toByte(), ((t shl 1).toInt() or 1).toByte(),
                )
            } ?: ByteArray(0)
            val length = if (saysLength) 3 + time.size + data.size else 0
            val head = byteArrayOf(
                0, 0, 1, 0xE0.toByte(), (length shr 8).toByte(), length.toByte(), 0x84.toByte(), if (time.isEmpty()) 0 else 0x80.toByte(), time.size.toByte(),
            )
            write(0x100, head + time + data)
        }

        private fun table(pid: Int, body: ByteArray) {
            val sum = body.fold(-1) { all, byte -> (0 until 8).fold(all xor (byte.toInt() shl 24)) { it, _ -> (it shl 1) xor (if (it < 0) 0x04C11DB7 else 0) } }
            val data = byteArrayOf(0) + body + ByteArray(4) { (sum ushr (24 - 8 * it)).toByte() }
            write(pid, data + ByteArray(184 - data.size) { -1 }, counted = false)
        }

        private fun write(pid: Int, data: ByteArray, counted: Boolean = true) {
            for (at in data.indices step 184) {
                val piece = data.copyOfRange(at, minOf(at + 184, data.size))
                val fill = 184 - piece.size
                out.write(byteArrayOf(0x47, ((if (at == 0) 0x40 else 0) or (pid shr 8)).toByte(), pid.toByte(), ((if (fill > 0) 0x30 else 0x10) or (count and 15)).toByte()))
                if (fill > 0) out.write(ByteArray(fill) { if (it == 0) (fill - 1).toByte() else if (it == 1) 0 else -1 })
                out.write(piece)
                if (counted) count++
            }
        }
    }

    private companion object {
        const val H264 = 0x1B
        const val MPEG2 = 0x02

        const val TOP = 1
        const val BOTTOM = 2
        const val WHOLE = 3

        /** 320 x 192, in two halves or not. */
        const val INTERLACED = "674d001e96540a1890"
        const val PROGRESSIVE = "674d001e96540a0cc8"
        const val H264_REST = "68ce3c80"

        /** Like PROGRESSIVE, but its places take only four bits. */
        const val FEW_PLACES = "674d001e9740a0cc80"
    }
}
