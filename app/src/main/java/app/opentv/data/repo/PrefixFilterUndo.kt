/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import java.io.File

/**
 * Remembers what the last "Hide by prefix" run changed, so it can be undone. Only the last run is kept:
 * saving replaces the file, and undoing deletes it.
 *
 * It is a plain file, not a settings entry or a table. SharedPreferences are read whole into memory at
 * startup, and thousands of ids would sit there for the life of the app; a Room table would need a schema
 * migration for a few kilobytes. A file is read only when this screen opens.
 *
 * Format: one line of comma-separated channel ids, then one category key per line.
 */
class PrefixFilterUndo(private val file: File) {

    data class Record(val channelIds: List<Long>, val categoryKeys: List<String>) {
        val isEmpty: Boolean get() = channelIds.isEmpty() && categoryKeys.isEmpty()
    }

    /**
     * Writes [record] in place of any earlier one. False when it could not be written (a full disk is
     * common on TV sticks): the caller must then not make the change, since it could not be undone.
     */
    fun save(record: Record): Boolean {
        if (record.isEmpty) return true
        // Write beside the target and rename, so a crash mid-write leaves the previous record intact
        // rather than a half-written one.
        val tmp = File(file.parentFile, file.name + ".tmp")
        val written = runCatching {
            tmp.bufferedWriter().use { out ->
                out.write(record.channelIds.joinToString(","))
                out.newLine()
                // A key holding a line break would corrupt the format. Provider category ids don't, but if
                // one did, that category is simply not switched back on by the undo.
                record.categoryKeys.filter { '\n' !in it && '\r' !in it }.forEach { out.write(it); out.newLine() }
            }
        }.isSuccess
        if (written && (tmp.renameTo(file) || (file.delete() && tmp.renameTo(file)))) return true
        tmp.delete()
        return false
    }

    /** The saved record, or null if there is none or the file can't be read. */
    fun load(): Record? = runCatching {
        if (!file.exists()) return null
        val lines = file.readLines()
        val ids = lines.firstOrNull().orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() }
        val keys = lines.drop(1).filter { it.isNotEmpty() }
        Record(ids, keys).takeUnless { it.isEmpty }
    }.getOrNull()

    fun clear() {
        file.delete()
    }

    companion object {
        /**
         * The record written before a run touches anything, so a run cut short can still be undone. It
         * leaves out what was already so before the run: a channel already hidden and a category already
         * switched off were not this run's doing, and an Undo must not show or switch them on. If the
         * record of what the run really did ([applied]) can't be written afterwards, this one stays, and
         * at worst it lists a category the run spared, which is on anyway.
         */
        fun planned(plan: PrefixFilter.Plan, hiddenBefore: Set<Long>, offBefore: Set<String>): Record =
            Record(
                plan.channels.map { it.id }.filter { it !in hiddenBefore },
                plan.categoryKeys.filter { it !in offBefore },
            )

        /**
         * What a run really did: every channel in [planned] was hidden, but only the categories found
         * still empty after the hide ([stillEmpty]) were switched off; the rest were spared because a
         * channel arrived in them since the review.
         */
        fun applied(planned: Record, stillEmpty: Collection<String>): Record {
            val empty = stillEmpty.toSet()
            return planned.copy(categoryKeys = planned.categoryKeys.filter { it in empty })
        }
    }
}
