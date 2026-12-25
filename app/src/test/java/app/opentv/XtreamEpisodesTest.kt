/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.XtreamApi
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test

/** Which episode is which, in the shapes panels send. The page and the player both go by the numbers. */
class XtreamEpisodesTest {
    private var answer = ""
    private val panel = FakeHttpServer { FakeHttpServer.Response(200, answer) }

    @After
    fun tearDown() = panel.close()

    /** Reads a season of these, each a number as it stands in the answer and a title. */
    private fun season(vararg episodes: Pair<String?, String>, season: Int = 1): List<String> {
        answer = episodes.withIndex().joinToString(",", """{"episodes":{"$season":[""", "]}}") { (at, it) ->
            """{"id":"$at",${it.first?.let { number -> """"episode_num":$number,""" }.orEmpty()}"title":"${it.second}","season":$season}"""
        }
        val source = Source(id = 1, name = "Panel", kind = SourceKind.XTREAM, url = panel.url, username = "u", password = "p")
        return runBlocking { XtreamApi(OkHttpClient()).episodes(source, "7") }
            .sortedBy { it.episodeNumber }.map { "${it.episodeNumber} ${it.title}" }
    }

    @Test
    fun `numbers are taken as they come, in words or not`() {
        assertThat(season("2" to "Lies", "\"1\"" to "Secrets", "\"03\"" to "Past")).containsExactly("1 Secrets", "2 Lies", "3 Past").inOrder()
    }

    @Test
    fun `without numbers they are in the order of the list`() {
        assertThat(season(null to "Secrets", null to "Lies", null to "Past")).containsExactly("1 Secrets", "2 Lies", "3 Past").inOrder()
        assertThat(season("0" to "Secrets", "0" to "Lies", "0" to "Past")).containsExactly("1 Secrets", "2 Lies", "3 Past").inOrder()
        assertThat(season("\"\"" to "Secrets", "null" to "Lies")).containsExactly("1 Secrets", "2 Lies").inOrder()
    }

    @Test
    fun `a number in the title goes before the order of the list`() {
        assertThat(season(null to "Dark S01E03", null to "Dark S01E02 Lies", null to "Dark - S01 E01 - Secrets"))
            .containsExactly("1 Dark - S01 E01 - Secrets", "2 Dark S01E02 Lies", "3 Dark S01E03").inOrder()
        assertThat(season("0" to "Dark 1x12", "0" to "Dark 1x11")).containsExactly("11 Dark 1x11", "12 Dark 1x12").inOrder()
        assertThat(season(null to "Episode 2", null to "Ep. 1", null to "E03")).containsExactly("1 Ep. 1", "2 Episode 2", "3 E03").inOrder()
        assertThat(season(null to "Dark S01E05E06", null to "Dark S01E04")).containsExactly("4 Dark S01E04", "5 Dark S01E05E06").inOrder()
    }

    @Test
    fun `a number that is part of a name is none`() {
        assertThat(season(null to "E4 Dark S01E02", null to "E4 Dark S01E01")).containsExactly("1 E4 Dark S01E01", "2 E4 Dark S01E02").inOrder()
        assertThat(season(null to "E4 Secrets", null to "E4 Lies")).containsExactly("1 E4 Secrets", "2 E4 Lies").inOrder()
    }

    @Test
    fun `what the panel says goes before the title`() {
        assertThat(season("7" to "Episode 1", "8" to "The 39 Steps 1x02")).containsExactly("7 Episode 1", "8 The 39 Steps 1x02").inOrder()
    }

    @Test
    fun `one without a number follows the one it is listed after`() {
        assertThat(season("1" to "Secrets", null to "Lies", "3" to "Past")).containsExactly("1 Secrets", "2 Lies", "3 Past").inOrder()
        assertThat(season("1" to "Secrets", null to "Lies", "2" to "Past")).containsExactly("1 Secrets", "2 Past", "3 Lies").inOrder()
    }

    @Test
    fun `two episodes in one file go by the first`() {
        assertThat(season("\"1-2\"" to "Secrets and Lies", "3" to "Past")).containsExactly("1 Secrets and Lies", "3 Past").inOrder()
    }

    @Test
    fun `a single number nought is what was shown before the first`() {
        assertThat(season("0" to "Pilot", "1" to "Secrets")).containsExactly("0 Pilot", "1 Secrets").inOrder()
    }

    @Test
    fun `the same episode in two qualities stays one`() {
        assertThat(season("1" to "Secrets HD", "1" to "Secrets 4K", "2" to "Lies")).containsExactly("1 Secrets HD", "1 Secrets 4K", "2 Lies").inOrder()
    }
}
