/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import java.io.IOException
import java.io.OutputStream

/**
 * Records an HLS stream. Unlike a raw `.ts` endpoint, which is one endless body to copy, HLS is a
 * playlist naming a few seconds of video at a time; recording it means following that playlist and
 * saving each new segment as it is published.
 *
 * When picture and sound share their segments the segments are simply written out one after the
 * other, which is already a playable file. When the sound has a playlist of its own (most public
 * broadcasters do this, to offer several languages) the two are joined by [remux].
 */
internal class HlsCapture(
    private val fetcher: HlsFetcher,
    private val output: OutputStream,
    private val control: HlsControl,
    /** Where an earlier capture of the same channel got to ([lastSequence]), to carry on from there. */
    private val after: Long? = null,
    /** Told before a segment that doesn't join on to the one before. */
    private val onBreak: () -> Unit = {},
    /** Segments that may no longer be in the playlist (see [HlsSegmentFeed]). */
    private val known: HlsSegmentFeed.Known? = null,
    private val remux: (video: HlsSegmentFeed, audio: HlsSegmentFeed) -> Unit =
        { video, audio -> HlsRemuxer(video, audio, output, control).run() },
) {
    /** The first segment that has been saved, and the last. */
    var firstSequence: Long? = null
        private set
    var lastSequence: Long? = after
        private set

    /** Whether another capture can put more right behind what this one has saved. A file of another kind has a beginning. */
    var canBeContinued = false
        private set

    /** Record from [first], the playlist the stream's address turned out to be, until it ends. */
    fun run(first: HlsFetcher.Fetched) {
        when (val playlist = HlsPlaylist.parse(first.text, first.url)) {
            is HlsPlaylist.Media -> copy(HlsSegmentFeed(fetcher, first.url, control, playlist, after, known?.segments.orEmpty()))
            is HlsPlaylist.Master -> {
                val variant = playlist.bestVariant() ?: throw IOException("Playlist lists no streams")
                if (variant.audioUrl == null) {
                    // Those of another quality don't join on to these.
                    val ofThisOne = known?.takeIf { it.url == variant.url }?.segments.orEmpty()
                    copy(HlsSegmentFeed(fetcher, variant.url, control, after = after, known = ofThisOne))
                } else {
                    remux(HlsSegmentFeed(fetcher, variant.url, control), HlsSegmentFeed(fetcher, variant.audioUrl, control))
                }
            }
        }
    }

    private fun copy(feed: HlsSegmentFeed) {
        canBeContinued = true
        while (true) {
            val loaded = feed.nextLoaded() ?: return
            if (loaded.init != null) canBeContinued = false
            val last = lastSequence
            if (last != null && (loaded.segment.afterBreak || loaded.segment.sequence != last + 1)) onBreak()
            if (firstSequence == null) firstSequence = loaded.segment.sequence
            loaded.init?.let { output.write(it) }
            output.write(loaded.bytes)
            lastSequence = loaded.segment.sequence
        }
    }
}
