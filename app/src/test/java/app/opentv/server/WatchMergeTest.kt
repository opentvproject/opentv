/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.model.PlaybackPosition
import app.opentv.data.remote.server.ServerWatch
import app.opentv.data.repo.server.ServerNotes
import app.opentv.data.repo.server.WatchMerge
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Who is right about how far the viewer got: this device, or the server. */
class WatchMergeTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val key = "movie:1"
    private val hour = 3_600_000L

    private fun here(position: Long, at: Long, length: Long = hour) = PlaybackPosition(3, key, position, length, at)

    private fun server(position: Long = 0, played: Boolean = false, at: Long = 0) = ServerWatch("film", position, hour, played, at)

    private fun settle(here: PlaybackPosition?, server: ServerWatch?, note: ServerNotes.Note = ServerNotes.Note()) =
        WatchMerge.settle(3, mapOf("film" to key), listOfNotNull(server), listOfNotNull(here).associateBy { it.mediaKey }, note)

    private fun WatchMerge.Outcome.isNothing() = save.isEmpty() && forget.isEmpty() && tell.isEmpty()

    @Test
    fun `what was watched elsewhere is taken over`() {
        assertThat(settle(null, server(600_000, at = 50)).save).containsExactly(here(600_000, at = 50))
        assertThat(settle(null, server(played = true, at = 50)).save).containsExactly(PlaybackPosition.watched(3, key, 50))
        // A second viewing of something watched before is where they are now.
        assertThat(settle(null, server(600_000, played = true, at = 50)).save).containsExactly(here(600_000, at = 50))
        assertThat(settle(null, server()).isNothing()).isTrue()
        assertThat(settle(null, null).isNothing()).isTrue()
    }

    @Test
    fun `the later of the two counts`() {
        assertThat(settle(here(600_000, at = 40), server(900_000, at = 50)).save).containsExactly(here(900_000, at = 50))
        assertThat(settle(here(600_000, at = 60), server(900_000, at = 50)).isNothing()).isTrue()
        assertThat(settle(here(600_000, at = 40), server(played = true, at = 50)).save.single().isFinished).isTrue()
        // A server that doesn't say when can't be later.
        assertThat(settle(here(600_000, at = 40), server(played = true)).isNothing()).isTrue()
    }

    @Test
    fun `the same place isn't written again`() {
        assertThat(settle(here(600_000, at = 40), server(602_000, at = 50)).isNothing()).isTrue()
        assertThat(settle(PlaybackPosition.watched(3, key, 40), server(played = true, at = 50)).isNothing()).isTrue()
        assertThat(settle(here(hour - 1, at = 40), server(played = true, at = 50)).isNothing()).isTrue()
    }

    @Test
    fun `a tick goes when it was taken away on another device, and only then`() {
        val ticked = PlaybackPosition.watched(3, key, 40)
        assertThat(settle(ticked, null, ServerNotes.Note(played = setOf("film"))).forget).containsExactly(key)
        // The server never had it: it was watched here before the server was added, say.
        assertThat(settle(ticked, null).isNothing()).isTrue()
        // Half a film isn't a tick.
        assertThat(settle(here(600_000, at = 40), null, ServerNotes.Note(played = setOf("film"))).isNothing()).isTrue()
    }

    @Test
    fun `what the server couldn't be told goes to the server, whatever it says itself`() {
        val untold = ServerNotes.Note(played = setOf("film"), untold = setOf(key))
        val left = here(600_000, at = 40)
        val outcome = settle(left, server(900_000, at = 50), untold)
        assertThat(outcome.tell).containsExactly("film", left)
        assertThat(outcome.save).isEmpty()
        // A tick taken away here is one that is gone, and that has to be told as well.
        assertThat(settle(null, server(played = true, at = 50), untold).tell).containsExactly("film", null)
        assertThat(settle(null, server(played = true, at = 50), untold).save).isEmpty()
    }

    // ---- The notes ----

    @Test
    fun `notes are there the next time the app runs`() {
        val notes = ServerNotes(folder.root)
        assertThat(notes.of(7)).isEqualTo(ServerNotes.Note())
        notes.change(7) { it.copy(profileId = 3, played = setOf("a"), untold = setOf(key)) }
        notes.change(8) { it.copy(profileId = 4) }

        val later = ServerNotes(folder.root)
        assertThat(later.of(7)).isEqualTo(ServerNotes.Note(3, setOf("a"), setOf(key)))
        assertThat(later.of(8).profileId).isEqualTo(4)
        later.forget(7)
        assertThat(later.of(7)).isEqualTo(ServerNotes.Note())
        assertThat(ServerNotes(folder.root).of(7)).isEqualTo(ServerNotes.Note())
        assertThat(ServerNotes(folder.root).of(8).profileId).isEqualTo(4)
    }

    @Test
    fun `a note that is damaged or can't be written is not the end of the app`() {
        File(folder.root, "7.json").writeText("""{"profileId":3,"pla""")
        assertThat(ServerNotes(folder.root).of(7)).isEqualTo(ServerNotes.Note())

        val nowhere = ServerNotes(File(folder.newFile("a file"), "servers"))
        nowhere.change(7) { it.copy(profileId = 3) }
        assertThat(nowhere.of(7).profileId).isEqualTo(3)
    }
}
