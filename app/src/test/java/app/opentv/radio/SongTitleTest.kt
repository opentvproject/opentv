/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SongTitleTest {
    private fun title(title: String?, artist: String? = null) = songTitle(artist, title, "Harbour FM")

    @Test
    fun `the one line most stations send`() {
        assertThat(title("The Example Band - A Song")).isEqualTo("The Example Band - A Song")
        assertThat(title("  The Example Band  -\tA Song - ")).isEqualTo("The Example Band - A Song")
        assertThat(title("Пример - Песня")).isEqualTo("Пример - Песня")
    }

    @Test
    fun `artist and title sent apart`() {
        assertThat(title("A Song", "The Example Band")).isEqualTo("The Example Band - A Song")
        assertThat(title("The Example Band - A Song", "the example band")).isEqualTo("The Example Band - A Song")
        assertThat(title(null, "The Example Band")).isEqualTo("The Example Band")
        assertThat(title("A Song", "")).isEqualTo("A Song")
    }

    @Test
    fun `codes left in by the station's software`() {
        assertThat(title("Rock &amp; Roll &#39;Til Late")).isEqualTo("Rock & Roll 'Til Late")
        assertThat(title("&quot;Quoted&quot; &lt;live&gt;")).isEqualTo("\"Quoted\" <live>")
    }

    @Test
    fun `a title wrapped in advertising fields`() {
        assertThat(title("""The Example Band - text="A Song" song_spot="M" MediaBaseId="12" itunesTrackId="0""""))
            .isEqualTo("The Example Band - A Song")
    }

    @Test
    fun `nothing worth showing`() {
        for (empty in listOf(null, "", " ", "-", " - ", "***", "Harbour FM", "harbour fm - HARBOUR FM", "https://harbour.example", "\u0000")) {
            assertThat(title(empty)).isNull()
        }
        assertThat(title("-", "Harbour FM")).isNull()
        assertThat(title("Harbour FM", "Harbour FM")).isNull()
    }

    @Test
    fun `a song that merely mentions the station stays`() {
        assertThat(title("Harbour FM Breakfast")).isEqualTo("Harbour FM Breakfast")
    }
}
