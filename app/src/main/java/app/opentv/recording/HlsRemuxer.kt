/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.FragmentedMp4Muxer
import java.io.EOFException
import java.io.FilterOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Joins an HLS stream whose picture and sound arrive as two separate playlists into one file.
 *
 * Writing the two side by side would give a film with no sound, so each is taken apart into its
 * frames (with the same readers the player uses) and the frames are written back together as a
 * fragmented MP4, which stays playable even if the recording is cut short.
 */
internal class HlsRemuxer(
    private val video: HlsSegmentFeed,
    private val audio: HlsSegmentFeed,
    private val output: OutputStream,
    private val control: HlsControl,
) {
    private class Sample(val timeUs: Long, val flags: Int, val bytes: ByteArray)

    fun run() {
        val firstVideo = video.nextLoaded() ?: return
        // Start the sound at the same segment as the picture, so neither runs ahead of the other.
        audio.preferredStart = video.startSequence
        val firstAudio = audio.nextLoaded() ?: return

        val picture = rendition(video, firstVideo, C.TRACK_TYPE_VIDEO)
        val sound = rendition(audio, firstAudio, C.TRACK_TYPE_AUDIO)
        var writer: Writer? = null
        try {
            while (!control.shouldStop() && !picture.ended && !sound.ended) {
                // Read from whichever is behind, so the two stay roughly level in the file.
                val behind = if (picture.lastTimeUs <= sound.lastTimeUs) picture else sound
                behind.advance()

                if (writer == null) writer = start(picture, sound)
                writer?.let { w ->
                    while (true) w.write(w.pictureTrack, picture.samples.removeFirstOrNull() ?: break, isVideo = true)
                    while (true) w.write(w.soundTrack, sound.samples.removeFirstOrNull() ?: break, isVideo = false)
                }
            }
        } finally {
            runCatching { writer?.close() }
        }
    }

    /**
     * Open the output once both tracks are known and the picture has reached a frame that can be
     * decoded on its own; null while still waiting for that.
     */
    private fun start(picture: Rendition, sound: Rendition): Writer? {
        val pictureFormat = picture.format
        val soundFormat = sound.format
        if (pictureFormat == null || soundFormat == null) {
            if (picture.samples.size + sound.samples.size > MAX_WAITING_SAMPLES) {
                throw HlsPlaylist.Unsupported("No ${if (pictureFormat == null) "video" else "audio"} track found")
            }
            return null
        }
        while (picture.samples.firstOrNull()?.let { it.flags and C.BUFFER_FLAG_KEY_FRAME == 0 } == true) {
            picture.samples.removeFirst()
        }
        val startUs = picture.samples.firstOrNull()?.timeUs ?: return null
        return try {
            Writer(pictureFormat, soundFormat, startUs)
        } catch (e: IllegalArgumentException) {
            // The MP4 writer has no box for this codec (MPEG-2 video, MP2 audio, …).
            throw HlsPlaylist.Unsupported(
                "Can't join ${pictureFormat.sampleMimeType} with ${soundFormat.sampleMimeType}",
            )
        }
    }

    /** The MP4 being written. Times are shifted so the recording starts at zero. */
    private inner class Writer(pictureFormat: Format, soundFormat: Format, private val startUs: Long) {
        private val muxer = FragmentedMp4Muxer.Builder(KeepOpen(output)).build()
        val pictureTrack = muxer.addTrack(pictureFormat)
        val soundTrack = muxer.addTrack(soundFormat)
        private val pictureClock = Clock()
        private val soundClock = Clock()

        fun write(track: Int, sample: Sample, isVideo: Boolean) {
            val clock = if (isVideo) pictureClock else soundClock
            val timeUs = clock.map(sample.timeUs - startUs)
            // Before the first decodable frame, or (for sound) out of order: nothing can use it.
            if (timeUs < 0 || (!isVideo && timeUs < clock.highestUs)) return
            clock.highestUs = maxOf(clock.highestUs, timeUs)
            val flags = sample.flags and C.BUFFER_FLAG_KEY_FRAME
            muxer.writeSampleData(track, ByteBuffer.wrap(sample.bytes), BufferInfo(timeUs, sample.bytes.size, flags))
        }

        fun close() = muxer.close()
    }

    /**
     * Keeps a track's clock running smoothly across a break in the stream (an advert, a programme
     * change), where the broadcaster's timestamps jump to somewhere unrelated.
     */
    private class Clock {
        private var shiftUs = 0L
        private var lastUs = Long.MIN_VALUE
        var highestUs = Long.MIN_VALUE

        fun map(rawUs: Long): Long {
            var timeUs = rawUs + shiftUs
            if (lastUs != Long.MIN_VALUE && abs(timeUs - lastUs) > JUMP_US) {
                shiftUs += lastUs + AFTER_JUMP_US - timeUs
                timeUs = lastUs + AFTER_JUMP_US
            }
            lastUs = timeUs
            return timeUs
        }
    }

    // ---- Reading a rendition -------------------------------------------------------------------

    private fun rendition(feed: HlsSegmentFeed, first: HlsSegmentFeed.Loaded, trackType: Int): Rendition {
        val bytes = first.bytes
        return when {
            first.segment.init != null -> Continuous(feed, first, trackType, FragmentedMp4Extractor())
            bytes.isNotEmpty() && bytes[0] == TS_SYNC -> Continuous(
                feed, first, trackType,
                // Keep the broadcaster's own timestamps: they are what lines picture up with sound.
                TsExtractor(
                    TsExtractor.MODE_HLS,
                    TimestampAdjuster(TimestampAdjuster.MODE_NO_OFFSET),
                    DefaultTsPayloadReaderFactory(DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM),
                ),
            )
            trackType == C.TRACK_TYPE_AUDIO && PackedAudio.looksLikeAdts(bytes) -> PackedAudio(feed, first)
            else -> throw HlsPlaylist.Unsupported("Unknown segment format")
        }
    }

    private abstract class Rendition(private val trackType: Int) : ExtractorOutput {
        var format: Format? = null
        val samples = ArrayDeque<Sample>()
        var lastTimeUs = Long.MIN_VALUE
        var ended = false
        protected var timeOffsetUs = 0L
        private var chosenTrackId: Int? = null
        private val collector = Collector()

        /** Read a little more of the stream, adding any finished frames to [samples]. */
        abstract fun advance()

        override fun track(id: Int, type: Int): TrackOutput {
            // The first track of the wanted kind is the one; captions and metadata are left behind.
            if (type != trackType || (chosenTrackId != null && chosenTrackId != id)) return DiscardingTrackOutput()
            chosenTrackId = id
            return collector
        }

        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) = Unit

        /** Gathers the bytes an extractor hands over piecemeal into whole frames. */
        private inner class Collector : TrackOutput {
            private var data = ByteArray(256 * 1024)
            private var size = 0

            override fun format(format: Format) {
                if (this@Rendition.format == null) this@Rendition.format = format
            }

            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                ensureRoom(length)
                val read = input.read(data, size, length)
                if (read == C.RESULT_END_OF_INPUT) {
                    if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                    throw EOFException()
                }
                size += read
                return read
            }

            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                ensureRoom(length)
                data.readBytes(this.data, size, length)
                size += length
            }

            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                // The frame is the [size] bytes that end [offset] bytes before what has arrived.
                val start = this.size - offset - size
                if (start >= 0) {
                    val time = timeUs + timeOffsetUs
                    samples.addLast(Sample(time, flags, data.copyOfRange(start, start + size)))
                    lastTimeUs = time
                }
                System.arraycopy(data, this.size - offset, data, 0, offset)
                this.size = offset
            }

            private fun ensureRoom(extra: Int) {
                if (size + extra > data.size) data = data.copyOf(maxOf(data.size * 2, size + extra))
            }
        }
    }

    /**
     * MPEG-TS or fragmented MP4: the segments laid end to end are one continuous stream, so a
     * single reader runs over all of them and each frame carries the broadcaster's own timestamp.
     */
    private class Continuous(
        private val feed: HlsSegmentFeed,
        first: HlsSegmentFeed.Loaded,
        trackType: Int,
        private val extractor: Extractor,
    ) : Rendition(trackType), DataReader {
        private var pending: ByteArray? = join(first)
        private var position = 0
        private val input = DefaultExtractorInput(this, 0, C.LENGTH_UNSET.toLong())
        private val seekPosition = PositionHolder()

        init {
            extractor.init(this)
        }

        override fun advance() {
            if (extractor.read(input, seekPosition) != Extractor.RESULT_CONTINUE) ended = true
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            var current = pending
            while (current == null || position >= current.size) {
                current = join(feed.nextLoaded() ?: return C.RESULT_END_OF_INPUT)
                pending = current
                position = 0
            }
            val count = minOf(length, current.size - position)
            System.arraycopy(current, position, buffer, offset, count)
            position += count
            return count
        }

        private fun join(loaded: HlsSegmentFeed.Loaded): ByteArray =
            loaded.init?.let { it + loaded.bytes } ?: loaded.bytes
    }

    /**
     * Bare AAC ("packed audio"): every segment is a run of ADTS frames with a small ID3 tag in
     * front saying when it starts, on the same clock as the picture's MPEG-TS timestamps.
     */
    private class PackedAudio(
        private val feed: HlsSegmentFeed,
        first: HlsSegmentFeed.Loaded,
    ) : Rendition(C.TRACK_TYPE_AUDIO) {
        private var pending: HlsSegmentFeed.Loaded? = first
        private val clock = TimestampAdjuster(TimestampAdjuster.MODE_NO_OFFSET)

        override fun advance() {
            val loaded = pending ?: feed.nextLoaded()
            pending = null
            if (loaded == null) {
                ended = true
                return
            }
            val bytes = loaded.bytes
            val tagEnd = id3Length(bytes)
            val pts = transportTimestamp(bytes, tagEnd)
                ?: throw HlsPlaylist.Unsupported("Audio segment has no timestamp")
            timeOffsetUs = clock.adjustTsTimestamp(pts)

            // The frames of one segment stand on their own, so each gets a fresh reader.
            val extractor = AdtsExtractor()
            extractor.init(this)
            val reader = object : DataReader {
                private var position = tagEnd
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (position >= bytes.size) return C.RESULT_END_OF_INPUT
                    val count = minOf(length, bytes.size - position)
                    System.arraycopy(bytes, position, buffer, offset, count)
                    position += count
                    return count
                }
            }
            val input = DefaultExtractorInput(reader, 0, (bytes.size - tagEnd).toLong())
            val seekPosition = PositionHolder()
            while (extractor.read(input, seekPosition) == Extractor.RESULT_CONTINUE) Unit
        }

        companion object {
            private const val TIMESTAMP_OWNER = "com.apple.streaming.transportStreamTimestamp"

            fun looksLikeAdts(bytes: ByteArray): Boolean {
                val start = id3Length(bytes)
                return bytes.size > start + 1 &&
                    bytes[start] == 0xFF.toByte() && (bytes[start + 1].toInt() and 0xF6) == 0xF0
            }

            /** How many bytes of ID3 tag(s) the segment opens with. */
            fun id3Length(bytes: ByteArray): Int {
                var position = 0
                while (bytes.size >= position + 10 &&
                    bytes[position] == 'I'.code.toByte() && bytes[position + 1] == 'D'.code.toByte() &&
                    bytes[position + 2] == '3'.code.toByte()
                ) {
                    position += 10 + syncSafe(bytes, position + 6)
                }
                return minOf(position, bytes.size)
            }

            /** The 33-bit MPEG-TS timestamp from the tag's `PRIV` frame, if it has one. */
            fun transportTimestamp(bytes: ByteArray, tagEnd: Int): Long? {
                if (tagEnd < 10) return null
                val version = bytes[3].toInt()
                var position = 10
                while (position + 10 <= tagEnd) {
                    val id = String(bytes, position, 4, Charsets.ISO_8859_1)
                    val length = if (version >= 4) syncSafe(bytes, position + 4) else int(bytes, position + 4)
                    val body = position + 10
                    if (length <= 0 || body + length > tagEnd) return null
                    if (id == "PRIV") {
                        val ownerEnd = (body until body + length).firstOrNull { bytes[it].toInt() == 0 } ?: return null
                        val owner = String(bytes, body, ownerEnd - body, Charsets.ISO_8859_1)
                        if (owner == TIMESTAMP_OWNER && body + length - (ownerEnd + 1) >= 8) {
                            var value = 0L
                            for (i in 1..8) value = (value shl 8) or (bytes[ownerEnd + i].toLong() and 0xFF)
                            return value and 0x1FFFFFFFFL
                        }
                    }
                    position = body + length
                }
                return null
            }

            private fun syncSafe(bytes: ByteArray, at: Int): Int =
                ((bytes[at].toInt() and 0x7F) shl 21) or ((bytes[at + 1].toInt() and 0x7F) shl 14) or
                    ((bytes[at + 2].toInt() and 0x7F) shl 7) or (bytes[at + 3].toInt() and 0x7F)

            private fun int(bytes: ByteArray, at: Int): Int =
                ((bytes[at].toInt() and 0xFF) shl 24) or ((bytes[at + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)
        }
    }

    /** The MP4 writer closes what it writes to; the recording's file is closed by its owner. */
    private class KeepOpen(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun close() = flush()
    }

    private companion object {
        const val TS_SYNC: Byte = 0x47
        /** A gap this long between one frame and the next is a break in the stream, not a pause. */
        const val JUMP_US = 10_000_000L
        const val AFTER_JUMP_US = 40_000L
        /** Frames held while waiting for the other track to show up before giving up on it. */
        const val MAX_WAITING_SAMPLES = 6_000
    }
}
