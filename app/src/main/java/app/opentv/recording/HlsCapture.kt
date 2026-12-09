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
    private val remux: (video: HlsSegmentFeed, audio: HlsSegmentFeed) -> Unit =
        { video, audio -> HlsRemuxer(video, audio, output, control).run() },
) {
    /** Record from [first], the playlist the stream's address turned out to be, until it ends. */
    fun run(first: HlsFetcher.Fetched) {
        when (val playlist = HlsPlaylist.parse(first.text, first.url)) {
            is HlsPlaylist.Media -> copy(HlsSegmentFeed(fetcher, first.url, control, playlist))
            is HlsPlaylist.Master -> {
                val variant = playlist.bestVariant() ?: throw IOException("Playlist lists no streams")
                val video = HlsSegmentFeed(fetcher, variant.url, control)
                if (variant.audioUrl == null) {
                    copy(video)
                } else {
                    remux(video, HlsSegmentFeed(fetcher, variant.audioUrl, control))
                }
            }
        }
    }

    private fun copy(feed: HlsSegmentFeed) {
        while (true) {
            val loaded = feed.nextLoaded() ?: return
            loaded.init?.let { output.write(it) }
            output.write(loaded.bytes)
        }
    }
}
