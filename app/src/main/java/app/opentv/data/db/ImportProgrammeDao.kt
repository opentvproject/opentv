/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.db

import androidx.room.withTransaction
import app.opentv.data.model.Programme

/** Same transaction and replacement rules as ProgrammeDao.upsertAll, with fewer calls into SQLite. */
internal class ImportProgrammeDao(private val database: OpenTvDatabase) : ProgrammeDao by database.programmes() {
    override suspend fun upsertAll(programmes: List<Programme>) {
        if (programmes.size < ROWS) return database.programmes().upsertAll(programmes)
        database.withTransaction {
            val db = database.openHelper.writableDatabase
            val args = arrayOfNulls<Any>(ROWS * COLUMNS)
            var i = 0
            for (p in programmes) {
                args[i++] = p.id.takeUnless { it == 0L }
                args[i++] = p.feedId
                args[i++] = p.epgChannelId
                args[i++] = p.startUtcMillis
                args[i++] = p.endUtcMillis
                args[i++] = p.title
                args[i++] = p.description
                args[i++] = p.category
                args[i++] = p.season
                args[i++] = p.episode
                args[i++] = p.iconUrl
                args[i++] = p.syncStamp
                if (i == args.size) {
                    db.execSQL(INSERT, args)
                    i = 0
                }
            }
            // Keep the short tail in the same transaction without generating more SQL shapes.
            val tail = programmes.size % ROWS
            if (tail != 0) database.programmes().upsertAll(programmes.takeLast(tail))
        }
    }

    private companion object {
        // 600 parameters, within the 999 limit on older devices. A refresh keeps
        // its existing transaction size and the same points at which it can stop.
        const val ROWS = 50
        const val COLUMNS = 12
        val INSERT = """
            INSERT OR REPLACE INTO programmes
                (id, feedId, epgChannelId, startUtcMillis, endUtcMillis, title,
                 description, category, season, episode, iconUrl, syncStamp)
            VALUES
        """.trimIndent() + List(ROWS) { "(?,?,?,?,?,?,?,?,?,?,?,?)" }.joinToString(",")
    }
}
