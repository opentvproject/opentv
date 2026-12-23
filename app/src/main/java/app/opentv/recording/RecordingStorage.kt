/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.OsConstants
import androidx.documentfile.provider.DocumentFile
import app.opentv.R
import app.opentv.core.AppSettings
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Where a recording's bytes go — and how to read the size back and delete it — hidden behind one
 * small surface so the engine, library and playback don't care whether a recording lives on the
 * box's internal storage, on a NAS over SMB or NFS, or on a plugged-in USB / external drive.
 *
 * ## Three shapes of locator
 * A recording's `filePath` (its stored locator) is one of:
 *  - an absolute filesystem path — an INTERNAL recording, played back via a `file://` URI;
 *  - an `smb://…` or `nfs://…` locator — a NAS recording, read back from there ([Nas]);
 *  - a `content://…` document URI — a USB recording written through the Storage Access Framework.
 *
 * USB is special because SAF only assigns a document's `content://` URI when the file is actually
 * created. So a USB recording is planned with a [USB_PLACEHOLDER_PREFIX]`filename` marker; when the
 * capture opens its sink the document is created, and the sink reports the real `content://` URI
 * back (via [Sink.resolvedLocator]) for the caller to persist onto the row.
 */
object RecordingStorage {

    /** Marker locator for a USB recording that hasn't been created (and given a URI) yet. */
    private const val USB_PLACEHOLDER_PREFIX = "usb://"

    /** The place that a recording or a download goes to has failed for good. Asking the provider again won't help. */
    class Failure(message: String?, cause: Throwable) : Exception(message ?: cause.javaClass.simpleName, cause)

    /** An opened destination the capture writes to, plus how to close it. */
    class Sink(
        private val context: Context,
        private val output: OutputStream,
        /**
         * The real locator the bytes are going to when it differs from the planned one — for USB,
         * where the `content://` document URI is known only once the file is created, and where another
         * file had the planned name. The capture persists this onto the recording row so playback and
         * delete can find the file.
         */
        val resolvedLocator: String? = null,
        private val closer: () -> Unit,
    ) {
        private var failure: Failure? = null

        /** Throws a [Failure], and nothing else. */
        fun write(bytes: ByteArray, offset: Int, length: Int) = trying { output.write(bytes, offset, length) }
        fun flush() = trying { output.flush() }

        fun close() = closer()

        private inline fun trying(action: () -> Unit) {
            failure?.let { throw it }
            try {
                action()
            } catch (e: Exception) {
                throw Failure(reason(context, e), e).also { failure = it }
            }
        }
    }

    fun smbConfig(settings: AppSettings): SmbConfig = SmbConfig(
        host = settings.smbHost.value,
        share = settings.smbShare.value,
        folder = settings.smbFolder.value,
        username = settings.smbUser.value,
        password = settings.smbPassword.value,
    )

    fun nfsConfig(settings: AppSettings): NfsConfig = settings.nfs.value

    /** What went wrong with the storage, in the viewer's language if there are words for it. */
    private fun reason(context: Context, e: Exception): String? {
        val causes = generateSequence<Throwable>(e) { it.cause }
        return when {
            e is NfsException -> e.say(context)
            causes.any { it is SMBApiException && it.status == NtStatus.STATUS_DISK_FULL } -> context.getString(R.string.nfs_error_full)
            causes.any { it is ErrnoException && it.errno == OsConstants.ENOSPC } -> context.getString(R.string.rec_error_storage_full)
            else -> e.message
        }
    }

    /** Internal recordings dir on the device's own (app-private) external storage — no permission needed. */
    fun internalDir(context: Context): File =
        File(context.getExternalFilesDir(null), "recordings").apply { mkdirs() }

    /**
     * The locator a new recording named [filename] would be stored at, given the current target.
     * Computed up front so the DB row knows where its file lives before capture starts.
     */
    fun plannedLocator(context: Context, settings: AppSettings, filename: String): String =
        when (settings.recordingTarget.value) {
            AppSettings.RecordingTarget.SMB ->
                smbConfig(settings).locator(filename)
            AppSettings.RecordingTarget.NFS ->
                nfsConfig(settings).locator(filename)
            AppSettings.RecordingTarget.USB ->
                // The real content:// URI isn't known until the SAF document is created at capture
                // time; carry the intended filename in a placeholder until then.
                USB_PLACEHOLDER_PREFIX + filename
            AppSettings.RecordingTarget.INTERNAL ->
                File(internalDir(context), filename).absolutePath
        }

    /** True for a `content://` locator — a USB recording created through SAF. */
    fun isContent(locator: String): Boolean = locator.startsWith("content://")

    /** True for the pre-creation USB marker — a planned USB recording with no document yet. */
    fun isUsbPlaceholder(locator: String): Boolean = locator.startsWith(USB_PLACEHOLDER_PREFIX)

    /**
     * Open the destination named by [locator] for writing. For a USB placeholder this creates the
     * SAF document and reports its real `content://` URI through [Sink.resolvedLocator]; the caller
     * persists that so the finished recording can be found again. Throws with a human-readable
     * message when the USB drive / folder grant is missing, rather than crashing the capture.
     *
     * If there is a file of that name already it is left alone, and the new one gets a number: another device
     * may be recording the same programme to the same NAS, and films share their titles. With [replace] it
     * is this very recording's or download's own, and written anew.
     *
     * A NAS that doesn't answer is waited for, for as long as [goOn] says that there is any sense in it
     * ([Nas.openForWrite]).
     */
    fun openSink(
        context: Context, settings: AppSettings, locator: String, replace: Boolean = false, goOn: () -> Boolean,
    ): Sink = when {
        isUsbPlaceholder(locator) ->
            openUsbSink(context, settings, locator.removePrefix(USB_PLACEHOLDER_PREFIX))
        isContent(locator) -> {
            // A USB recording whose document already exists (e.g. re-opened): write into it.
            val uri = Uri.parse(locator)
            val out = context.contentResolver.openOutputStream(uri, "wt")
                ?: throw IOException(context.getString(R.string.rec_error_usb_unavailable))
            Sink(context, out, resolvedLocator = locator) { runCatching { out.flush(); out.close() } }
        }
        replace -> openFile(context, settings, locator, locator, Opening.AFRESH, goOn)
        else -> {
            val name = locator.substringBeforeLast('.')
            val ending = locator.removePrefix(name)
            generateSequence(1) { it + 1 }.firstNotNullOf { number ->
                try {
                    openFile(context, settings, if (number == 1) locator else "$name ($number)$ending", locator, Opening.NEW, goOn)
                } catch (e: AlreadyThere) {
                    null
                }
            }
        }
    }

    private fun openFile(
        context: Context, settings: AppSettings, locator: String, planned: String, how: Opening, goOn: () -> Boolean,
    ): Sink {
        val actual = locator.takeIf { it != planned }
        if (Nas.holds(locator)) {
            val file = try {
                Nas.openForWrite(settings, locator, how, goOn)
            } catch (e: AlreadyThere) {
                throw e
            } catch (e: Exception) {
                throw IOException(reason(context, e), e)
            }
            return Sink(context, file.output, actual) { file.close() }
        }
        val file = File(locator)
        file.parentFile?.mkdirs()
        if (how == Opening.NEW && !file.createNewFile()) throw AlreadyThere(locator)
        val out = FileOutputStream(file)
        return Sink(context, out, actual) { runCatching { out.close() } }
    }

    /** A sink that carries on at the end of a part-written file, and how many bytes that file holds. */
    class Resumed(val sink: Sink, val existingBytes: Long)

    /**
     * Open [locator] to carry on a transfer that was cut short (the app was closed or updated
     * mid-download) rather than start it over. Null when there is nothing to carry on from, or the
     * storage can't say how much it holds — the caller then starts afresh with [openSink].
     */
    fun openSinkToResume(context: Context, settings: AppSettings, locator: String, goOn: () -> Boolean): Resumed? = when {
        Nas.holds(locator) -> {
            val file = Nas.openForWrite(settings, locator, Opening.AT_END, goOn)
            Resumed(Sink(context, file.output) { file.close() }, file.existingBytes)
        }
        isUsbPlaceholder(locator) -> null
        isContent(locator) -> {
            val uri = Uri.parse(locator)
            val size = DocumentFile.fromSingleUri(context, uri)?.length() ?: 0L
            val out = if (size > 0) context.contentResolver.openOutputStream(uri, "wa") else null
            out?.let { Resumed(Sink(context, it, resolvedLocator = locator) { runCatching { out.flush(); out.close() } }, size) }
        }
        else -> {
            val file = File(locator)
            if (!file.isFile || file.length() <= 0L) {
                null
            } else {
                val out = FileOutputStream(file, true)
                Resumed(Sink(context, out) { runCatching { out.close() } }, file.length())
            }
        }
    }

    /**
     * Create the recording's file on the granted USB tree and open it for writing. The tree URI
     * carries a persisted read/write permission, so the created document stays readable for
     * playback across restarts with no storage permission.
     */
    private fun openUsbSink(context: Context, settings: AppSettings, filename: String): Sink {
        val treeUriString = settings.usbTreeUri.value
            ?: throw IOException(context.getString(R.string.rec_error_usb_no_folder))
        val tree = DocumentFile.fromTreeUri(context, Uri.parse(treeUriString))
        if (tree == null || !tree.canWrite()) {
            throw IOException(context.getString(R.string.rec_error_usb_unavailable))
        }
        val doc = tree.createFile(mimeForFilename(filename), filename)
            ?: throw IOException(context.getString(R.string.rec_error_usb_unavailable))
        val out = context.contentResolver.openOutputStream(doc.uri)
            ?: throw IOException(context.getString(R.string.rec_error_usb_unavailable))
        return Sink(context, out, resolvedLocator = doc.uri.toString()) {
            runCatching { out.flush(); out.close() }
        }
    }

    /**
     * Whether the chosen folder can still be written: a USB drive that was unplugged, a network
     * share whose storage app lost its connection, or a grant the user revoked all read false.
     * Asks the folder's provider, which for a network share is a network round-trip: call off
     * the main thread.
     */
    fun safFolderWritable(context: Context, treeUri: String): Boolean = runCatching {
        val tree = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return@runCatching false
        tree.exists() && tree.canWrite()
    }.getOrDefault(false)

    /** Recordings are MPEG-TS `.ts`; anything else falls back to a generic video type. */
    private fun mimeForFilename(filename: String): String =
        if (filename.endsWith(".ts", ignoreCase = true)) "video/mp2t" else "video/*"

    fun delete(context: Context, settings: AppSettings, locator: String) {
        when {
            Nas.holds(locator) -> runCatching { Nas.delete(settings, locator) }
            isContent(locator) ->
                runCatching { DocumentFile.fromSingleUri(context, Uri.parse(locator))?.delete() }
            isUsbPlaceholder(locator) -> Unit // never created — nothing on disk to remove
            else -> runCatching { File(locator).delete() }
        }
    }

    /**
     * Current on-disk size, or -1 when it can't be cheaply known (NAS / USB — the DB tracks it
     * instead).
     */
    fun sizeOf(locator: String): Long =
        if (Nas.holds(locator) || isContent(locator) || isUsbPlaceholder(locator)) -1L
        else File(locator).length()

    /** A filesystem-safe recording filename: `Channel - 2026-08-02 1830.ts`. */
    fun fileNameFor(channelName: String, title: String, startMillis: Long): String {
        val stamp = android.text.format.DateFormat.format("yyyy-MM-dd HHmm", startMillis)
        val base = (if (title.isBlank() || title == channelName) channelName else "$channelName - $title")
        return "${safeName(base)} - $stamp.ts"
    }

    /**
     * [text] as it can be in a file's name on every kind of drive. Letters of all scripts stay as they are:
     * films with Russian names of the same length would be one and the same file otherwise. So do the
     * brackets around a year, by which a media server knows a film.
     */
    fun safeName(text: String): String {
        val safe = text.replace(NOT_IN_NAMES, "_")
        // It is bytes that there may be only so many of, and most scripts need several for a letter.
        var end = 0
        var bytes = 0
        while (end < safe.length && end < 80) {
            val letter = safe.codePointAt(end)
            bytes += when {
                letter < 0x80 -> 1
                letter < 0x800 -> 2
                letter < 0x10000 -> 3
                else -> 4
            }
            if (bytes > 180) break
            end += Character.charCount(letter)
        }
        return safe.take(end).trim()
    }

    private val NOT_IN_NAMES = Regex("[^\\p{L}\\p{M}\\p{N} _.()',!&-]")
}
