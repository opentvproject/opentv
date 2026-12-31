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
import kotlin.math.abs
import kotlin.math.roundToLong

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
 *
 * Some channels, interlaced or not, also leave it to the player when a picture is due: they put several into one packet,
 * or give a time to every third only. Those that don't say it get theirs from [PictureClock].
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

    override fun consume(data: ParsableByteArray, flags: Int) {
        if (flags and TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR == 0) return reader.consume(data, flags)
        val header = PacketHeader(data)
        pictures?.packet(hasTime = !header.complete || header.hasTime)
        reader.consume(if (header.complete) withTime(header) else data, flags)
    }

    /** The start of a packet, the way [reader] can use it. */
    protected open fun withTime(header: PacketHeader): ParsableByteArray = header.data

    /** Something is missing in the stream here. After [forget] it is only the viewer who went elsewhere. */
    override fun seek() {
        pictures?.interrupted()
        reader.seek()
    }

    fun forget() {
        pictures?.forget()
    }

    fun finish() {
        finder.finish()
        // Media3 has its own readers hand over the last picture, and doesn't know this one.
        if (reader is PesReader && reader.canConsumeSynthesizedEmptyPusi(false)) {
            reader.consume(ParsableByteArray(), TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR)
        }
        // A half that is left over now is where a recording was cut off. Shown, it would be a torn last picture.
        pictures?.forget()
    }
}

/**
 * [data] is the start of a packet: 00 00 01, the stream, the length (2 bytes), what the header has (2 bytes), the
 * length of the rest of the header, and the time first in that rest.
 */
@OptIn(UnstableApi::class)
private class PacketHeader(val data: ParsableByteArray) {
    val bytes: ByteArray = data.data
    val at = data.position
    val size = data.bytesLeft()
    val complete = size >= BYTES && bytes[at].toInt() == 0 && bytes[at + 1].toInt() == 0 && bytes[at + 2].toInt() == 1
    val hasTime get() = bytes[at + 7].toInt() and HAS_TIME != 0

    companion object {
        const val BYTES = 9
        const val TIME_BYTES = 5
        const val HAS_TIME = 0x80
    }
}

/**
 * A packet of H.264 that doesn't say when it is due gets the time of the packet before, or Media3 would throw away what
 * begins in it. [WholePictures] knows that the time is only borrowed.
 */
@OptIn(UnstableApi::class)
private class InterlacedH264Reader(reader: TsPayloadReader, finder: H264Finder) : InterlacedReader(reader, finder) {

    private val time = ByteArray(PacketHeader.TIME_BYTES)
    private var timeKnown = false

    override fun seek() {
        timeKnown = false
        super.seek()
    }

    override fun withTime(header: PacketHeader): ParsableByteArray {
        val bytes = header.bytes
        val at = header.at
        val size = header.size
        val rest = at + PacketHeader.BYTES
        if (header.hasTime) {
            timeKnown = size >= PacketHeader.BYTES + time.size
            if (timeKnown) bytes.copyInto(time, 0, rest, rest + time.size)
            return header.data
        }
        if (!timeKnown) return header.data

        val timed = ByteArray(size + time.size)
        bytes.copyInto(timed, 0, at, rest)
        time.copyInto(timed, PacketHeader.BYTES)
        bytes.copyInto(timed, PacketHeader.BYTES + time.size, rest, at + size)
        timed[7] = (timed[7].toInt() or PacketHeader.HAS_TIME).toByte()
        timed[8] = (timed[8] + time.size).toByte()
        // The four bits before a time tell whether a sending time follows it. None does here.
        timed[PacketHeader.BYTES] = (time[0].toInt() and 0x0F or 0x20).toByte()
        val length = (timed[4].toInt() and 0xFF shl 8) or (timed[5].toInt() and 0xFF)
        if (length != 0) {
            // Zero means "until the next one starts", for a packet that is now too long to say.
            val longer = (length + time.size).let { if (it > 0xFFFF) 0 else it }
            timed[4] = (longer shr 8).toByte()
            timed[5] = longer.toByte()
        }
        return ParsableByteArray(timed)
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
    /** Where it stands in the order in which the pictures are to be shown, or null if that can't be read. */
    val place: Int?,
    /** So many places there are. After the last one they begin again at zero. */
    val places: Int,
    /** From this one on the places are counted anew. */
    val countsAnew: Boolean,
    /** Others are made from it. A place is never more than half of all [places] away from the last such picture. */
    val isBasis: Boolean,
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

    /** Where a packet begins in the stream, and whether it has a time that no picture has taken yet. */
    private class Packet(val at: Long, var hasTime: Boolean)

    private val clock = PictureClock()
    private val packets = ArrayDeque<Packet>()
    private var written = 0L
    private var first: Half? = null
    private var last: Piece? = null

    /** Whether it is known which halves are the first ones: pictures that follow each other can have one number. */
    private var inStep = false

    /** The next packet begins here. */
    fun packet(hasTime: Boolean) {
        if (packets.size == MOST_PACKETS) packets.removeFirst()
        packets.addLast(Packet(written, hasTime))
    }

    override fun sampleData(data: ParsableByteArray, length: Int) = sampleData(data, length, TrackOutput.SAMPLE_DATA_PART_MAIN)

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        finder.look(data.data, data.position, data.position + length, written)
        written += length
        super.sampleData(data, length, sampleDataPart)
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        val end = written - offset
        val start = end - size
        val saysWhen = saysWhen(start)
        finder.told(saysWhen)
        val leftOut = finder.before(start)
        val pieces = finder.before(end)
        val piece = pieces.singleOrNull()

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
        // One that wasn't shown, or nothing is known of, may have begun a new count.
        if (leftOut.isNotEmpty() || pieces.isEmpty()) clock.interrupted()
        if (piece != null) follow(piece)
        val picture = when {
            // Which half it is isn't known yet.
            piece != null -> piece.takeIf { inStep || !it.isHalf }
            // Both halves at once.
            pieces.size == 2 && pieces[1].completes(pieces[0]) -> pieces[0]
            else -> null
        }
        val due = if (picture != null) clock.due(picture, timeUs, saysWhen) else timeUs
        if (piece != null && piece.isHalf && inStep) {
            first = Half(due, flags, start, end, piece)
            return
        }
        super.sampleMetadata(due, flags, size, offset, cryptoData)
    }

    /** Whether the picture that begins at [start] says when it is due. The time of a packet is for the first that begins in it. */
    private fun saysWhen(start: Long): Boolean {
        while (packets.size > 1 && packets[1].at <= start) packets.removeFirst()
        val packet = packets.firstOrNull()?.takeIf { it.at <= start } ?: return true
        return packet.hasTime.also { packet.hasTime = false }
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
        packets.clear()
        clock.interrupted()
        finder.forget()
    }

    private companion object {
        /** A channel nothing of which can be shown mustn't fill the memory. */
        const val MOST_PACKETS = 1_000
    }
}

/**
 * Works out when a picture is due that doesn't say so itself: from the last one that did, and from where both stand in
 * the order in which the pictures are to be shown. They are sent in another order, because many a picture is made from
 * the one before it and the one after it.
 *
 * With the time of its packet, as Media3 has it, such a picture comes at a wrong moment: the channel stops for a
 * quarter of a second and rushes on, or the picture jumps back and forth.
 */
@OptIn(UnstableApi::class)
private class PictureClock {

    /** The last picture that said when it is due. */
    private var knownUs = C.TIME_UNSET
    private var known = 0L

    /** From one place to the next, or zero as long as nobody has said. */
    private var stepUs = 0.0

    /** The places are counted on here, over the end of a count and into a new one. */
    private var counting = false
    private var countFrom = 0L
    private var basis = 0L
    private var before = 0L
    private var furthest = 0L

    /** So many places it is from one picture to the next. */
    private var apart = 0L

    /** When [picture] is due: as it says, or else at the time worked out here. As [given] if there is nothing to go by. */
    fun due(picture: Piece, given: Long, saysWhen: Boolean): Long {
        val here = placeOf(picture) ?: return given
        if (saysWhen) {
            if (knownUs != C.TIME_UNSET && here != known) {
                val step = (given - knownUs).toDouble() / (here - known)
                // Anything else is a jump in the times, not a picture's length.
                if (step in SHORTEST_STEP_US..LONGEST_STEP_US) stepUs = step
            }
            knownUs = given
            known = here
            return given
        }
        if (knownUs == C.TIME_UNSET || stepUs == 0.0) return given
        return knownUs + ((here - known) * stepUs).roundToLong()
    }

    private fun placeOf(picture: Piece): Long? {
        val place = picture.place?.toLong() ?: return null
        val new = picture.countsAnew || !counting
        // The places of a new count begin at zero, right after the last picture of the one before.
        if (new) countFrom = if (counting) furthest + maxOf(apart, 1) else 0
        val here = if (new) countFrom + place else {
            val ahead = (countFrom + place - basis).mod(picture.places.toLong())
            basis + if (ahead > picture.places / 2) ahead - picture.places else ahead
        }
        if (!new && here != before && (apart == 0L || abs(here - before) < apart)) apart = abs(here - before)
        if (new || picture.isBasis) basis = here
        furthest = if (counting) maxOf(furthest, here) else here
        before = here
        counting = true
        return here
    }

    /** Something is missing, so what was known is of no use for what comes now. How long a picture lasts stays the same. */
    fun interrupted() {
        knownUs = C.TIME_UNSET
        counting = false
    }

    private companion object {
        /** 120 pictures a second, two places each. */
        const val SHORTEST_STEP_US = 4_000.0

        /** 10 pictures a second, one place each. */
        const val LONGEST_STEP_US = 100_000.0
    }
}

/** Reads along, and finds where each picture or half begins. */
private abstract class PieceFinder {

    private val found = ArrayDeque<Piece>()

    /** [bytes] from [from] until [to] are next in the stream, where they stand at [at]. */
    abstract fun look(bytes: ByteArray, from: Int, to: Int, at: Long)

    open fun forget() = found.clear()

    /** Nothing more will come. */
    open fun finish() = Unit

    /** A picture has come, and says when it is due or doesn't. */
    open fun told(saysWhen: Boolean) = Unit

    protected fun found(piece: Piece) {
        // A channel nothing of which can be shown mustn't fill the memory.
        if (found.size == MOST_PIECES) found.removeFirst()
        found.addLast(piece)
    }

    /** Those that begin before [position]. None is given twice. */
    fun before(position: Long): List<Piece> {
        if (found.isEmpty() || found.first().at >= position) return emptyList()
        return buildList { while (found.isNotEmpty() && found.first().at < position) add(found.removeFirst()) }
    }

    private companion object {
        const val MOST_PIECES = 200
    }
}

/**
 * H.264 says at the start of a picture's first slice which half of which picture it is, and its place. How to read that
 * is in the channel's description.
 */
@OptIn(UnstableApi::class)
private class H264Finder : PieceFinder() {

    private var description: NalUnitUtil.SpsData? = null
    private var described = false

    /** So many pictures in a row have said when they are due. */
    private var told = 0

    /** Most channels aren't interlaced, and say it of every picture. They need no more of this. */
    private val idle get() = told == ENOUGH && description?.frameMbsOnlyFlag == true

    /** For a channel that shows its pictures in the order in which it sends them, and gives them no places. */
    private var sent = 0

    /** What has come so far of the unit that is being read, and how much of it is wanted. */
    private val unit = ByteArray(DESCRIPTION_BYTES)
    private var size = 0
    private var wanted = 0
    private var unitAt = 0L
    private var zeros = 0

    override fun look(bytes: ByteArray, from: Int, to: Int, at: Long) {
        if (idle) return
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

    override fun told(saysWhen: Boolean) {
        // What was read last may be long ago.
        if (idle && !saysWhen) startAfresh()
        told = if (saysWhen) minOf(told + 1, ENOUGH) else 0
    }

    // The last unit may be shorter than what is wanted of it.
    override fun finish() = read()

    override fun forget() {
        super.forget()
        startAfresh()
        described = false
    }

    private fun startAfresh() {
        size = 0
        wanted = 0
        zeros = 0
    }

    private fun bytesOf(kind: Int) = when (kind) {
        SLICE, KEY_SLICE -> SLICE_BYTES
        DESCRIPTION -> DESCRIPTION_BYTES
        else -> 0
    }

    private fun read() {
        val kind = unit[0].toInt() and KIND
        // One that is cut off or makes no sense says nothing, and the picture then goes through as it is.
        val isBasis = unit[0].toInt() and BASIS != 0
        if (size > 1) runCatching { if (kind == DESCRIPTION) readDescription() else readSlice(key = kind == KEY_SLICE, isBasis) }
        size = 0
        wanted = 0
    }

    private fun readDescription() {
        description = NalUnitUtil.parseSpsNalUnit(unit, 0, size)
        described = true
    }

    private fun readSlice(key: Boolean, isBasis: Boolean) {
        val channel = description ?: return
        val bits = ParsableNalUnitBitArray(unit, 1, size)
        if (bits.readUnsignedExpGolombCodedInt() != 0) return // Not the first of its picture.
        bits.readUnsignedExpGolombCodedInt() // Its type.
        bits.readUnsignedExpGolombCodedInt() // Which description it goes by.
        if (channel.separateColorPlaneFlag) bits.skipBits(2)
        val number = bits.readBits(channel.frameNumLength)
        val part = if (channel.frameMbsOnlyFlag || !bits.readBit()) Piece.WHOLE else if (bits.readBit()) Piece.BOTTOM else Piece.TOP
        // Everything up to here is as it was if the place can't be read.
        val place = runCatching { readPlace(bits, channel, key, part) }.getOrNull()
        val places = if (channel.picOrderCountType == 0) 1 shl channel.picOrderCntLsbLength else PLACES_IF_NOT_SAID
        found(Piece(unitAt, part, number, described, place, places, countsAnew = key, isBasis))
        described = false
    }

    /** A half takes one place, a whole picture two. */
    private fun readPlace(bits: ParsableNalUnitBitArray, channel: NalUnitUtil.SpsData, key: Boolean, part: Int): Int? {
        if (key) bits.readUnsignedExpGolombCodedInt() // Which key picture it is.
        return when (channel.picOrderCountType) {
            0 -> bits.readBits(channel.picOrderCntLsbLength)
            // Shown as they are sent.
            2 -> {
                if (key) sent = 0
                (sent % PLACES_IF_NOT_SAID).also { sent += if (part == Piece.WHOLE) 2 else 1 }
            }
            // A pattern that no broadcaster uses.
            else -> null
        }
    }

    private companion object {
        const val KIND = 0x1F
        const val BASIS = 0x60
        const val SLICE = 1
        const val KEY_SLICE = 5
        const val DESCRIPTION = 7

        /** As much as it can take up to the place. */
        const val SLICE_BYTES = 20
        const val DESCRIPTION_BYTES = 512
        const val ENOUGH = 100
        const val PLACES_IF_NOT_SAID = 1024
    }
}

/** MPEG-2 says it in a picture's header and in the extension to that. */
private class Mpeg2Finder : PieceFinder() {

    /** The last eight bytes, to find things in that reach from one packet into the next. */
    private var window = -1L
    private var number = 0
    private var described = false
    private var countsAnew = false

    override fun look(bytes: ByteArray, from: Int, to: Int, at: Long) {
        for (i in from until to) {
            window = (window shl 8) or (bytes[i].toLong() and 0xFF)
            if (window and CODE_MASK == SEQUENCE || window and CODE_MASK == GROUP) {
                described = true
                if (window and CODE_MASK == GROUP) countsAnew = true
            } else if (window and PICTURE_MASK == PICTURE) {
                number = (window ushr 6).toInt() and 0x3FF
            } else if (window and STRUCTURE_MASK == STRUCTURE) {
                val part = (window and 3).toInt()
                // There are so many places that it doesn't matter which one they are counted from.
                if (part != 0) found(Piece(at + (i - from), part, number, described, number, places = 1024, countsAnew, isBasis = true))
                described = false
                countsAnew = false
            }
        }
    }

    override fun forget() {
        super.forget()
        window = -1L
        described = false
        countsAnew = false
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
