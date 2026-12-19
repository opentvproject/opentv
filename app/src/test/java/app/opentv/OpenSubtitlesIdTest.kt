/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.remote.OpenSubtitlesClient
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The OpenSubtitles API takes `imdb_id` as a bare integer, but every id inside the app is the
 * `tt…` string TMDB hands back. Getting the conversion wrong does not fail loudly - the search
 * just returns nothing - so the edges are pinned here.
 */
class OpenSubtitlesIdTest {

    @Test
    fun `strips the tt prefix`() {
        assertThat(OpenSubtitlesClient.numericImdbId("tt1375666")).isEqualTo(1375666L)
    }

    @Test
    fun `strips leading zeros, which the API treats as no match`() {
        assertThat(OpenSubtitlesClient.numericImdbId("tt0111161")).isEqualTo(111161L)
    }

    @Test
    fun `accepts an id that is already bare`() {
        assertThat(OpenSubtitlesClient.numericImdbId("111161")).isEqualTo(111161L)
    }

    @Test
    fun `tolerates surrounding whitespace`() {
        assertThat(OpenSubtitlesClient.numericImdbId("  tt0111161 ")).isEqualTo(111161L)
    }

    @Test
    fun `rejects anything that is not an id`() {
        assertThat(OpenSubtitlesClient.numericImdbId("")).isNull()
        assertThat(OpenSubtitlesClient.numericImdbId("tt")).isNull()
        assertThat(OpenSubtitlesClient.numericImdbId("tt000000")).isNull()
        assertThat(OpenSubtitlesClient.numericImdbId("The Matrix")).isNull()
    }
}
