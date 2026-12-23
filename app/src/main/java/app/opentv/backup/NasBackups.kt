/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.backup

import app.opentv.core.AppSettings
import app.opentv.recording.Nas
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Backups on the network share that is set up for recordings: `<folder>/OpenTV/backups`, where every
 * device that has the share set up finds those of the others.
 */
class NasBackups(private val settings: AppSettings) {
    private val config = Nas.config(settings)

    val isSetUp: Boolean get() = config != null

    /** Saves [text], made on [device] at [nowMillis], and returns the name it is there under. */
    suspend fun save(text: String, device: String, nowMillis: Long): String = withContext(Dispatchers.IO) {
        fileName(device, nowMillis).also { Nas.writeText(settings, locator(it), text) }
    }

    /** The names of those that are there, the newest first. */
    suspend fun list(): List<String> = withContext(Dispatchers.IO) {
        config?.let { Nas.list(it, FOLDER) }.orEmpty().filter(BackupFallback::isBackupName).sortedDescending()
    }

    /** Throws a [BackupException] if [name] is none, and something else if it can't be read. */
    suspend fun read(name: String): BackupFile = withContext(Dispatchers.IO) {
        BackupCodec.decode(Nas.readText(settings, locator(name)))
    }

    private fun locator(name: String) = checkNotNull(config).locator("$FOLDER/$name")

    companion object {
        private const val FOLDER = "OpenTV/backups"

        /** With the time in it, so that a later one never takes the place of one that was good. */
        fun fileName(device: String, nowMillis: Long): String {
            // Not what a share refuses in a file's name.
            val from = device.map { if (it.isLetterOrDigit() || it in " -_()") it else ' ' }.joinToString("").trim().replace(Regex(" +"), " ").take(40)
            val at = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.ROOT).format(Date(nowMillis))
            return "opentv-backup-$at" + (if (from.isEmpty()) "" else " $from") + ".json"
        }
    }
}
