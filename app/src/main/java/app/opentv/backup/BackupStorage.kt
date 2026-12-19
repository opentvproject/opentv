/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.backup

import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import app.opentv.core.hasRealActivityHandler
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The rules for backing up on a device with no system file picker — many Android TV boxes ship
 * without DocumentsUI, so "Save backup" and "Choose a backup" have nothing to open (#120). Kept
 * free of Android types so it can be unit-tested.
 */
object BackupFallback {
    const val MIME = "application/json"

    /** The sub-folder of Download, and the name of the app-specific folder. */
    const val FOLDER = "OpenTV"
    const val APP_FOLDER = "Backups"

    enum class Location {
        /** Download/OpenTV, through MediaStore: no permission needed on Android 10+. */
        DOWNLOADS,

        /** Android/data/app.opentv/files/Backups: no permission needed, removed on uninstall. */
        APP_FOLDER,

        /** Inside the app's private storage, when there is no shared storage at all. */
        PRIVATE,

        /**
         * A USB stick or SD card: Android/data/app.opentv/files/Backups on that volume. Writable
         * with no permission; Android may clear it when OpenTV is uninstalled.
         */
        USB,
    }

    /**
     * Where a picker-less save goes. Writing to the public Download folder before Android 10
     * needs the storage permission, which OpenTV doesn't ask for; its own folder on shared storage
     * needs none and a file manager or USB copy can still reach it.
     */
    fun locationFor(sdkInt: Int, appFolderAvailable: Boolean): Location = when {
        sdkInt >= 29 -> Location.DOWNLOADS
        appFolderAvailable -> Location.APP_FOLDER
        else -> Location.PRIVATE
    }

    /** The name the picker suggests too: `opentv-backup-2026-12-19.json`. */
    fun fileName(nowMillis: Long, locale: Locale = Locale.ROOT): String =
        "opentv-backup-${SimpleDateFormat("yyyy-MM-dd", locale).format(Date(nowMillis))}.json"

    /** [name], or `name-2.json`, `name-3.json`… if a file of that name is already there. */
    fun uniqueName(name: String, taken: Set<String>): String {
        val lower = taken.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        if (name.lowercase(Locale.ROOT) !in lower) return name
        val stem = name.removeSuffix(".json")
        var n = 2
        while ("$stem-$n.json".lowercase(Locale.ROOT) in lower) n++
        return "$stem-$n.json"
    }

    /**
     * Whether a file looks like one of OpenTV's backups, including names Android or the user
     * changed a little (`opentv-backup-2026-12-19 (1).json`).
     */
    fun isBackupName(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.startsWith("opentv-backup") && lower.endsWith(".json")
    }
}

/** A backup OpenTV can see without a picker. [uri] is a `content://` or `file://` address. */
data class StoredBackup(
    val uri: Uri,
    val name: String,
    val modifiedMillis: Long,
    val sizeBytes: Long,
    val location: BackupFallback.Location,
)

/** A removable volume (USB stick, SD card) OpenTV can write to; [label] is null when Android has none. */
data class UsbVolume(val dir: File, val label: String?)

/** Where a picker-less save landed: [where] is the path to show the viewer. */
data class SavedBackup(val uri: Uri, val name: String, val where: String, val location: BackupFallback.Location)

/**
 * Saves and finds backups without the system file picker. No storage permission is used: Android
 * 10+ writes to Download/OpenTV through MediaStore; older versions use OpenTV's own folder on
 * shared storage.
 */
class BackupStorage(private val context: Context, private val sdkInt: Int = Build.VERSION.SDK_INT) {

    private fun appFolder(): File? {
        val dir = runCatching { context.getExternalFilesDir(BackupFallback.APP_FOLDER) }.getOrNull() ?: return null
        val mounted = runCatching { Environment.getExternalStorageState(dir) == Environment.MEDIA_MOUNTED }.getOrDefault(false)
        return if (mounted && (dir.isDirectory || dir.mkdirs())) dir else null
    }

    private fun privateFolder(): File = File(context.filesDir, "backups").apply { mkdirs() }

    /**
     * USB sticks and SD cards mounted now. `getExternalFilesDirs` lists OpenTV's folder on every
     * volume; the first is the built-in one, the rest are removable and need no permission.
     */
    fun usbVolumes(): List<UsbVolume> {
        val dirs = runCatching { context.getExternalFilesDirs(null).toList() }.getOrDefault(emptyList())
        return dirs.drop(1).filterNotNull().filter { dir ->
            runCatching {
                Environment.getExternalStorageState(dir) == Environment.MEDIA_MOUNTED &&
                    Environment.isExternalStorageRemovable(dir)
            }.getOrDefault(false)
        }.map { dir ->
            val label = if (sdkInt >= 24) {
                runCatching {
                    context.getSystemService(StorageManager::class.java)?.getStorageVolume(dir)?.getDescription(context)
                }.getOrNull()?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            UsbVolume(dir, label)
        }
    }

    /** The folder a viewer can copy a backup into for OpenTV to find, shown in the restore list. */
    fun dropFolderPath(): String = (appFolder() ?: privateFolder()).absolutePath

    /** Whether the device has a system picker for saving ([create]) or opening a backup. */
    fun hasPicker(create: Boolean): Boolean = context.hasRealActivityHandler(pickerIntent(create))

    /** Saves to [usb] when given, otherwise to the device's own fallback place. */
    suspend fun save(name: String, bytes: ByteArray, usb: UsbVolume? = null): SavedBackup = withContext(Dispatchers.IO) {
        if (usb != null) {
            val dir = File(usb.dir, BackupFallback.APP_FOLDER).apply { mkdirs() }
            return@withContext saveToFolder(dir, name, bytes, BackupFallback.Location.USB)
        }
        val appFolder = appFolder()
        when (BackupFallback.locationFor(sdkInt, appFolder != null)) {
            BackupFallback.Location.DOWNLOADS -> saveToDownloads(name, bytes)
            BackupFallback.Location.APP_FOLDER -> saveToFolder(appFolder!!, name, bytes, BackupFallback.Location.APP_FOLDER)
            BackupFallback.Location.PRIVATE, BackupFallback.Location.USB ->
                saveToFolder(privateFolder(), name, bytes, BackupFallback.Location.PRIVATE)
        }
    }

    private fun saveToFolder(dir: File, name: String, bytes: ByteArray, location: BackupFallback.Location): SavedBackup {
        val finalName = BackupFallback.uniqueName(name, dir.list()?.toSet().orEmpty())
        val target = File(dir, finalName)
        val partial = File(dir, "$finalName.partial")
        partial.writeBytes(bytes)
        if (!partial.renameTo(target)) {
            partial.delete()
            throw IOException("Could not write $target")
        }
        return SavedBackup(Uri.fromFile(target), finalName, target.absolutePath, location)
    }

    @RequiresApi(29)
    private fun saveToDownloads(name: String, bytes: ByteArray): SavedBackup {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, BackupFallback.MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/${BackupFallback.FOLDER}")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(downloads(), values) ?: throw IOException("MediaStore refused the backup")
        try {
            resolver.openOutputStream(uri, "w")?.use { it.write(bytes) } ?: throw IOException("No stream for $uri")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        // MediaStore renames on a clash ("… (1).json"), so show the name it actually used.
        val actual = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: name
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath
        return SavedBackup(uri, actual, "$root/${BackupFallback.FOLDER}/$actual", BackupFallback.Location.DOWNLOADS)
    }

    @RequiresApi(29)
    private fun downloads(): Uri = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    /** Every backup OpenTV can see without a picker, newest first. */
    suspend fun list(): List<StoredBackup> = withContext(Dispatchers.IO) {
        val found = ArrayList<StoredBackup>()
        if (sdkInt >= 29) runCatching { found += listDownloads() }
        appFolder()?.let { found += listFolder(it, BackupFallback.Location.APP_FOLDER) }
        found += listFolder(privateFolder(), BackupFallback.Location.PRIVATE)
        usbVolumes().forEach { found += listFolder(File(it.dir, BackupFallback.APP_FOLDER), BackupFallback.Location.USB) }
        found.sortedByDescending { it.modifiedMillis }
    }

    private fun listFolder(dir: File, location: BackupFallback.Location): List<StoredBackup> =
        dir.listFiles().orEmpty()
            .filter { it.isFile && BackupFallback.isBackupName(it.name) }
            .map { StoredBackup(Uri.fromFile(it), it.name, it.lastModified(), it.length(), location) }

    /**
     * Backups in Download that this install of OpenTV saved. Without a storage permission Android
     * only shows an app the files it wrote itself.
     */
    @RequiresApi(29)
    private fun listDownloads(): List<StoredBackup> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE,
        )
        val out = ArrayList<StoredBackup>()
        context.contentResolver.query(
            downloads(),
            projection,
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf("opentv-backup%"),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (!BackupFallback.isBackupName(name)) continue
                out += StoredBackup(
                    uri = ContentUris.withAppendedId(downloads(), c.getLong(0)),
                    name = name,
                    modifiedMillis = c.getLong(2) * 1000L,
                    sizeBytes = c.getLong(3),
                    location = BackupFallback.Location.DOWNLOADS,
                )
            }
        }
        return out
    }

    suspend fun delete(backup: StoredBackup): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            if (backup.uri.scheme == "file") File(backup.uri.path!!).delete()
            else context.contentResolver.delete(backup.uri, null, null) > 0
        }.getOrDefault(false)
    }

    /**
     * A share sheet for a saved backup, or null when nothing on the device can receive it. The
     * file is copied into OpenTV's private cache and handed out through its FileProvider, so the
     * receiving app gets read access to that one copy only. Earlier copies are cleared first.
     */
    suspend fun shareIntent(uri: Uri, name: String): Intent? = withContext(Dispatchers.IO) {
        val probe = Intent(Intent.ACTION_SEND).setType(BackupFallback.MIME)
        if (!context.hasRealActivityHandler(probe)) return@withContext null
        val dir = File(context.cacheDir, SHARE_DIR)
        dir.listFiles()?.forEach { it.delete() }
        dir.mkdirs()
        val copy = File(dir, name)
        context.contentResolver.openInputStream(uri)?.use { input -> copy.outputStream().use { input.copyTo(it) } }
            ?: return@withContext null
        val shared = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", copy)
        val send = Intent(Intent.ACTION_SEND)
            .setType(BackupFallback.MIME)
            .putExtra(Intent.EXTRA_STREAM, shared)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(name, shared)
        Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** Whether a share target exists at all, to decide whether to show Share. */
    fun canShare(): Boolean = context.hasRealActivityHandler(Intent(Intent.ACTION_SEND).setType(BackupFallback.MIME))

    /** Removes shared copies left in the cache. */
    fun clearShareCopies() {
        File(context.cacheDir, SHARE_DIR).listFiles()?.forEach { it.delete() }
    }

    companion object {
        const val SHARE_DIR = "backup-share"

        fun pickerIntent(create: Boolean): Intent =
            Intent(if (create) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(if (create) BackupFallback.MIME else "*/*")
    }
}
