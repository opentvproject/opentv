/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import android.app.Application
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SubtitleShelfTest {
    @get:Rule val temporary = TemporaryFolder()
    private val folder by lazy { File(temporary.root, "subtitles") }

    /** Also what the next run of the app has. */
    private fun shelf(limit: Int = 10) = SubtitleShelf(folder, limit)

    private suspend fun SubtitleShelf.keep(key: String, content: String, name: String = "Nosferatu", fileId: Long? = null) =
        keep(key, name, content.toByteArray(), "srt", "application/x-subrip", "English · $content", "en", fileId)

    private fun files() = folder.listFiles().orEmpty().map { it.name }.filter { it != "index.json" }

    @Test fun `what was kept is there the next time, and still on`() = runBlocking<Unit> {
        shelf().keep("movie:1", "one", fileId = 7)

        val kept = shelf().of("movie:1", "Nosferatu").single()
        assertThat(kept.file.readText()).isEqualTo("one")
        assertThat(kept.copy(file = File("x"))).isEqualTo(
            KeptSubtitle(File("x"), "application/x-subrip", "English · one", "en", 7, shown = true),
        )
        assertThat(shelf().of("movie:2", "Nosferatu")).isEmpty()
    }

    @Test fun `only one is on at a time`() = runBlocking<Unit> {
        val shelf = shelf()
        val first = shelf.keep("movie:1", "one")
        shelf.keep("movie:1", "two")
        shelf.keep("ep:1", "three")
        assertThat(shelf.of("movie:1", "Nosferatu").map { it.label to it.shown })
            .containsExactly("English · two" to true, "English · one" to false).inOrder()

        shelf.show("movie:1", first.file)
        assertThat(shelf().of("movie:1", "Nosferatu").filter { it.shown }.map { it.label }).containsExactly("English · one")
        shelf.show("movie:1", null)
        assertThat(shelf().of("movie:1", "Nosferatu").filter { it.shown }).isEmpty()
        assertThat(shelf().of("ep:1", "Nosferatu").single().shown).isTrue()
    }

    @Test fun `the same one fetched again takes the place of the old`() = runBlocking<Unit> {
        val shelf = shelf()
        shelf.keep("movie:1", "old", fileId = 7)
        shelf.keep("movie:1", "new", fileId = 7)
        assertThat(shelf.of("movie:1", "Nosferatu").single().file.readText()).isEqualTo("new")
        assertThat(files()).hasSize(1)
    }

    /** After a backup from elsewhere is put back, the same row number can stand for another film. */
    @Test fun `another film under the same number doesn't get them`() = runBlocking<Unit> {
        val shelf = shelf()
        shelf.keep("movie:1", "one")
        assertThat(shelf.of("movie:1", "The General")).isEmpty()

        shelf.keep("movie:1", "two", name = "The General")
        assertThat(shelf.of("movie:1", "The General")).hasSize(1)
        assertThat(files()).hasSize(1)
    }

    @Test fun `the oldest go when there are too many`() = runBlocking<Unit> {
        val shelf = shelf(limit = 3)
        for (n in 1..5) shelf.keep("movie:$n", "$n")
        assertThat((1..5).map { shelf.of("movie:$it", "Nosferatu").size }).containsExactly(0, 0, 1, 1, 1).inOrder()
        assertThat(files()).hasSize(3)
    }

    @Test fun `a file that has gone isn't offered`() = runBlocking<Unit> {
        val shelf = shelf()
        shelf.keep("movie:1", "one").file.delete()
        assertThat(shelf.of("movie:1", "Nosferatu")).isEmpty()
    }

    @Test fun `a list that can't be read is started again`() = runBlocking<Unit> {
        shelf().keep("movie:1", "one")
        File(folder, "index.json").writeText("[{")

        val shelf = shelf()
        assertThat(shelf.of("movie:1", "Nosferatu")).isEmpty()
        shelf.keep("movie:1", "two")
        assertThat(shelf().of("movie:1", "Nosferatu")).hasSize(1)
        assertThat(files()).hasSize(1)
    }

    @Test fun `looking leaves nothing behind`() = runBlocking<Unit> {
        assertThat(shelf().of("movie:1", "Nosferatu")).isEmpty()
        shelf().show("movie:1", null)
        assertThat(folder.exists()).isFalse()
    }
}
