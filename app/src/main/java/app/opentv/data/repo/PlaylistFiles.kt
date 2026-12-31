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
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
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
                Uri.fromFile(keep(name.replace('/', '_')) { resolver.openInputStream(chosen)!! }).toString()
            }
        }.getOrNull()
    }

    /**
     * A file in [folder] with what [content] has in it: called [name], or "name (2)" and so on where another one has
     * that name. Providers like to call theirs all the same, and what was chosen can be the very file that is there.
     */
    private fun keep(name: String, content: () -> InputStream): File {
        val folder = folder().apply { mkdirs() }
        val fresh = File.createTempFile("playlist", null, folder)
        try {
            content().use { from -> fresh.outputStream().use { from.copyTo(it) } }
            val ending = name.substringAfterLast('.', "").let { if (it.isEmpty()) it else ".$it" }
            val place = generateSequence(1) { it + 1 }
                .map { File(folder, if (it == 1) name else "${name.removeSuffix(ending)} ($it)$ending") }
                .first { !it.exists() || same(it, fresh) }
            if (!place.exists() && !fresh.renameTo(place)) throw IOException("${place.name} can't be written")
            return place
        } finally {
            fresh.delete()
        }
    }

    private fun same(one: File, other: File) = one.length() == other.length() && digest(one).contentEquals(digest(other))

    private fun digest(file: File): ByteArray =
        MessageDigest.getInstance("SHA-256").apply { file.forEachBlock { block, read -> update(block, 0, read) } }.digest()

    /** Opens what [addressOf] gave the address of. Throws if it is gone, or Android won't have it opened any more. */
    fun open(address: String): InputStream =
        context.contentResolver.openInputStream(Uri.parse(address.trim().substringBefore('#'))) ?: throw FileNotFoundException(address)

    private companion object {
        val ENDINGS = setOf("m3u", "m3u8")

        /** A folder or two of one's own, but not through everything that was ever downloaded. */
        const val DEPTH = 3
    }
}
