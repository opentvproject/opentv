/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import app.opentv.core.AppSettings
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream

/** A shared folder on another machine at home. The details stay on this device, like a provider's login. */
sealed interface NasConfig {
    /** The folder within the share that is OpenTV's, e.g. `OpenTV`. Blank for the share itself. */
    val folder: String
    val isConfigured: Boolean

    /** What a file at [path] within [folder] is known by. */
    fun locator(path: String): String
}

/** What to do with a file that is there already. */
enum class Opening {
    /** Leave it alone. See [AlreadyThere]. */
    NEW,

    /** Empty it first. */
    AFRESH,

    /** Write on from its end. */
    AT_END,
}

/** Another file has that name. */
class AlreadyThere(locator: String) : IOException("Already there: $locator")

/** A file on the NAS that is being written. */
interface NasWriter : Closeable {
    val output: OutputStream
    val locator: String

    /** Bytes the file already held when it was opened to be carried on; 0 for a fresh one. */
    val existingBytes: Long
}

/** A file on the NAS that can be read from any place in it. */
interface NasReader : Closeable {
    val length: Long

    /** Reads up to [length] bytes at [fileOffset]. Returns how many it were, or -1 at the end. */
    fun readAt(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int
}

/**
 * The NAS, whichever way it shares its folders. A file's locator says which: `smb://…` or `nfs://…`. It is
 * reached with the login that is set up for that way now.
 */
object Nas {
    /** The share that recordings go to, or else one that is set up. */
    fun config(settings: AppSettings): NasConfig? {
        val smb = RecordingStorage.smbConfig(settings)
        val nfs = RecordingStorage.nfsConfig(settings)
        val inTurn = if (settings.recordingTarget.value == AppSettings.RecordingTarget.NFS) listOf(nfs, smb) else listOf(smb, nfs)
        return inTurn.firstOrNull { it.isConfigured }
    }

    fun holds(locator: String): Boolean = SmbClient.isSmb(locator) || NfsClient.isNfs(locator)

    /**
     * @param goOn for what goes on for longer, like a recording. A NAS that has gone is then waited for, until
     * this says no or some minutes have passed: it may be starting again, or the Wi-Fi may be. What had not
     * got through by then is sent again.
     */
    fun openForWrite(settings: AppSettings, locator: String, how: Opening, goOn: (() -> Boolean)? = null): NasWriter =
        if (NfsClient.isNfs(locator)) NfsClient.openForWrite(RecordingStorage.nfsConfig(settings), locator, how, goOn)
        else SmbClient.openForWrite(RecordingStorage.smbConfig(settings), locator, how, goOn)

    fun openForRead(settings: AppSettings, locator: String): NasReader =
        if (NfsClient.isNfs(locator)) NfsClient.openForRead(RecordingStorage.nfsConfig(settings), locator)
        else SmbClient.openForRead(RecordingStorage.smbConfig(settings), locator)

    fun delete(settings: AppSettings, locator: String) =
        if (NfsClient.isNfs(locator)) NfsClient.delete(RecordingStorage.nfsConfig(settings), locator)
        else SmbClient.delete(RecordingStorage.smbConfig(settings), locator)

    /** The names in [path] within the share's own folder. None if it isn't there yet. */
    fun list(config: NasConfig, path: String): List<String> {
        val folder = joined(config.folder, path)
        return when (config) {
            is SmbConfig -> SmbClient.list(config, folder)
            is NfsConfig -> NfsClient.list(config, folder)
        }
    }

    fun freeSpace(config: NasConfig): Long = when (config) {
        is SmbConfig -> SmbClient.freeSpace(config)
        is NfsConfig -> NfsClient.freeSpace(config)
    }

    fun writeText(settings: AppSettings, locator: String, text: String) =
        openForWrite(settings, locator, Opening.AFRESH).use {
            it.output.write(text.toByteArray())
            // Closing says nothing of what went wrong.
            it.output.flush()
        }

    fun readText(settings: AppSettings, locator: String): String = openForRead(settings, locator).use { file ->
        val bytes = ByteArray(file.length.toInt())
        var have = 0
        while (have < bytes.size) {
            val read = file.readAt(bytes, have.toLong(), have, bytes.size - have)
            if (read <= 0) break
            have += read
        }
        String(bytes, 0, have, Charsets.UTF_8)
    }

    /** Lets go of the connection that is kept for playing. */
    fun releaseReadCache() {
        SmbClient.releaseReadCache()
        NfsClient.releaseReadCache()
    }

    /** Folders one below the other, however they were typed. */
    internal fun joined(vararg paths: String): String =
        paths.flatMap { it.split('/', '\\') }.filter { it.isNotBlank() }.joinToString("/")
}

/** When to try again with a NAS that doesn't answer, and when to give up. */
internal class Patience private constructor(private val waits: List<Int>, private val goOn: () -> Boolean) {
    private var tries = 0

    /** To be called when something has worked. */
    fun renew() {
        tries = 0
    }

    /** Waits until it is time for the next try. False if there is to be none. */
    fun pause(): Boolean {
        if (tries == waits.size) return false
        var left = waits[tries++] * 1_000L
        try {
            while (left > 0 && goOn()) {
                Thread.sleep(minOf(left, LOOK_UP_MILLIS))
                left -= LOOK_UP_MILLIS
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        }
        return goOn()
    }

    /** Does [action] again and again for as long as it is worth it. */
    inline fun <T> insist(worthIt: (Exception) -> Boolean, action: () -> T): T {
        while (true) {
            try {
                return action()
            } catch (e: Exception) {
                if (!worthIt(e) || !pause()) throw e
            }
        }
    }

    companion object {
        private const val LOOK_UP_MILLIS = 200L

        /** For a file that is about to be opened. A device that has just been woken for a recording isn't in the Wi-Fi yet. */
        fun toBegin(goOn: (() -> Boolean)?) =
            if (goOn == null) Patience(emptyList()) { true } else Patience(listOf(1, 3, 5, 10, 10), goOn)

        /** For one that is in use. Without a [goOn], somebody is looking at the screen. */
        fun toGoOn(goOn: (() -> Boolean)? = null) =
            if (goOn == null) Patience(listOf(0, 1, 3, 5)) { true } else Patience(listOf(0, 1, 3, 5, 10, 20) + List(9) { 30 }, goOn)
    }
}
