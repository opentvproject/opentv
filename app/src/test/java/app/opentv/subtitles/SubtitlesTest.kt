/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import android.app.Application
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SubtitlesTest {
    @get:Rule val bed = SubtitleTestBed()
    private val subtitles get() = bed.subtitles

    private fun asked() = bed.server.requests.filter { it.path == "/subtitles" }.map { it.query - "languages" }

    @Test fun `a film with a number is looked for by that and nothing else`() = runBlocking<Unit> {
        bed.found = { if ("imdb_id" in it) listOf(bed.entry(1), bed.entry(2)) else emptyList() }
        assertThat(subtitles.search("movie:1", "en").map { it.fileId }).containsExactly(1L, 2L)
        assertThat(asked()).containsExactly(mapOf("imdb_id" to "13442"))
    }

    @Test fun `an episode goes by its show`() = runBlocking<Unit> {
        bed.found = { listOf(bed.entry(1)) }
        subtitles.search("ep:5", "en")
        assertThat(asked()).containsExactly(mapOf("parent_tmdb_id" to "1399", "season_number" to "1", "episode_number" to "3"))
    }

    @Test fun `when the number leads nowhere the name is tried, and then without the year`() = runBlocking<Unit> {
        assertThat(subtitles.search("movie:1", "en")).isEmpty()
        assertThat(asked()).containsExactly(
            mapOf("imdb_id" to "13442"),
            mapOf("query" to "nosferatu", "type" to "movie", "year" to "1922"),
            mapOf("query" to "nosferatu", "type" to "movie"),
        ).inOrder()
    }

    @Test fun `by name, the film itself comes before what only sounds like it`() = runBlocking<Unit> {
        bed.found = {
            listOf(bed.entry(1, "The Karate Kid", 1984, 9000), bed.entry(2, "The Kid", 2000, 800), bed.entry(3, "The Kid", 1922, 7), bed.entry(4, downloads = 5))
        }
        assertThat(subtitles.search("movie:2", "en").map { it.fileId }).containsExactly(3L, 4L, 1L, 2L).inOrder()
    }

    @Test fun `another name is looked for as it is, without the year`() = runBlocking<Unit> {
        bed.found = { listOf(bed.entry(1, "Le Kid")) }
        assertThat(subtitles.search("movie:2", "en", otherName = "Le Kid")).hasSize(1)
        assertThat(asked()).containsExactly(mapOf("query" to "le kid", "type" to "movie"))
    }

    @Test fun `a recording has no name anybody knows it by`() = runBlocking<Unit> {
        assertThat(subtitles.search("rec:1", "en")).isEmpty()
        assertThat(subtitles.search("movie:99", "en")).isEmpty()
        assertThat(bed.server.requests).isEmpty()
    }

    @Test fun `one that is fetched is kept, and on the next time`() = runBlocking<Unit> {
        bed.found = { listOf(bed.entry(7)) }
        val fetched = subtitles.fetch("movie:2", subtitles.search("movie:2", "en").single())

        assertThat(fetched.leftToday).isEqualTo(4)
        assertThat(fetched.kept.file.readText()).contains("Number 7")
        assertThat(fetched.kept.label).isEqualTo("English · r7")
        assertThat(subtitles.kept("movie:2")).containsExactly(fetched.kept)
        assertThat(fetched.kept.shown).isTrue()
        assertThat(subtitles.kept("movie:1")).isEmpty()
    }

    @Test fun `a long name is cut short on the list of tracks`() = runBlocking<Unit> {
        val long = OnlineSubtitle(1, "en", "The.Kid.1921.".repeat(12), 1, null, false, false, false, null, null)
        assertThat(subtitles.fetch("movie:2", long).kept.label.length).isLessThan(65)
    }

    @Test fun `nothing is kept of a download that was refused`() = runBlocking<Unit> {
        bed.found = { listOf(bed.entry(7)) }
        bed.leftToday = 0
        val one = subtitles.search("movie:2", "en").single()
        val problem = runCatching { subtitles.fetch("movie:2", one) }.exceptionOrNull() as SubtitleException
        assertThat(problem.problem).isEqualTo(SubtitleProblem.NO_MORE_TODAY)
        assertThat(subtitles.kept("movie:2")).isEmpty()
    }

    /** Looking is free for everybody, so a login that has run out needn't be renewed for it. */
    @Test fun `looking goes on without the account when that is turned down`() = runBlocking<Unit> {
        bed.account.signIn("ada", "x")
        bed.refuseTokens = true
        bed.found = { listOf(bed.entry(1)) }
        repeat(2) { assertThat(subtitles.search("movie:2", "en")).hasSize(1) }
        assertThat(bed.server.requests.count { it.path == "/login" }).isEqualTo(1)
        // Nor is it tried every time.
        assertThat(bed.server.requests.count { it.path == "/subtitles" && it.headers["authorization"] != null }).isEqualTo(1)

        bed.refuseTokens = false
        subtitles.fetch("movie:2", subtitles.search("movie:2", "en").single())
        assertThat(bed.server.requests.last { it.path == "/download" }.headers["authorization"]).isNotNull()
    }

    // ---- By itself ----------------------------------------------------------------------------

    @Test fun `by itself it takes the best one`() = runBlocking<Unit> {
        bed.found = { listOf(bed.entry(1, downloads = 3), bed.entry(2, downloads = 30), bed.entry(3, downloads = 300, more = ""","ai_translated":true""")) }
        val fetched = subtitles.findByItself("movie:1", null) { true }
        assertThat(fetched?.kept?.fileId).isEqualTo(2)
    }

    @Test fun `by itself it takes nothing that may belong to another film`() = runBlocking<Unit> {
        bed.found = { listOf(bed.entry(1, "The Karate Kid", 1984, 9000), bed.entry(2, "The Kid", 2000, 800)) }
        assertThat(subtitles.findByItself("movie:2", null) { true }).isNull()
        bed.found = { listOf(bed.entry(1, "The Karate Kid", 1984, 9000), bed.entry(3, "The Kid", 1921, 1)) }
        assertThat(subtitles.findByItself("movie:2", null) { true }?.kept?.fileId).isEqualTo(3)
    }

    @Test fun `by itself it takes no machine's work and no half ones`() = runBlocking<Unit> {
        bed.found = { listOf(bed.entry(1, more = ""","machine_translated":true"""), bed.entry(2, more = ""","foreign_parts_only":true""")) }
        assertThat(subtitles.findByItself("movie:1", null) { true }).isNull()
    }

    @Test fun `nothing is spent when the viewer has picked something meanwhile`() = runBlocking<Unit> {
        bed.found = { listOf(bed.entry(1)) }
        assertThat(subtitles.findByItself("movie:1", null) { false }).isNull()
        assertThat(bed.server.requests.none { it.path == "/download" }).isTrue()
    }

    // ---- The best first -----------------------------------------------------------------------

    private fun one(
        id: Long, downloads: Int = 0, fps: Float? = null, hearing: Boolean = false, machine: Boolean = false, parts: Boolean = false,
    ) = OnlineSubtitle(id, "en", "r", downloads, fps, hearing, machine, parts, null, null)

    @Test fun `the best come first`() {
        val all = listOf(
            one(1, 900, machine = true), one(2, 800, parts = true), one(3, 700, fps = 25f), one(4, 600, hearing = true),
            one(5, 5), one(6, 500, fps = 23.976f),
        )
        assertThat(ranked(all, false, 24f).map { it.fileId }).containsExactly(6L, 5L, 4L, 3L, 2L, 1L).inOrder()
        assertThat(ranked(all, true, 24f).first().fileId).isEqualTo(4)
        // One that drifts is worse than one that also describes the sounds.
        assertThat(ranked(all, false, 25f).map { it.fileId }).containsExactly(3L, 5L, 4L, 6L, 2L, 1L).inOrder()
        assertThat(ranked(all, false, null).first().fileId).isEqualTo(3)
    }

    @Test fun `without a key there is nothing to look with`() = runBlocking<Unit> {
        val without = Subtitles(bed.catalog.repository, SubtitleShelf(bed.folder), bed.settings, client = null, account = null)
        assertThat(without.canSearch).isFalse()
        assertThat(without.search("movie:1", "en")).isEmpty()
        // A file from elsewhere is kept all the same.
        without.keep("rec:4", "1\n00:00:01,000 --> 00:00:02,000\nx".toByteArray(), "srt", "application/x-subrip", "Mine")
        assertThat(without.kept("rec:4").single().label).isEqualTo("Mine")
    }

    @Test fun `a build has a key or it hasn't`() {
        assertThat(OpenSubtitlesConfig.of("  ", null)).isNull()
        assertThat(OpenSubtitlesConfig.of("abc", null)?.apiKey).isEqualTo("abc")
        val debug = mapOf("debug_opensubtitles_key" to "test", "debug_opensubtitles_base" to "http://10.0.2.2:8797/api/v1")
        val config = OpenSubtitlesConfig.of("", debug::get)!!
        assertThat(config.apiKey).isEqualTo("test")
        assertThat(config.at(null).toString()).isEqualTo("http://10.0.2.2:8797/api/v1")
    }
}
