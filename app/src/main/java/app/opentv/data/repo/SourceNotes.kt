/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import android.util.Log
import java.io.File
import java.io.IOException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * What the app remembers about each provider of one sort from one visit to the next, in one small
 * file per provider. It means nothing without that provider and this device's own rows, so it isn't
 * part of a backup.
 */
open class SourceNotes<N : Any>(private val folder: File, private val serializer: KSerializer<N>, private val blank: N) {

    private val kept = HashMap<Long, N>()

    fun of(sourceId: Long): N = synchronized(kept) { kept.getOrPut(sourceId) { read(sourceId) } }

    fun change(sourceId: Long, change: (N) -> N) = synchronized(kept) {
        val before = of(sourceId)
        val after = change(before)
        if (after != before) {
            kept[sourceId] = after
            write(sourceId, after)
        }
    }

    fun forget(sourceId: Long) = synchronized(kept) {
        kept.remove(sourceId)
        file(sourceId).delete()
        Unit
    }

    private fun file(sourceId: Long) = File(folder, "$sourceId.json")

    /** A note that can't be read is no note. */
    private fun read(sourceId: Long): N = try {
        file(sourceId).takeIf { it.isFile }?.let { json.decodeFromString(serializer, it.readText()) } ?: blank
    } catch (e: IOException) {
        blank
    } catch (e: SerializationException) {
        blank
    }

    private fun write(sourceId: Long, note: N) {
        try {
            folder.mkdirs()
            // In two steps, so that a box switched off at the wall is left with the old note or the
            // new one, and not with half of either.
            val fresh = File(folder, "$sourceId.new")
            fresh.writeText(json.encodeToString(serializer, note))
            if (!fresh.renameTo(file(sourceId))) throw IOException("rename failed")
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't keep the note about provider $sourceId: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "SourceNotes"
        val json = Json { ignoreUnknownKeys = true }
    }
}
