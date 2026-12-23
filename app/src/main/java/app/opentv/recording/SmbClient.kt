/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import android.util.Log
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.EnumSet

/**
 * A NAS / SMB share to record to. Stored on-device (SharedPreferences), exactly like a provider's
 * credentials — it never leaves the device except to talk to the user's own server.
 */
data class SmbConfig(
    val host: String,
    val share: String,
    /** Sub-folder within the share, e.g. `OpenTV`. Blank = the share root. */
    override val folder: String,
    val username: String,
    val password: String,
) : NasConfig {
    override val isConfigured: Boolean get() = host.isNotBlank() && share.isNotBlank()

    /** `smb://host/share/folder/path` */
    override fun locator(path: String): String = "smb://$host/$share/" + Nas.joined(folder, path)
}

/** A file that can be written to in any place, for as long as the connection lasts. */
internal interface RemoteFile : Closeable {
    fun write(at: Long, data: ByteArray, length: Int)
}

/**
 * Writes a file from [at] on, a good piece at a time. A NAS closes connections, starts again, or is out of
 * reach for a moment. The piece that was under way then goes to the same place once more, in the file as it
 * is after [again].
 */
internal class LastingOutput(
    first: RemoteFile,
    private var at: Long,
    private val patience: Patience,
    private val isFinal: (Exception) -> Boolean,
    private val again: () -> RemoteFile,
) : OutputStream() {
    private var file: RemoteFile? = first
    private val piece = ByteArray(PIECE_BYTES)
    private var filled = 0

    /** After the end, or after something that can't be mended. */
    private var over = false

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        var from = off
        while (from < off + len) {
            if (filled == piece.size) flush()
            val some = minOf(piece.size - filled, off + len - from)
            System.arraycopy(b, from, piece, filled, some)
            filled += some
            from += some
        }
    }

    override fun flush() {
        if (over) throw IOException("closed")
        if (filled == 0) return
        try {
            patience.insist({ !isFinal(it) }) {
                val open = file ?: again().also { file = it }
                try {
                    open.write(at, piece, filled)
                } catch (e: Exception) {
                    file = null
                    runCatching { open.close() }
                    throw e
                }
            }
        } catch (e: Exception) {
            over = true
            throw e as? IOException ?: IOException(e.message, e)
        }
        patience.renew()
        at += filled
        filled = 0
    }

    override fun close() {
        try {
            if (!over) flush()
        } finally {
            over = true
            runCatching { file?.close() }
            file = null
        }
    }

    private companion object {
        const val PIECE_BYTES = 256 * 1024
    }
}

/**
 * A random-access reader over an SMB file, for playing a NAS recording back in-app. Media3's
 * data source seeks by asking for bytes at an offset; SMB supports exactly that.
 */
class SmbReadHandle(
    private val file: com.hierynomus.smbj.share.File,
    override val length: Long,
) : NasReader {
    override fun readAt(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int =
        file.read(buffer, fileOffset, bufferOffset, length)

    // Closes only the per-open file handle; the underlying connection is kept in [SmbClient]'s
    // playback cache and reused for the next seek, so seeking a NAS movie never reconnects.
    override fun close() {
        runCatching { file.close() }
    }
}

/**
 * Thin SMB2/3 client over SMBJ. One connection per operation (recording holds it for the
 * capture; playback holds it for the play). Deliberately not pooled — an IPTV box records one or
 * two things at a time, and a fresh connection is simpler and robust against a NAS that drops idle
 * sessions.
 */
object SmbClient {

    private const val TAG = "SmbClient"

    /** Keep-alive cadence: well under a typical NAS idle-session timeout, cheap enough to ignore. */
    private const val KEEPALIVE_INTERVAL_MS = 15_000L

    // Bound every SMB operation. Without this a write to a NAS that has gone quiet (a Wi-Fi blip, a
    // drive spinning up, the session dropping) blocks forever — which silently freezes a recording
    // mid-capture with no error. A timeout turns that hang into an error, after which [LastingOutput]
    // tries again.
    private val smbjConfig by lazy {
        com.hierynomus.smbj.SmbConfig.builder()
            .withSoTimeout(35, java.util.concurrent.TimeUnit.SECONDS)
            .withTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private fun connect(config: SmbConfig): Quad {
        val client = SMBClient(smbjConfig)
        try {
            val connection = client.connect(config.host)
            val auth = AuthenticationContext(config.username, config.password.toCharArray(), null)
            val session = connection.authenticate(auth)
            val share = session.connectShare(config.share) as DiskShare
            return Quad(client, connection, session, share)
        } catch (e: Throwable) {
            // With its connections.
            runCatching { client.close() }
            throw e
        }
    }

    private class Quad(
        val client: SMBClient,
        val connection: Connection,
        val session: Session,
        val share: DiskShare,
    )

    /** SMB paths use backslashes; the folder may be nested and is created if missing. */
    private fun ensureFolder(share: DiskShare, folder: String) {
        if (folder.isBlank()) return
        val parts = folder.split('/', '\\').filter { it.isNotBlank() }
        var acc = ""
        for (part in parts) {
            acc = if (acc.isEmpty()) part else "$acc\\$part"
            if (!share.folderExists(acc)) runCatching { share.mkdir(acc) }
        }
    }

    /** An open file, and everything that has to be open for it. */
    private class SmbFile(private val q: Quad, private val file: com.hierynomus.smbj.share.File) : RemoteFile {
        val size: Long get() = file.fileInformation.standardInformation.endOfFile

        override fun write(at: Long, data: ByteArray, length: Int) {
            file.write(data, at, 0, length)
        }

        override fun close() {
            runCatching { file.close() }
            closeQuad(q)
        }
    }

    /** Whether the NAS itself has said no, rather than not answered. */
    private fun isAnswer(e: Exception) = e is SMBApiException

    /** Whether it said so for a reason that doesn't pass. */
    private fun isFinal(e: Exception) =
        e is SMBApiException && (e.status == NtStatus.STATUS_DISK_FULL || e.status == NtStatus.STATUS_ACCESS_DENIED)

    /** See [Nas.openForWrite]. */
    fun openForWrite(config: SmbConfig, locator: String, how: Opening, goOn: (() -> Boolean)? = null): NasWriter {
        val file = try {
            Patience.toBegin(goOn).insist({ !isAnswer(it) && (it is IOException || it is SMBRuntimeException) }) {
                openToWrite(config, locator, how)
            }
        } catch (e: SMBApiException) {
            throw if (how == Opening.NEW && e.status == NtStatus.STATUS_OBJECT_NAME_COLLISION) AlreadyThere(locator) else e
        }
        val existing = try {
            if (how == Opening.AT_END) file.size else 0L
        } catch (e: Exception) {
            file.close()
            throw e
        }
        return object : NasWriter {
            override val output = LastingOutput(file, existing, Patience.toGoOn(goOn), ::isFinal) { openToWrite(config, locator, Opening.AT_END) }
            override val locator = locator
            override val existingBytes = existing
            override fun close() = output.close()
        }
    }

    private fun openToWrite(config: SmbConfig, locator: String, how: Opening): SmbFile {
        val parsed = parse(locator)
        val cfg = config.copy(host = parsed.host, share = parsed.share)
        val q = connect(cfg)
        try {
            val folder = parsed.path.substringBeforeLast('/', "")
            ensureFolder(q.share, folder)
            val file = q.share.openFile(
                parsed.path.replace('/', '\\'),
                // Reading the size back needs the attribute right as well as write.
                if (how == Opening.AT_END) EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.FILE_READ_ATTRIBUTES)
                else EnumSet.of(AccessMask.GENERIC_WRITE),
                null,
                SMB2ShareAccess.ALL,
                when (how) {
                    Opening.NEW -> SMB2CreateDisposition.FILE_CREATE
                    Opening.AFRESH -> SMB2CreateDisposition.FILE_OVERWRITE_IF
                    Opening.AT_END -> SMB2CreateDisposition.FILE_OPEN_IF
                },
                null,
            )
            return SmbFile(q, file)
        } catch (t: Throwable) {
            closeQuad(q)
            throw t
        }
    }

    // --- Shared playback connection ----------------------------------------------------------
    // A NAS movie is seeked constantly by the extractor (moov index, sample chunks); a full
    // TCP+auth reconnect on every seek is what made playback stutter. So reads share ONE keep-alive
    // connection per NAS, reused across seeks — only the per-open file handle is closed each time.
    private val readLock = Any()
    private var readConn: ReadConn? = null

    private class ReadConn(val key: String, val q: Quad) {
        /** The file currently being played on this connection; the keep-alive stats it. */
        @Volatile var probePath: String? = null
    }

    // A NAS closes an idle SMB session, and ExoPlayer goes idle for tens of seconds every time its
    // buffer fills — so mid-film the cached connection would silently die and the next read stall
    // while it reconnects. A light keep-alive touches the share on an interval shorter than any
    // reasonable NAS idle timeout, keeping the session warm through those read pauses so playback
    // never has to reconnect at all. One daemon thread for the app's life; it no-ops when nothing is
    // playing.
    private var keepAliveStarted = false

    private fun ensureKeepAlive() {
        synchronized(readLock) {
            if (keepAliveStarted) return
            keepAliveStarted = true
        }
        Thread {
            while (true) {
                try {
                    Thread.sleep(KEEPALIVE_INTERVAL_MS)
                } catch (e: InterruptedException) {
                    // ignored — loop and re-check
                }
                // Snapshot under the lock (quick), then probe outside it: a stat can block up to the
                // socket timeout, and holding the lock that long would stall real reads. A share that
                // was closed underneath us just throws here and is picked up on the next read.
                val conn = synchronized(readLock) { readConn }
                val path = conn?.probePath
                if (conn != null && path != null) {
                    runCatching { conn.q.share.fileExists(path) }
                        .onFailure { Log.d(TAG, "keep-alive probe failed; next read will reconnect") }
                }
            }
        }.apply { isDaemon = true; name = "smb-keepalive"; start() }
    }

    private fun closeQuad(q: Quad) {
        runCatching { q.share.close() }
        runCatching { q.session.close() }
        runCatching { q.connection.close() }
        runCatching { q.client.close() }
    }

    /** The live share for [cfg], reusing the cached connection while it's still up. */
    private fun readShare(cfg: SmbConfig): DiskShare {
        ensureKeepAlive()
        val key = "${cfg.username}@${cfg.host}/${cfg.share}"
        synchronized(readLock) {
            val existing = readConn
            if (existing != null && existing.key == key &&
                runCatching { existing.q.connection.isConnected }.getOrDefault(false)
            ) {
                return existing.q.share
            }
            existing?.let { closeQuad(it.q) }
            val q = connect(cfg)
            readConn = ReadConn(key, q)
            return q.share
        }
    }

    /** Drop the shared playback connection (e.g. when the player is released). Safe to call anytime. */
    fun releaseReadCache() {
        synchronized(readLock) {
            readConn?.let { closeQuad(it.q) }
            readConn = null
        }
    }

    /** Open an existing `smb://host/share/path` locator for random-access reading (playback). */
    fun openForRead(config: SmbConfig, locator: String): SmbReadHandle {
        val parsed = parse(locator)
        val cfg = config.copy(host = parsed.host, share = parsed.share)
        val path = parsed.path.replace('/', '\\')
        fun openFile(share: DiskShare) = share.openFile(
            path, EnumSet.of(AccessMask.GENERIC_READ), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
        )
        val file = try {
            openFile(readShare(cfg))
        } catch (t: Throwable) {
            // Cached session went stale (NAS dropped it) — reconnect once and retry.
            releaseReadCache()
            openFile(readShare(cfg))
        }
        val size = file.fileInformation.standardInformation.endOfFile
        // Remember the file so the keep-alive can stat it between reads.
        synchronized(readLock) { readConn?.probePath = path }
        return SmbReadHandle(file, size)
    }

    /** Delete a recording from the NAS. */
    fun delete(config: SmbConfig, locator: String) {
        val parsed = parse(locator)
        val cfg = config.copy(host = parsed.host, share = parsed.share)
        val q = connect(cfg)
        try {
            runCatching { q.share.rm(parsed.path.replace('/', '\\')) }
        } finally {
            runCatching { q.share.close() }
            runCatching { q.session.close() }
            runCatching { q.connection.close() }
            runCatching { q.client.close() }
        }
    }

    /**
     * File names directly inside [folder] within the share (backslash- or slash-separated path,
     * relative to the share root). Empty when the folder does not exist yet. Used by NAS sync to
     * find every device's bundle file. Directory entries (including `.`/`..`) are left in — callers
     * filter by the extension they expect.
     */
    fun list(config: SmbConfig, folder: String): List<String> {
        val q = connect(config)
        try {
            val rel = folder.split('/', '\\').filter { it.isNotBlank() }.joinToString("\\")
            if (rel.isNotEmpty() && !q.share.folderExists(rel)) return emptyList()
            return q.share.list(rel).map { it.fileName }
        } finally {
            runCatching { q.share.close() }
            runCatching { q.session.close() }
            runCatching { q.connection.close() }
            runCatching { q.client.close() }
        }
    }

    /** Free bytes on the share, for sizing up a download before it starts. Throws when unreachable. */
    fun freeSpace(config: SmbConfig): Long {
        val q = connect(config)
        try {
            return q.share.shareInformation.freeSpace
        } finally {
            closeQuad(q)
        }
    }

    /** Prove the settings work: connect, authenticate, open the share. Throws on failure. */
    fun test(config: SmbConfig) {
        val q = connect(config)
        try {
            ensureFolder(q.share, config.folder)
        } finally {
            runCatching { q.share.close() }
            runCatching { q.session.close() }
            runCatching { q.connection.close() }
            runCatching { q.client.close() }
        }
    }

    data class Parsed(val host: String, val share: String, val path: String)

    /** smb://host/share/a/b/c.ts → (host, share, "a/b/c.ts"). */
    fun parse(locator: String): Parsed {
        val body = locator.removePrefix("smb://")
        val segments = body.split('/').filter { it.isNotEmpty() }
        val host = segments.getOrElse(0) { "" }
        val share = segments.getOrElse(1) { "" }
        val path = segments.drop(2).joinToString("/")
        return Parsed(host, share, path)
    }

    fun isSmb(locator: String): Boolean = locator.startsWith("smb://")
}
