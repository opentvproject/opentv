/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSizesTest {
    @Test fun `total comes from the content range`() {
        assertEquals(1234567L, DownloadSizes.contentRangeTotal("bytes 0-0/1234567"))
        assertNull(DownloadSizes.contentRangeTotal("bytes 0-0/*"))
        assertNull(DownloadSizes.contentRangeTotal("bytes 0-0"))
        assertNull(DownloadSizes.contentRangeTotal(null))
    }

    @Test fun `sizes print in the units people read`() {
        assertEquals("1.4 GB", DownloadSizes.format(1_400_000_000L))
        assertEquals("700 MB", DownloadSizes.format(700_000_000L))
        assertEquals("512 KB", DownloadSizes.format(512_000L))
        assertEquals("12 B", DownloadSizes.format(12L))
    }

    @Test fun `a season is the sample times its episodes`() {
        assertEquals(8_000_000_000L, DownloadSizes.seasonEstimate(800_000_000L, 10))
        assertNull(DownloadSizes.seasonEstimate(null, 10))
        assertNull(DownloadSizes.seasonEstimate(800L, 0))
    }

    @Test fun `the name fragment is the longest real word`() {
        assertEquals("Interstellar", DownloadSizes.nameFragment("4K - Interstellar (2014)"))
        assertEquals("Blade", DownloadSizes.nameFragment("Blade 2049"))
        assertNull(DownloadSizes.nameFragment("Up"))
    }

    @Test fun `a resume must carry on from the byte we reached`() {
        assertTrue(DownloadSizes.resumesAt(206, "bytes 500-999/1000", 500L))
        assertFalse(DownloadSizes.resumesAt(200, null, 500L))
        assertFalse(DownloadSizes.resumesAt(206, "bytes 0-999/1000", 500L))
        assertFalse(DownloadSizes.resumesAt(206, null, 500L))
    }

    @Test fun `a queued address picks up the edited login`() {
        assertEquals(
            "http://new.example:8080/movie/bob/pw2/123.mkv",
            DownloadSizes.withCurrentLogin("http://old.example/movie/alice/pw1/123.mkv", "http://new.example:8080/", "bob", "pw2"),
        )
        assertEquals(
            "http://h/series/bob/pw2/9.mp4",
            DownloadSizes.withCurrentLogin("http://h/series/alice/pw1/9.mp4", "http://h", "bob", "pw2"),
        )
        val other = "http://h/files/film.mkv?token=abc"
        assertEquals(other, DownloadSizes.withCurrentLogin(other, "http://h", "bob", "pw2"))
        assertEquals("http://h/movie/a/b/1.mkv", DownloadSizes.withCurrentLogin("http://h/movie/a/b/1.mkv", "http://h", null, null))
    }

    @Test fun `a server under a path keeps its path when the login is swapped in`() {
        assertEquals(
            "http://h:8080/iptv/movie/bob/pw2/123.mkv",
            DownloadSizes.withCurrentLogin("http://h:8080/iptv/movie/alice/pw1/123.mkv", "http://h:8080/iptv", "bob", "pw2"),
        )
    }

    @Test fun `the ending of a file from a portal is in its link`() {
        for ((link, ending) in mapOf(
            "http://h/movie/bob/pw/2301.mkv" to "mkv",
            "http://h/play/movie.php?mac=00:1A:79:00:00:01&stream=2301.AVI&play_token=a1.b2&type=movie" to "avi",
            "http://h/play/abc?ext=.ts" to "ts",
            "http://my.tv.mp4host.com/play/abc" to "mp4",
            "http://h/play/abc" to "mp4",
        )) assertEquals("smb://nas/films/S1E3 _ Part 3." + ending, Downloads.withEndingOf(link, "smb://nas/films/S1E3 _ Part 3.mp4"))
    }
}
