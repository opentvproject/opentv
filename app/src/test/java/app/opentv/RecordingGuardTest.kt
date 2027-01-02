/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.recording.RecordingGuard
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** When a recording has to be given up to watch something, and when it doesn't. */
class RecordingGuardTest {

    private val line = Source(id = 1, name = "Line", kind = SourceKind.XTREAM, url = "http://tv.example:8080", username = "ann")
    private val other = Source(id = 2, name = "Other", kind = SourceKind.XTREAM, url = "http://other.example", username = "ann")
    private val tuner = Source(id = 3, name = "Loft", kind = SourceKind.HDHOMERUN, url = "http://192.168.1.9")
    private val server = Source(id = 4, name = "Attic", kind = SourceKind.JELLYFIN, url = "http://192.168.1.5:8096")

    private fun guard(vararg recording: Source, extra: List<Source> = emptyList()) =
        RecordingGuard(recording.map { it.id }.toSet(), listOf(line, other, tuner, server) + extra)

    @Test
    fun `nothing is in the way while nothing records`() {
        assertThat(guard().sharedWith(line.id)).isEmpty()
        assertThat(guard().cutShortBy(line.id)).isEmpty()
    }

    @Test
    fun `watching the account that records cuts the recording`() {
        assertThat(guard(line).cutShortBy(line.id)).containsExactly(line.id)
    }

    @Test
    fun `another provider has a connection of its own`() {
        assertThat(guard(line).cutShortBy(other.id)).isEmpty()
        assertThat(guard(tuner, server).cutShortBy(line.id)).isEmpty()
        // Of two recordings, only the one on that line has to go.
        assertThat(guard(line, other).cutShortBy(other.id)).containsExactly(other.id)
    }

    @Test
    fun `a tuner or server opens more than one channel`() {
        assertThat(guard(tuner).cutShortBy(tuner.id)).isEmpty()
        assertThat(guard(server).cutShortBy(server.id)).isEmpty()
        // The guide's preview isn't worth a tuner that the next recording may need.
        assertThat(guard(tuner).sharedWith(tuner.id)).containsExactly(tuner.id)
    }

    @Test
    fun `one account added twice is still one account`() {
        val playlist = Source(
            id = 5, name = "Playlist", kind = SourceKind.M3U,
            url = "http://tv.example:8080/get.php?username=ann&password=x&type=m3u_plus",
        )
        val bare = Source(id = 6, name = "Bare", kind = SourceKind.M3U, url = "http://tv.example/list.m3u")
        val second = Source(id = 7, name = "Second line", kind = SourceKind.XTREAM, url = "http://tv.example:8080", username = "bob")
        val file = Source(id = 8, name = "File", kind = SourceKind.M3U, url = "file:///sdcard/list.m3u")
        val guard = guard(line, extra = listOf(playlist, bare, second, file))
        assertThat(guard.cutShortBy(playlist.id)).containsExactly(line.id)
        // Whose it is can't be told, so it is taken to be the same.
        assertThat(guard.cutShortBy(bare.id)).containsExactly(line.id)
        assertThat(guard.cutShortBy(second.id)).isEmpty()
        assertThat(guard.cutShortBy(file.id)).isEmpty()
    }

    @Test
    fun `it is one account at whichever of its servers`() {
        val several = Source(
            id = 9, name = "Several", kind = SourceKind.XTREAM, url = "http://backup.example", otherUrls = "http://tv.example:8080", username = "ann",
        )
        val neighbour = several.copy(id = 10, username = "bob")
        val guard = guard(line, extra = listOf(several, neighbour))
        assertThat(guard.cutShortBy(several.id)).containsExactly(line.id)
        assertThat(guard.cutShortBy(neighbour.id)).isEmpty()
        assertThat(guard(several, extra = listOf(several)).cutShortBy(line.id)).containsExactly(several.id)
    }
}
