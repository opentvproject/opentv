/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import android.content.Context
import androidx.annotation.StringRes
import app.opentv.R
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.URLDecoder

/**
 * A folder shared over NFS. [host] is the NAS, with `:port` after it if both of its services are to be
 * found there. [export] is the folder as the NAS itself names it, e.g. `/volume1/video`, and [ids] the
 * numbers of the user and the group to come as, e.g. `1000:1000`. Blank stands for the usual first user.
 */
data class NfsConfig(val host: String, val export: String, override val folder: String, val ids: String) : NasConfig {
    override val isConfigured: Boolean get() = host.isNotBlank() && export.isNotBlank()

    /** With what guides and NAS boxes show, `nas:/volume1/video` or `nfs://nas/volume1/video`, taken apart. */
    fun tidied(): NfsConfig {
        val (host, export) = WHOLE_ADDRESS.matchEntire(host.trim())?.destructured ?: return this
        return copy(host = host, export = export)
    }

    /** The export is one piece of it, whatever folders are in its name, so that it can be told from what is below it. */
    override fun locator(path: String): String =
        NfsClient.SCHEME + host.trim() + "/" + encoded(export.trim()) + "/" + Nas.joined(folder, path)

    internal val user: RpcUser
        get() {
            val numbers = ids.split(':').map { it.trim().toIntOrNull() }
            val uid = numbers.getOrNull(0) ?: FIRST_USER
            return RpcUser(uid, numbers.getOrNull(1) ?: uid)
        }

    private fun encoded(text: String) = buildString {
        for (byte in text.toByteArray()) {
            val c = byte.toInt().toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "._-") append(c)
            else append('%').append("%02X".format(byte.toInt() and 0xFF))
        }
    }

    private companion object {
        /** What Linux gives the first person on a machine. */
        const val FIRST_USER = 1000
        val WHOLE_ADDRESS = Regex("(?:nfs://)?([^/:]+(?::\\d+)?):?(/.+)")
    }
}

/** What went wrong, in words that say what to do about it. */
class NfsException(@StringRes private val text: Int, private val about: String = "", cause: Throwable? = null) :
    IOException("NFS: ${cause?.message ?: about}", cause) {
    fun say(context: Context): String = context.getString(text, about)

    /** Whether it may be a matter of time. */
    internal val isGone get() = text == R.string.nfs_error_unreachable
}

/**
 * NFS version 3 (RFC 1813), the one that every NAS speaks, with the MOUNT protocol that goes with it.
 *
 * It asks for no password. The NAS goes by the address that a call comes from, and by the user number in it.
 */
object NfsClient {
    const val SCHEME = "nfs://"

    fun isNfs(locator: String): Boolean = locator.startsWith(SCHEME)

    /** The folders that a NAS shares, whether or not this device may use them. */
    fun exports(host: String): List<String> = NfsSession.exports(host.trim())

    /** Proves that the folder can be found and written to. */
    fun test(config: NfsConfig): Unit = session(config).use { nfs ->
        val folder = saying { nfs.makeFolders(config.folder) }
        val name = ".opentv-test"
        try {
            nfs.write(nfs.create(folder, name, Opening.AFRESH), 0, ByteArray(1), 1)
            Unit
        } catch (e: NfsStatus) {
            throw e.said(writing = true)
        } finally {
            runCatching { nfs.remove(folder, name) }
        }
    }

    fun openForWrite(config: NfsConfig, locator: String, how: Opening, goOn: (() -> Boolean)? = null): NasWriter {
        val place = parse(locator)
        val nfs = Patience.toBegin(goOn).insist({ it is NfsException && it.isGone }) {
            session(config.copy(host = place.host, export = place.export), Patience.toGoOn(goOn))
        }
        try {
            val folder = nfs.makeFolders(place.path.substringBeforeLast('/', ""))
            val file = nfs.create(folder, place.path.substringAfterLast('/'), how)
            val existing = if (how == Opening.AT_END) nfs.sizeOf(file) else 0L
            return object : NasWriter {
                override val output = NfsOutput(nfs, file, existing)
                override val locator = locator
                override val existingBytes = existing
                override fun close() = nfs.use { output.close() }
            }
        } catch (e: Throwable) {
            nfs.close()
            if (how == Opening.NEW && e is NfsStatus && e.status == NfsStatus.THERE_ALREADY) throw AlreadyThere(locator)
            throw (e as? NfsStatus)?.said(writing = true) ?: e
        }
    }

    // A film is opened anew for every jump in it, so the connection for playing is kept.
    private var reading: Pair<NfsConfig, NfsSession>? = null

    @Synchronized
    private fun readingSession(config: NfsConfig): NfsSession {
        reading?.let { (of, nfs) -> if (of == config) return nfs }
        releaseReadCache()
        return session(config).also { reading = config to it }
    }

    @Synchronized
    fun releaseReadCache() {
        reading?.second?.close()
        reading = null
    }

    fun openForRead(config: NfsConfig, locator: String): NasReader {
        val place = parse(locator)
        val nfs = readingSession(config.copy(host = place.host, export = place.export, folder = ""))
        val file = saying { nfs.find(place.path) }
        val size = saying { nfs.sizeOf(file) }
        return object : NasReader {
            override val length = size
            override fun readAt(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int =
                nfs.read(file, fileOffset, buffer, bufferOffset, length).let { if (it == 0 && length > 0) -1 else it }

            override fun close() = Unit
        }
    }

    fun delete(config: NfsConfig, locator: String) {
        val place = parse(locator)
        session(config.copy(host = place.host, export = place.export)).use { nfs ->
            val folder = nfs.find(place.path.substringBeforeLast('/', ""))
            nfs.remove(folder, place.path.substringAfterLast('/'))
        }
    }

    /** The names in [folder], counted from the shared folder. None if it isn't there. */
    fun list(config: NfsConfig, folder: String): List<String> = session(config).use { nfs ->
        val found = try {
            nfs.find(folder)
        } catch (e: NfsStatus) {
            if (e.status == NfsStatus.NOT_THERE) return emptyList() else throw e.said()
        }
        saying { nfs.list(found) }
    }

    fun freeSpace(config: NfsConfig): Long = session(config).use { nfs -> saying { nfs.freeSpace() } }

    private fun session(config: NfsConfig, patience: Patience = Patience.toGoOn()) =
        NfsSession(config.host.trim(), config.export.trim(), config.user, patience)

    private inline fun <T> saying(action: () -> T): T = try {
        action()
    } catch (e: NfsStatus) {
        throw e.said()
    }

    private class Place(val host: String, val export: String, val path: String)

    private fun parse(locator: String): Place {
        val parts = locator.removePrefix(SCHEME).split('/', limit = 3)
        return Place(parts[0], URLDecoder.decode(parts.getOrElse(1) { "" }, "UTF-8"), parts.getOrElse(2) { "" })
    }
}

/** The server's word for why it didn't do something. */
internal class NfsStatus(val status: Int) : IOException("NFS: status $status") {
    fun said(writing: Boolean = false): NfsException = when (status) {
        NOT_OWNER, NO_ACCESS, READ_ONLY -> NfsException(if (writing) R.string.nfs_error_not_writable else R.string.nfs_error_refused, cause = this)
        NO_SPACE, OVER_QUOTA -> NfsException(R.string.nfs_error_full, cause = this)
        else -> NfsException(R.string.nfs_error_other, status.toString(), this)
    }

    companion object {
        const val NOT_OWNER = 1
        const val NOT_THERE = 2
        const val NO_ACCESS = 13
        const val THERE_ALREADY = 17
        const val NOT_A_FOLDER = 20
        const val INVALID = 22
        const val NO_SPACE = 28
        const val READ_ONLY = 30
        const val OVER_QUOTA = 69

        /** The server is fetching something from far away, and wants to be asked again. */
        const val LATER = 10008
    }
}

/**
 * One shared folder of one server. Files and folders are known by handles that the server gives out and that
 * stay good, so when the connection is lost, the same call is made again on a new one.
 */
internal class NfsSession(host: String, export: String, private val user: RpcUser, private val patience: Patience) : Closeable {
    private val address = Address.of(host)
    private var connection: RpcConnection? = null
    private var hasWorked = false
    @Volatile private var closed = false
    private val port: Int
    private val root: ByteArray

    /** The most to read, and to write, in one call. */
    private val readSize: Int
    val writeSize: Int

    init {
        port = address.port ?: address.portOf(NFS, user)
        root = address.mount(export, user)
        try {
            val info = call(FSINFO, XdrOut().opaque(root))
            info.attributes()
            readSize = pieceSize(most = info.int(), preferred = info.int())
            info.int()
            writeSize = pieceSize(most = info.int(), preferred = info.int())
        } catch (e: Throwable) {
            close()
            throw (e as? NfsStatus)?.said() ?: e
        }
    }

    private fun pieceSize(most: Int, preferred: Int): Int {
        val wanted = if (preferred > 0) preferred else most
        return minOf(if (most > 0) most else wanted, wanted, LARGEST_PIECE).coerceAtLeast(SMALLEST_PIECE)
    }

    /** What the server says after "done". Anything but "done" is an [NfsStatus]. */
    @Synchronized
    private fun call(procedure: Int, arguments: XdrOut): XdrIn {
        val bytes = arguments.toByteArray()
        while (true) {
            if (closed) throw IOException("closed")
            try {
                val on = connection ?: RpcConnection(address.host, port, user).also { connection = it }
                // It may have been closed while the connection was being made.
                if (closed) on.close()
                val answer = on.call(NFS, 3, procedure, bytes)
                val status = answer.int()
                if (status == NfsStatus.LATER && patience.pause()) continue
                patience.renew()
                if (status != 0) throw NfsStatus(status)
                hasWorked = true
                return answer
            } catch (e: NfsStatus) {
                throw e
            } catch (e: IOException) {
                connection?.close()
                connection = null
                // A server that is starting again turns calls down for a while.
                if (closed || e is RpcRefused && !hasWorked || !patience.pause()) {
                    throw (e as? RpcRefused)?.said() ?: NfsException(R.string.nfs_error_unreachable, cause = e)
                }
            }
        }
    }

    /** What is at [path], counted from the shared folder. */
    fun find(path: String): ByteArray = parts(path).fold(root) { folder, name -> look(folder, name) }

    private fun look(folder: ByteArray, name: String): ByteArray =
        call(LOOKUP, XdrOut().opaque(folder).string(name)).opaque()

    /** The folder at [path], which is made if it isn't there. */
    fun makeFolders(path: String): ByteArray = parts(path).fold(root) { folder, name ->
        try {
            look(folder, name)
        } catch (e: NfsStatus) {
            if (e.status != NfsStatus.NOT_THERE) throw e.said()
            try {
                made(call(MKDIR, XdrOut().opaque(folder).string(name).attributes(FOLDER_MODE)), folder, name)
            } catch (e: NfsStatus) {
                // Another device may have been quicker.
                if (e.status == NfsStatus.THERE_ALREADY) look(folder, name) else throw e.said(writing = true)
            }
        }
    }

    /** A file to write to. */
    fun create(folder: ByteArray, name: String, how: Opening): ByteArray {
        val arguments = XdrOut().opaque(folder).string(name)
            .int(if (how == Opening.NEW) GUARDED else UNCHECKED)
            .attributes(FILE_MODE, if (how == Opening.AFRESH) 0L else null)
        return made(call(CREATE, arguments), folder, name)
    }

    private fun made(answer: XdrIn, folder: ByteArray, name: String): ByteArray =
        if (answer.bool()) answer.opaque() else look(folder, name)

    fun remove(folder: ByteArray, name: String) {
        call(REMOVE, XdrOut().opaque(folder).string(name))
    }

    fun sizeOf(file: ByteArray): Long {
        val answer = call(GETATTR, XdrOut().opaque(file))
        answer.skip(SIZE_AT)
        return answer.long()
    }

    /** Reads up to [length] bytes, and returns how many it were. 0 is the end of the file. */
    fun read(file: ByteArray, from: Long, target: ByteArray, offset: Int, length: Int): Int {
        val most = minOf(length, readSize, target.size - offset)
        if (most <= 0) return 0
        val answer = call(READ, XdrOut().opaque(file).long(from).int(most))
        answer.attributes()
        answer.int()
        answer.bool()
        return answer.opaqueInto(target, offset, most)
    }

    class Written(val bytes: Int, /** Changes when the server has started again. */ val run: Long, val onDisk: Boolean)

    /** Writes [length] bytes of [data], or fewer if the server likes. Unless [onDisk], they may be in its memory only. */
    fun write(file: ByteArray, at: Long, data: ByteArray, length: Int, offset: Int = 0, onDisk: Boolean = false): Written {
        val answer = call(WRITE, XdrOut().opaque(file).long(at).int(length).int(if (onDisk) FILE_SYNC else UNSTABLE).opaque(data, offset, length))
        answer.changes()
        val bytes = answer.int()
        if (bytes <= 0) throw NfsStatus(NfsStatus.NO_SPACE)
        val kept = answer.int()
        return Written(bytes, answer.long(), kept != UNSTABLE)
    }

    /** Has everything that was written to [file] put on the disk. Returns [Written.run] as it is now. */
    fun commit(file: ByteArray): Long {
        val answer = call(COMMIT, XdrOut().opaque(file).long(0).int(0))
        answer.changes()
        return answer.long()
    }

    fun list(folder: ByteArray): List<String> {
        val names = mutableListOf<String>()
        var cookie = 0L
        var check = ByteArray(8)
        while (true) {
            val answer = call(READDIR, XdrOut().opaque(folder).long(cookie).fixed(check).int(LIST_BYTES))
            answer.attributes()
            check = answer.fixed(8)
            var got = false
            while (answer.bool()) {
                got = true
                answer.long()
                names += answer.string()
                cookie = answer.long()
            }
            if (answer.bool() || !got) return names.filter { it != "." && it != ".." }
        }
    }

    fun freeSpace(): Long {
        val answer = call(FSSTAT, XdrOut().opaque(root))
        answer.attributes()
        answer.long()
        answer.long()
        return answer.long()
    }

    override fun close() {
        closed = true
        connection?.close()
    }

    private fun parts(path: String) = path.split('/', '\\').filter { it.isNotBlank() }

    private fun XdrOut.attributes(mode: Int, size: Long? = null) = apply {
        bool(true).int(mode)
        bool(false).bool(false)
        bool(size != null)
        if (size != null) long(size)
        int(BY_SERVER).int(BY_SERVER)
    }

    /** Passes over what a file is like, which comes with most answers. */
    private fun XdrIn.attributes() {
        if (bool()) skip(ATTRIBUTES)
    }

    /** The same from before and after a change. */
    private fun XdrIn.changes() {
        if (bool()) skip(ATTRIBUTES_BEFORE)
        attributes()
    }

    /** Where a server is. With a [port] of its own, both services are asked for there. */
    private class Address(val host: String, val port: Int?) {
        fun mount(export: String, user: RpcUser): ByteArray = connect(port ?: portOf(MOUNT, user), user).use { on ->
            val answer = asked { on.call(MOUNT, 3, MNT, XdrOut().string(export).toByteArray()) }
            when (val status = answer.int()) {
                0 -> answer.opaque()
                NfsStatus.NOT_THERE, NfsStatus.NOT_A_FOLDER, NfsStatus.INVALID -> throw NfsException(R.string.nfs_error_no_folder, export)
                NfsStatus.NOT_OWNER, NfsStatus.NO_ACCESS -> throw NfsException(R.string.nfs_error_refused)
                else -> throw NfsException(R.string.nfs_error_other, status.toString())
            }
        }

        /** The server's list of its services says where one of them is. */
        fun portOf(program: Int, user: RpcUser): Int {
            val list = try {
                RpcConnection(host, SERVICE_LIST_PORT, user)
            } catch (e: IOException) {
                // Newer versions of NFS do without that list.
                val other = runCatching { RpcConnection(host, NFS_PORT, user).close() }.isSuccess
                throw NfsException(if (other) R.string.nfs_error_version else R.string.nfs_error_unreachable, cause = e)
            }
            val found = list.use { asked { it.call(SERVICE_LIST, 2, GETPORT, XdrOut().int(program).int(3).int(TCP).int(0).toByteArray()).int() } }
            if (found !in 1..65535) throw NfsException(R.string.nfs_error_version)
            return found
        }

        fun connect(port: Int, user: RpcUser) = try {
            RpcConnection(host, port, user)
        } catch (e: IOException) {
            throw NfsException(R.string.nfs_error_unreachable, cause = e)
        }

        private inline fun <T> asked(action: () -> T): T = try {
            action()
        } catch (e: RpcRefused) {
            throw e.said()
        } catch (e: IOException) {
            throw NfsException(R.string.nfs_error_unreachable, cause = e)
        }

        companion object {
            fun of(host: String): Address {
                val port = host.substringAfterLast(':', "").toIntOrNull()
                return if (port == null || host.count { it == ':' } > 1) Address(host, null) else Address(host.substringBeforeLast(':'), port)
            }
        }
    }

    companion object {
        fun exports(host: String): List<String> {
            val nobody = RpcUser(0, 0)
            val address = Address.of(host)
            address.connect(address.port ?: address.portOf(MOUNT, nobody), nobody).use { on ->
                val answer = try {
                    on.call(MOUNT, 3, EXPORT, ByteArray(0))
                } catch (e: RpcRefused) {
                    throw e.said()
                }
                val names = mutableListOf<String>()
                while (answer.bool()) {
                    names += answer.string()
                    // Who may use it, one by one.
                    while (answer.bool()) answer.string()
                }
                return names
            }
        }

        private fun RpcRefused.said() = NfsException(
            when (reason) {
                RpcRefused.Reason.NOT_ALLOWED -> R.string.nfs_error_refused
                RpcRefused.Reason.NOT_OFFERED -> R.string.nfs_error_version
                RpcRefused.Reason.FAILED -> R.string.nfs_error_other
            },
            message.orEmpty(), this,
        )

        private const val LARGEST_PIECE = 256 * 1024
        private const val SMALLEST_PIECE = 4 * 1024
        private const val LIST_BYTES = 32 * 1024

        private const val SERVICE_LIST_PORT = 111
        private const val NFS_PORT = 2049

        private const val SERVICE_LIST = 100000
        private const val NFS = 100003
        private const val MOUNT = 100005
        private const val GETPORT = 3
        private const val TCP = 6
        private const val MNT = 1
        private const val EXPORT = 5

        private const val GETATTR = 1
        private const val LOOKUP = 3
        private const val READ = 6
        private const val WRITE = 7
        private const val CREATE = 8
        private const val MKDIR = 9
        private const val REMOVE = 12
        private const val READDIR = 16
        private const val FSSTAT = 18
        private const val FSINFO = 19
        private const val COMMIT = 21

        private const val UNCHECKED = 0
        private const val GUARDED = 1
        private const val UNSTABLE = 0
        private const val FILE_SYNC = 2
        private const val BY_SERVER = 1

        private const val FILE_MODE = 0x1B4 // rw-rw-r--
        private const val FOLDER_MODE = 0x1FD // rwxrwxr-x

        private const val ATTRIBUTES = 84
        private const val ATTRIBUTES_BEFORE = 24

        /** How far into its attributes a file's size is. */
        private const val SIZE_AT = 20
    }
}

/**
 * Writes a file from [at] on, a good piece at a time.
 *
 * What the server has only in its memory is kept here as well until it is on the disk, because a server that
 * starts again has forgotten it.
 */
internal class NfsOutput(private val nfs: NfsSession, private val file: ByteArray, private var at: Long) : OutputStream() {
    private val piece = ByteArray(nfs.writeSize)
    private var filled = 0

    /** After the end, or after something that can't be mended. */
    private var over = false

    private class Kept(val at: Long, val data: ByteArray, val run: Long)

    private val kept = ArrayDeque<Kept>()
    private var keptBytes = 0

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        var from = off
        while (from < off + len) {
            if (filled == piece.size) send()
            val some = minOf(piece.size - filled, off + len - from)
            System.arraycopy(b, from, piece, filled, some)
            filled += some
            from += some
        }
    }

    override fun flush() {
        send()
        settle()
    }

    private fun send() {
        while (filled > 0) {
            val written = saying { nfs.write(file, at, piece, filled) }
            if (!written.onDisk) {
                kept += Kept(at, piece.copyOf(written.bytes), written.run)
                keptBytes += written.bytes
            }
            at += written.bytes
            filled -= written.bytes
            System.arraycopy(piece, written.bytes, piece, 0, filled)
        }
        if (keptBytes >= MOST_KEPT) settle()
    }

    private fun settle() {
        if (kept.isEmpty()) return
        val run = saying { nfs.commit(file) }
        while (kept.isNotEmpty()) {
            val one = kept.first()
            var done = if (one.run == run) one.data.size else 0
            while (done < one.data.size) {
                done += saying { nfs.write(file, one.at + done, one.data, one.data.size - done, done, onDisk = true) }.bytes
            }
            kept.removeFirst()
            keptBytes -= one.data.size
        }
    }

    override fun close() {
        if (over) return
        flush()
        over = true
    }

    private inline fun <T> saying(action: () -> T): T = try {
        if (over) throw IOException("closed")
        action()
    } catch (e: IOException) {
        over = true
        throw (e as? NfsStatus)?.said(writing = true) ?: e
    }

    private companion object {
        const val MOST_KEPT = 4 * 1024 * 1024
    }
}
