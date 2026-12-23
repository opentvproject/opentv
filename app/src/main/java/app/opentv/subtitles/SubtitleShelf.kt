/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import android.util.Log
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

/** A subtitle file kept on this device for a film or episode. */
data class KeptSubtitle(
    val file: File,
    val mimeType: String,
    /** What the list of tracks calls it. */
    val label: String,
    /** In OpenSubtitles' code, where that is known. */
    val language: String?,
    /** Its number at OpenSubtitles. Null for one the viewer brought along. */
    val fileId: Long?,
    /** Whether it was on when the title was last watched. */
    val shown: Boolean,
)

/**
 * The subtitle files the viewer added, kept with the title they were added to, so that carrying on
 * with a film tomorrow doesn't mean looking for them again (or spending another of the few downloads
 * OpenSubtitles allows in a day).
 *
 * [name] in all of these is what the title is called. A row number alone could stand for another film
 * one day, after a backup has been restored.
 */
class SubtitleShelf(private val folder: File, private val limit: Int = 200) {

    @Serializable
    private data class Entry(
        val key: String,
        val name: String,
        val file: String,
        val mimeType: String,
        val label: String,
        val language: String? = null,
        val fileId: Long? = null,
        val shown: Boolean = true,
    )

    private val lock = Mutex()
    private var known: List<Entry>? = null
    private val index = File(folder, "index.json")

    /** Everything kept for a title, the latest first. */
    suspend fun of(mediaKey: String, name: String): List<KeptSubtitle> = change { entries ->
        entries to entries.filter { it.key == mediaKey && it.name == name }.map { it.kept() }.filter { it.file.length() > 0 }
    }

    /** Keeps [content] for a title and has it on from now on. */
    suspend fun keep(
        mediaKey: String,
        name: String,
        content: ByteArray,
        extension: String,
        mimeType: String,
        label: String,
        language: String? = null,
        fileId: Long? = null,
    ): KeptSubtitle = change { entries ->
        folder.mkdirs()
        val entry = Entry(mediaKey, name, "${UUID.randomUUID()}.$extension", mimeType, label, language, fileId)
        File(folder, entry.file).writeBytes(content)
        val others = entries.filterNot { it.key == mediaKey && (it.name != name || (fileId != null && it.fileId == fileId)) }
        val all = listOf(entry) + others.map { if (it.key == mediaKey) it.copy(shown = false) else it }
        all.take(limit) to entry.kept()
    }

    /** Remembers that [file] is the one that is on for a title, or that none of them is. */
    suspend fun show(mediaKey: String, file: File?) = change { entries ->
        entries.map { if (it.key == mediaKey) it.copy(shown = it.file == file?.name) else it } to Unit
    }

    /** Runs one [step] at a time over the list, and writes down what it makes of it. */
    private suspend fun <T> change(step: (List<Entry>) -> Pair<List<Entry>, T>): T = withContext(Dispatchers.IO) {
        lock.withLock {
            val before = known ?: read().also { known = it }
            val (after, result) = step(before)
            if (after != before) {
                write(after)
                known = after
                val names = after.mapTo(HashSet()) { it.file }
                before.filter { it.file !in names }.forEach { File(folder, it.file).delete() }
            }
            result
        }
    }

    private fun read(): List<Entry> =
        if (!index.exists()) emptyList()
        else runCatching { json.decodeFromString(serializer<List<Entry>>(), index.readText()) }.getOrElse {
            Log.w(TAG, "The list of kept subtitles can't be read; starting a new one", it)
            folder.listFiles()?.forEach { file -> file.delete() }
            emptyList()
        }

    private fun write(entries: List<Entry>) {
        folder.mkdirs()
        // Written beside it and then put in its place, so a power cut leaves the old list or the new one.
        val new = File(folder, "index.new")
        new.writeText(json.encodeToString(serializer<List<Entry>>(), entries))
        if (!new.renameTo(index)) index.writeText(new.readText())
    }

    private fun Entry.kept() = KeptSubtitle(File(folder, file), mimeType, label, language, fileId, shown)

    private companion object {
        const val TAG = "SubtitleShelf"
        val json = Json { ignoreUnknownKeys = true }
    }
}
