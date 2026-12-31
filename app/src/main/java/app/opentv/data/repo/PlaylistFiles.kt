/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import app.opentv.backup.BackupStorage
import app.opentv.core.hasRealActivityHandler
import java.io.File
import java.io.InputStream
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The playlists that lie on the device itself, for choosing one instead of typing its path with a remote (#254).
 * One in OpenTV's own folder goes by its path; one from anywhere else by the address the system's file picker
 * gives it, which Android opens for OpenTV again later on. Either way a refresh reads the file as it is by then.
 */
class PlaylistFiles(private val context: Context) {

    /** Where a computer, adb or a file manager can put a playlist for OpenTV to find. It needs no permission. */
    fun folder(): File = runCatching { context.getExternalFilesDir(null) }.getOrNull() ?: context.filesDir

    /** The playlists in there, and in the same folder on every stick and card. The newest is first. */
    suspend fun list(): List<File> = withContext(Dispatchers.IO) {
        val folders = runCatching { context.getExternalFilesDirs(null).filterNotNull() }.getOrDefault(emptyList())
        (folders + folder()).distinct()
            .flatMap { folder -> folder.walk().maxDepth(DEPTH).filter { it.isFile && it.extension.lowercase(Locale.ROOT) in ENDINGS } }
            .sortedByDescending { it.lastModified() }
    }

    /** Plenty of TV boxes come without the system's file picker. */
    fun hasPicker(): Boolean = context.hasRealActivityHandler(BackupStorage.pickerIntent(create = false))

    /** The address to keep of what was [chosen] with the picker, or null if there is no reading it. */
    suspend fun addressOf(chosen: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val name = resolver.query(chosen, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?: Uri.decode(chosen.toString()).substringAfterLast('/')
            try {
                resolver.takePersistableUriPermission(chosen, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                // Some addresses are only a number, and it is the name that says which file this is.
                "$chosen#${Uri.encode(name)}"
            } catch (_: SecurityException) {
                // Only lent, until OpenTV closes. So it keeps a copy.
                val copy = File(folder(), name.replace('/', '_'))
                resolver.openInputStream(chosen)!!.use { from -> copy.outputStream().use { from.copyTo(it) } }
                Uri.fromFile(copy).toString()
            }
        }.getOrNull()
    }

    /** Opens what [addressOf] gave the address of. Throws if it is gone, or Android won't have it opened any more. */
    fun open(address: String): InputStream =
        context.contentResolver.openInputStream(Uri.parse(address.trim().substringBefore('#'))) ?: throw java.io.FileNotFoundException(address)

    private companion object {
        val ENDINGS = setOf("m3u", "m3u8")

        /** A folder or two of one's own, but not through everything that was ever downloaded. */
        const val DEPTH = 3
    }
}
