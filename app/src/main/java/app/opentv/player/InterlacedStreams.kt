/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import androidx.media3.container.ParsableNalUnitBitArray
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.PesReader
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader

/**
 * Reads live TS the way broadcasters send it, HD channels above all: interlaced, with many a picture cut into two
 * halves (fields) that are sent one after the other. Often only the first half says when it is due.
 *
 * Media3 takes each half for a picture of its own:
 *
 * - H.264: a half without a time is thrown away, so half of every picture never reaches the decoder
 *   (https://github.com/androidx/media/issues/3515). If there are captions in it, the channel fails altogether.
 * - MPEG-2: the second half is given the time of the next picture. Decoders that go by it then show the picture one
 *   too late, and on a channel that sends some pictures in halves and some whole, as American ones do, the picture
 *   jumps back and forth.
 * - Android wants one picture at a time, and no two with the same time. Some decoders get stuck on halves.
 *
 * It all looks like a stutter that no other decoder and no larger buffer can cure (#156). Here both halves are handed
 * over as the one picture they are, with the time of the first. Whole pictures go through as they are.
 */
@OptIn(UnstableApi::class)
internal class InterlacedExtractors(private val tsFlags: Int) : ExtractorsFactory {

    private val usual = DefaultExtractorsFactory().setTsExtractorFlags(tsFlags)
    private var subtitleParsers: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var subtitlesParsedHere = true

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        usual.setSubtitleParserFactory(subtitleParserFactory)
        subtitleParsers = subtitleParserFactory
        return this
    }

    @Deprecated("As in Media3, which still calls it")
    @Suppress("DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        usual.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        subtitlesParsedHere = textTrackTranscodingEnabled
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): ExtractorsFactory {
        usual.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies)
        return this
    }

    override fun createExtractors(): Array<Extractor> = withOurs(usual.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        withOurs(usual.createExtractors(uri, responseHeaders))

    private fun withOurs(extractors: Array<Extractor>): Array<Extractor> =
        Array(extractors.size) { if (extractors[it] is TsExtractor) tsExtractor() else extractors[it] }

    /** The one Media3 builds, but for the readers. */
    private fun tsExtractor(): Extractor {
        val readers = InterlacedReaders(tsFlags)
        val extractor = TsExtractor(
            TsExtractor.MODE_SINGLE_PMT,
            if (subtitlesParsedHere) 0 else TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
            subtitleParsers,
            TimestampAdjuster(0),
            readers,
            TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
        )
        return InterlacedExtractor(extractor, readers)
    }
}

/** Tells the readers what only the extractor knows: that the viewer went elsewhere, or that the file has ended. */
@OptIn(UnstableApi::class)
private class InterlacedExtractor(private val extractor: Extractor, private val readers: InterlacedReaders) : Extractor by extractor {

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val result = extractor.read(input, seekPosition)
        if (result == Extractor.RESULT_END_OF_INPUT) readers.finish()
        return result
    }

    override fun seek(position: Long, timeUs: Long) {
        readers.forget()
        extractor.seek(position, timeUs)
    }

    // Kotlin doesn't pass on what has a default in Java.
    override fun getSniffFailureDetails(): List<SniffFailure> = extractor.sniffFailureDetails

    override fun getUnderlyingImplementation(): Extractor = extractor.underlyingImplementation
}

/** Media3's readers for what a TS can carry, with the two kinds of video that come in halves put right. */
@OptIn(UnstableApi::class)
private class InterlacedReaders(tsFlags: Int) : TsPayloadReader.Factory {

    private val usual = DefaultTsPayloadReaderFactory(tsFlags)
    private val ours = mutableListOf<InterlacedReader>()

    fun forget() = ours.forEach { it.forget() }

    fun finish() = ours.forEach { it.finish() }

    override fun createInitialPayloadReaders() = usual.createInitialPayloadReaders()

    override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? {
        val reader = usual.createPayloadReader(streamType, esInfo) ?: return null
        return when (streamType) {
            TsExtractor.TS_STREAM_TYPE_H264 -> InterlacedH264Reader(reader, H264Finder()).also { ours += it }
            TsExtractor.TS_STREAM_TYPE_H262, TsExtractor.TS_STREAM_TYPE_DC2_H262 -> InterlacedReader(reader, Mpeg2Finder()).also { ours += it }
            else -> reader
        }
    }
}

/** One of Media3's readers, whose pictures go through [WholePictures]. */
@OptIn(UnstableApi::class)
private open class InterlacedReader(private val reader: TsPayloadReader, private val finder: PieceFinder) : TsPayloadReader {

    private var pictures: WholePictures? = null

    override fun init(timestampAdjuster: TimestampAdjuster, extractorOutput: ExtractorOutput, idGenerator: TsPayloadReader.TrackIdGenerator) {
        val output = object : ExtractorOutput by extractorOutput {
            // The others, such as captions, are left alone.
            override fun track(id: Int, type: Int): TrackOutput = extractorOutput.track(id, type).let { track ->
                if (type == C.TRACK_TYPE_VIDEO) WholePictures(track, finder).also { pictures = it } else track
            }
        }
        reader.init(timestampAdjuster, output, idGenerator)
    }

    override fun consume(data: ParsableByteArray, flags: Int) = reader.consume(data, flags)

    /** Something is missing in the stream here. After [forget] it is only the viewer who went elsewhere. */
    override fun seek() {
        pictures?.interrupted()
        reader.seek()
    }

    fun forget() {
        pictures?.forget()
    }

    fun finish() {
        // Media3 has its own readers hand over the last picture, and doesn't know this one.
        if (reader is PesReader && reader.canConsumeSynthesizedEmptyPusi(false)) {
            reader.consume(ParsableByteArray(), TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR)
        }
        // A half that is left over now is where a recording was cut off. Shown, it would be a torn last picture.
        pictures?.forget()
    }
}

/**
 * On an interlaced H.264 channel, a packet that doesn't say when it is due gets the time of the packet before.
 * On all others it stays without, and Media3 deals with it as ever.
 */
@OptIn(UnstableApi::class)
private class InterlacedH264Reader(reader: TsPayloadReader, private val finder: H264Finder) : InterlacedReader(reader, finder) {

    private val time = ByteArray(TIME_BYTES)
    private var timeKnown = false

    override fun seek() {
        timeKnown = false
        super.seek()
    }

    override fun consume(data: ParsableByteArray, flags: Int) {
        val starts = flags and TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR != 0
        super.consume(if (starts) withTime(data) else data, flags)
    }

    /**
     * [data] is the start of a packet: 00 00 01, the stream, the length (2 bytes), what the header has (2 bytes), the
     * length of the rest of the header, and the time first in that rest.
     */
    private fun withTime(data: ParsableByteArray): ParsableByteArray {
        val bytes = data.data
        val at = data.position
        val size = data.bytesLeft()
        if (size < HEADER_BYTES || bytes[at].toInt() != 0 || bytes[at + 1].toInt() != 0 || bytes[at + 2].toInt() != 1) return data

        if (bytes[at + 7].toInt() and HAS_TIME != 0) {
            timeKnown = size >= HEADER_BYTES + TIME_BYTES
            if (timeKnown) bytes.copyInto(time, 0, at + HEADER_BYTES, at + HEADER_BYTES + TIME_BYTES)
            return data
        }
        if (!finder.interlaced || !timeKnown) return data

        val timed = ByteArray(size + TIME_BYTES)
        bytes.copyInto(timed, 0, at, at + HEADER_BYTES)
        time.copyInto(timed, HEADER_BYTES)
        bytes.copyInto(timed, HEADER_BYTES + TIME_BYTES, at + HEADER_BYTES, at + size)
        timed[7] = (timed[7].toInt() or HAS_TIME).toByte()
        timed[8] = (timed[8] + TIME_BYTES).toByte()
        // The four bits before a time tell whether a sending time follows it. None does here.
        timed[HEADER_BYTES] = (time[0].toInt() and 0x0F or 0x20).toByte()
        val length = (timed[4].toInt() and 0xFF shl 8) or (timed[5].toInt() and 0xFF)
        if (length != 0) {
            // Zero means "until the next one starts", for a packet that is now too long to say.
            val longer = (length + TIME_BYTES).let { if (it > 0xFFFF) 0 else it }
            timed[4] = (longer shr 8).toByte()
            timed[5] = longer.toByte()
        }
        return ParsableByteArray(timed)
    }

    private companion object {
        const val HEADER_BYTES = 9
        const val TIME_BYTES = 5
        const val HAS_TIME = 0x80
    }
}

/** A picture, or one half of it: where it stands in the stream, and what the stream says of it. */
private class Piece(
    val at: Long,
    val part: Int,
    /** Both halves of a picture have the same. */
    val number: Int,
    /** Comes with the description of the channel, as only a first half does. */
    val described: Boolean,
) {
    val isHalf get() = part != WHOLE

    fun completes(first: Piece) = isHalf && first.isHalf && part != first.part && number == first.number

    companion object {
        const val TOP = 1
        const val BOTTOM = 2
        const val WHOLE = 3
    }
}

/** Keeps a first half back until the second is there, and hands over both as one. */
@OptIn(UnstableApi::class)
private class WholePictures(output: TrackOutput, private val finder: PieceFinder) : ForwardingTrackOutput(output) {

    private class Half(val timeUs: Long, val flags: Int, val start: Long, val end: Long, val piece: Piece)

    private var written = 0L
    private var first: Half? = null
    private var last: Piece? = null

    /** Whether it is known which halves are the first ones: pictures that follow each other can have one number. */
    private var inStep = false

    override fun sampleData(data: ParsableByteArray, length: Int) = sampleData(data, length, TrackOutput.SAMPLE_DATA_PART_MAIN)

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        finder.look(data.data, data.position, data.position + length, written)
        written += length
        super.sampleData(data, length, sampleDataPart)
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        val end = written - offset
        val start = end - size
        val leftOut = finder.before(start)
        val piece = finder.before(end).singleOrNull()

        first?.let { waiting ->
            first = null
            if (start == waiting.end && piece?.completes(waiting.piece) == true) {
                last = piece
                handOver(waiting, end)
                return
            }
            handOver(waiting, waiting.end)
        }

        leftOut.forEach(::follow)
        if (piece != null) {
            follow(piece)
            if (piece.isHalf && inStep) {
                first = Half(timeUs, flags, start, end, piece)
                return
            }
        }
        super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
    }

    private fun follow(piece: Piece) {
        if (piece.described || !piece.isHalf || last?.let { it.number != piece.number } == true) inStep = true
        last = piece
    }

    /** [half], and what follows it up to [end]. */
    private fun handOver(half: Half, end: Long) =
        super.sampleMetadata(half.timeUs, half.flags, (end - half.start).toInt(), (written - end).toInt(), null)

    /** No second half will come. */
    fun interrupted() {
        first?.let { handOver(it, it.end) }
        forget()
    }

    fun forget() {
        first = null
        last = null
        inStep = false
        finder.forget()
    }
}

/** Reads along, and finds where each picture or half begins. */
private abstract class PieceFinder {

    private val found = ArrayDeque<Piece>()

    /** [bytes] from [from] until [to] are next in the stream, where they stand at [at]. */
    abstract fun look(bytes: ByteArray, from: Int, to: Int, at: Long)

    open fun forget() = found.clear()

    protected fun found(piece: Piece) = found.addLast(piece)

    /** Those that begin before [position]. None is given twice. */
    fun before(position: Long): List<Piece> {
        if (found.isEmpty() || found.first().at >= position) return emptyList()
        return buildList { while (found.isNotEmpty() && found.first().at < position) add(found.removeFirst()) }
    }
}

/**
 * H.264 says at the start of a picture's first slice which half of which picture it is. How to read that is in the
 * channel's description.
 */
@OptIn(UnstableApi::class)
private class H264Finder : PieceFinder() {

    private var description: NalUnitUtil.SpsData? = null
    private var described = false

    val interlaced get() = description?.frameMbsOnlyFlag == false

    /** What has come so far of the unit that is being read, and how much of it is wanted. */
    private val unit = ByteArray(DESCRIPTION_BYTES)
    private var size = 0
    private var wanted = 0
    private var unitAt = 0L
    private var zeros = 0

    override fun look(bytes: ByteArray, from: Int, to: Int, at: Long) {
        // Most channels aren't interlaced, and need no more of this.
        if (description?.frameMbsOnlyFlag == true) return
        for (i in from until to) {
            val byte = bytes[i].toInt()
            if (byte == 1 && zeros >= 2) {
                read()
                wanted = 1
                unitAt = at + (i - from)
                zeros = 0
                continue
            }
            zeros = if (byte == 0) zeros + 1 else 0
            if (size >= wanted) continue
            unit[size++] = bytes[i]
            if (size == 1) wanted = bytesOf(byte and KIND)
            if (size == wanted) read()
        }
    }

    override fun forget() {
        super.forget()
        size = 0
        wanted = 0
        zeros = 0
        described = false
    }

    private fun bytesOf(kind: Int) = when (kind) {
        SLICE, KEY_SLICE -> SLICE_BYTES
        DESCRIPTION -> DESCRIPTION_BYTES
        else -> 0
    }

    private fun read() {
        val kind = unit[0].toInt() and KIND
        // One that is cut off or makes no sense says nothing, and the picture then goes through as it is.
        if (size > 1) runCatching { if (kind == DESCRIPTION) readDescription() else readSlice() }
        size = 0
        wanted = 0
    }

    private fun readDescription() {
        description = NalUnitUtil.parseSpsNalUnit(unit, 0, size)
        described = true
    }

    private fun readSlice() {
        val channel = description?.takeIf { interlaced } ?: return
        val bits = ParsableNalUnitBitArray(unit, 1, size)
        if (bits.readUnsignedExpGolombCodedInt() != 0) return // Not the first of its picture.
        bits.readUnsignedExpGolombCodedInt() // Its type.
        bits.readUnsignedExpGolombCodedInt() // Which description it goes by.
        if (channel.separateColorPlaneFlag) bits.skipBits(2)
        val number = bits.readBits(channel.frameNumLength)
        val part = if (!bits.readBit()) Piece.WHOLE else if (bits.readBit()) Piece.BOTTOM else Piece.TOP
        found(Piece(unitAt, part, number, described))
        described = false
    }

    private companion object {
        const val KIND = 0x1F
        const val SLICE = 1
        const val KEY_SLICE = 5
        const val DESCRIPTION = 7

        /** As much as it can take up to the part that says which half it is. */
        const val SLICE_BYTES = 10
        const val DESCRIPTION_BYTES = 512
    }
}

/** MPEG-2 says it in a picture's header and in the extension to that. */
private class Mpeg2Finder : PieceFinder() {

    /** The last eight bytes, to find things in that reach from one packet into the next. */
    private var window = -1L
    private var number = 0
    private var described = false

    override fun look(bytes: ByteArray, from: Int, to: Int, at: Long) {
        for (i in from until to) {
            window = (window shl 8) or (bytes[i].toLong() and 0xFF)
            if (window and CODE_MASK == SEQUENCE || window and CODE_MASK == GROUP) {
                described = true
            } else if (window and PICTURE_MASK == PICTURE) {
                number = (window ushr 6).toInt() and 0x3FF
            } else if (window and STRUCTURE_MASK == STRUCTURE) {
                val part = (window and 3).toInt()
                if (part != 0) found(Piece(at + (i - from), part, number, described))
                described = false
            }
        }
    }

    override fun forget() {
        super.forget()
        window = -1L
        described = false
    }

    private companion object {
        const val CODE_MASK = 0xFFFF_FFFFL
        const val SEQUENCE = 0x0000_01B3L
        const val GROUP = 0x0000_01B8L

        /** 00 00 01 00 starts a picture; its number is in the next ten bits. */
        const val PICTURE_MASK = 0xFFFF_FFFF_0000L
        const val PICTURE = 0x0000_0100_0000L

        /** 00 00 01 B5 8 starts the extension; the last two bits here are as in [Piece.part]. */
        const val STRUCTURE_MASK = 0xFF_FFFF_FFF0_0000L
        const val STRUCTURE = 0x00_0001_B580_0000L
    }
}
