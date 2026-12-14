/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Category
import app.opentv.data.model.StreamKind
import app.opentv.data.repo.PrefixFilter
import app.opentv.data.repo.PrefixFilterUndo
import app.opentv.data.repo.PrefixRow
import app.opentv.data.repo.PrefixFilterUndo.Record
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PrefixFilterUndoTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun undo(): PrefixFilterUndo = PrefixFilterUndo(File(tmp.root, "undo.txt"))

    @Test
    fun `round trips channel ids and category keys`() {
        val undo = undo()
        undo.save(Record(listOf(3L, 7L, 90_000_000_000L), listOf("1|a", "2|b c")))

        val loaded = undo.load()

        assertThat(loaded?.channelIds).containsExactly(3L, 7L, 90_000_000_000L).inOrder()
        assertThat(loaded?.categoryKeys).containsExactly("1|a", "2|b c").inOrder()
    }

    @Test
    fun `keeps only the last record`() {
        val undo = undo()
        undo.save(Record(listOf(1L, 2L), listOf("1|a")))
        undo.save(Record(listOf(9L), emptyList()))

        assertThat(undo.load()).isEqualTo(Record(listOf(9L), emptyList()))
    }

    @Test
    fun `channels only and categories only both load`() {
        val undo = undo()
        undo.save(Record(emptyList(), listOf("1|a")))

        assertThat(undo.load()).isEqualTo(Record(emptyList(), listOf("1|a")))
    }

    @Test
    fun `nothing saved loads as null and an empty record is not saved`() {
        val undo = undo()
        assertThat(undo.load()).isNull()

        undo.save(Record(emptyList(), emptyList()))

        assertThat(undo.load()).isNull()
    }

    @Test
    fun `clear removes the record`() {
        val undo = undo()
        undo.save(Record(listOf(1L), emptyList()))

        undo.clear()

        assertThat(undo.load()).isNull()
    }

    @Test
    fun `a category key with a line break is dropped rather than corrupting the file`() {
        val undo = undo()
        undo.save(Record(listOf(1L), listOf("1|bad\nkey", "1|good")))

        assertThat(undo.load()?.categoryKeys).containsExactly("1|good")
    }

    @Test
    fun `a record that cannot be written reports false instead of throwing`() {
        // A folder that doesn't exist stands in for a full or read-only disk: the write fails either way.
        val undo = PrefixFilterUndo(File(tmp.root, "missing/undo.txt"))

        assertThat(undo.save(Record(listOf(1L), listOf("1|a")))).isFalse()
        assertThat(undo.load()).isNull()
        assertThat(File(tmp.root, "missing").exists()).isFalse()
    }

    @Test
    fun `a written record reports true`() {
        assertThat(undo().save(Record(listOf(1L), emptyList()))).isTrue()
    }

    @Test
    fun `a damaged file loads as what can be read, never throws`() {
        val file = File(tmp.root, "undo.txt")
        file.writeText("1,x,3\n\n1|a\n")

        val loaded = PrefixFilterUndo(file).load()

        assertThat(loaded?.channelIds).containsExactly(1L, 3L).inOrder()
        assertThat(loaded?.categoryKeys).containsExactly("1|a")
    }

    // --- What a run records: planned before the hide, rewritten with what it really did ------------

    private fun row(id: Long, category: String) =
        PrefixRow(id, sourceId = 1, categoryId = category, name = "US| C$id", displayName = "C$id", hidden = false)

    private fun cat(id: String) = Category(id = id, sourceId = 1, name = id, kind = StreamKind.LIVE)

    private val plan = PrefixFilter.Plan(
        channels = listOf(row(1, "a"), row(2, "a"), row(3, "b"), row(4, "c")),
        categories = listOf(cat("a"), cat("b"), cat("c")),
        countByCode = mapOf("US" to 4),
    )

    @Test
    fun `the planned record leaves out channels already hidden and categories already off`() {
        // Channel 2 and category b were hidden / switched off by hand since the review. Undo must not
        // bring them back: this run did not hide them.
        val planned = PrefixFilterUndo.planned(plan, hiddenBefore = setOf(2L), offBefore = setOf("1|b"))

        assertThat(planned.channelIds).containsExactly(1L, 3L, 4L).inOrder()
        assertThat(planned.categoryKeys).containsExactly("1|a", "1|c").inOrder()
    }

    @Test
    fun `the applied record lists only the categories really switched off`() {
        val planned = PrefixFilterUndo.planned(plan, hiddenBefore = emptySet(), offBefore = emptySet())

        // Category c gained a channel during the review, so it was spared.
        val applied = PrefixFilterUndo.applied(planned, stillEmpty = listOf("1|a", "1|b"))

        assertThat(applied.channelIds).containsExactly(1L, 2L, 3L, 4L).inOrder()
        assertThat(applied.categoryKeys).containsExactly("1|a", "1|b").inOrder()
    }

    @Test
    fun `a category off before the run is not reported even if found empty`() {
        val planned = PrefixFilterUndo.planned(plan, hiddenBefore = emptySet(), offBefore = setOf("1|a"))

        val applied = PrefixFilterUndo.applied(planned, stillEmpty = listOf("1|a", "1|b", "1|c"))

        assertThat(applied.categoryKeys).containsExactly("1|b", "1|c").inOrder()
    }

    @Test
    fun `the applied record replaces the planned one`() {
        val undo = undo()
        val planned = PrefixFilterUndo.planned(plan, hiddenBefore = emptySet(), offBefore = setOf("1|c"))
        undo.save(planned)
        // Before the rewrite (or if it fails), the record on disk never holds a category that was off.
        assertThat(undo.load()?.categoryKeys).containsExactly("1|a", "1|b").inOrder()

        undo.save(PrefixFilterUndo.applied(planned, stillEmpty = listOf("1|a")))

        assertThat(undo.load()).isEqualTo(Record(listOf(1L, 2L, 3L, 4L), listOf("1|a")))
    }
}
