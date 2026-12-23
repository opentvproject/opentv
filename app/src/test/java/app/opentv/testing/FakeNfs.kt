/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.testing

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A NAS that shares folders over NFS version 3, written after RFC 1813. The list of services, MOUNT and NFS
 * are all on one [port]. Everything is kept in memory, and what hasn't been committed is lost in a [restart].
 *
 * It was checked against the NFS client of macOS: [main] runs it by itself, and
 * `mount_nfs -o vers=3,tcp,port=2049,mountport=2049,nolocks localhost:/volume1/video <folder>` mounts it.
 */
class FakeNfs(private val exports: List<String> = listOf("/volume1/video"), wantedPort: Int = 0, private val everywhere: Boolean = false) : Closeable {

    class Node(val id: Long, val isFolder: Boolean) {
        val children = LinkedHashMap<String, Node>()
        var data = ByteArray(0)
        var onDisk = ByteArray(0)
        var mode = if (isFolder) 0x1ED else 0x1A4
        var uid = 0
        var gid = 0
        var changed = System.currentTimeMillis()
    }

    private fun listen(port: Int) = if (everywhere) ServerSocket(port) else ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"))
    private var server = listen(wantedPort)
    val port: Int = server.localPort
    val host: String get() = "127.0.0.1:$port"

    private val nodes = HashMap<Long, Node>()
    private val roots = HashMap<String, Node>()
    private var run = 1L
    private val open = CopyOnWriteArrayList<Socket>()

    /** Turns everybody away who hasn't got one of the low ports, as Linux does unless told otherwise. */
    @Volatile var refuses = false
    @Volatile var readOnly = false
    @Volatile var full = false
    @Volatile var hasVersion3 = true
    @Volatile var largestWrite = 128 * 1024

    /** Whether answers come in several pieces, as they may. The macOS client can't mount from a server that does so. */
    @Volatile var inPieces = true

    /** How many of the next calls are to be told to come again later. */
    @Volatile var later = 0

    /** Hangs up instead of answering the call that has this number, once. */
    @Volatile var hangUpAt = -1

    /** Every call as "NAME uid:gid". */
    val calls: List<String> @Synchronized get() = asked.toList()
    private val asked = ArrayList<String>()

    private var door: Thread

    init {
        for (e in exports) roots[e] = node(true)
        door = answer(server)
    }

    private fun answer(on: ServerSocket) = thread(isDaemon = true) {
        while (!on.isClosed) {
            val socket = try { on.accept() } catch (_: IOException) { break }
            open += socket
            thread(isDaemon = true) { runCatching { serve(socket) }; runCatching { socket.close() }; open -= socket }
        }
    }

    /** Without power. Nobody answers until [switchOn]. */
    fun switchOff() {
        shut()
        restart()
    }

    fun switchOn() {
        server = listen(port)
        door = answer(server)
    }

    /** See [Door.close]. */
    private fun shut() {
        server.close()
        door.join(5_000)
    }

    @Synchronized private fun node(folder: Boolean) = Node(nodes.size + 1L, folder).also { nodes[it.id] = it }

    /** What a file holds, or null if there is none. */
    @Synchronized fun file(path: String, export: String = exports.first()): ByteArray? = at(path, export)?.takeUnless { it.isFolder }?.data?.copyOf()
    @Synchronized fun names(path: String = "", export: String = exports.first()): List<String> = at(path, export)?.children?.keys?.toList().orEmpty()

    @Synchronized fun put(path: String, data: ByteArray, export: String = exports.first()) {
        var folder = roots.getValue(export)
        val parts = path.split('/')
        for (p in parts.dropLast(1)) folder = folder.children.getOrPut(p) { node(true) }
        folder.children.getOrPut(parts.last()) { node(false) }.let { it.data = data.copyOf(); it.onDisk = it.data }
    }

    private fun at(path: String, export: String): Node? =
        path.split('/').filter { it.isNotEmpty() }.fold(roots[export]) { n, part -> n?.children?.get(part) }

    /** The machine starts again: connections are gone, and so is what it had only in its memory. */
    @Synchronized fun restart() {
        run++
        for (n in nodes.values) n.data = n.onDisk
        hangUp()
    }

    fun hangUp() = open.forEach { runCatching { it.close() } }

    override fun close() {
        shut()
        hangUp()
    }

    // ---- the wire ----

    private class Out {
        val bytes = ByteArrayOutputStream()
        private val out = DataOutputStream(bytes)
        fun i(v: Int) = apply { out.writeInt(v) }
        fun l(v: Long) = apply { out.writeLong(v) }
        fun raw(b: ByteArray) = apply { out.write(b); repeat((4 - b.size % 4) % 4) { out.write(0) } }
        fun o(b: ByteArray) = i(b.size).raw(b)
        fun s(v: String) = o(v.toByteArray())
        val size get() = bytes.size()
    }

    private class In(bytes: ByteArray) {
        private val b = ByteBuffer.wrap(bytes)
        fun i() = b.getInt()
        fun l() = b.getLong()
        fun raw(n: Int) = ByteArray(n).also { b.get(it); repeat((4 - n % 4) % 4) { b.get() } }
        fun o() = raw(i())
        fun s() = String(o())
    }

    private fun serve(socket: Socket) {
        val input = DataInputStream(socket.getInputStream().buffered())
        val output = socket.getOutputStream()
        while (true) {
            val message = ByteArrayOutputStream()
            do {
                val mark = input.readInt()
                message.write(ByteArray(mark and 0x7FFFFFFF).also { input.readFully(it) })
            } while (mark >= 0)
            val call = In(message.toByteArray())
            val id = call.i()
            check(call.i() == 0 && call.i() == 2) { "not a call of RPC version 2" }
            val program = call.i(); val version = call.i(); val procedure = call.i()
            val flavour = call.i()
            val credentials = call.o()
            call.i(); call.o()
            var who = "nobody"; var uid = 65534; var gid = 65534
            if (flavour == 1) In(credentials).run { i(); s(); uid = i(); gid = i(); repeat(i()) { i() }; who = "$uid:$gid" }

            val reply = Out().i(id).i(1).i(0).i(0).i(0)
            val number = synchronized(this) { asked += "${NAMES[program to procedure] ?: "$program/$procedure"} $who"; asked.size }
            if (number == hangUpAt) { hangUpAt = -1; return }
            when {
                program == 100000 && version == 2 && procedure == 3 -> {
                    val wanted = call.i(); val v = call.i(); val transport = call.i()
                    reply.i(0).i(if (transport == 6 && v == 3 && hasVersion3 && (wanted == 100003 || wanted == 100005)) port else 0)
                }
                program !in listOf(100000, 100003, 100005) -> reply.i(1)
                version != 3 || !hasVersion3 -> reply.i(2).i(4).i(4)
                procedure == 0 -> reply.i(0)
                program == 100005 -> mount(procedure, call, reply)
                else -> synchronized(this) { nfs(procedure, call, reply, uid, gid) }
            }
            val bytes = reply.bytes.toByteArray()
            val framed = Out()
            val first = if (inPieces) bytes.size / 2 / 4 * 4 else 0
            if (first > 0) framed.i(first).raw(bytes.copyOf(first))
            framed.i(Int.MIN_VALUE or (bytes.size - first)).raw(bytes.copyOfRange(first, bytes.size))
            output.write(framed.bytes.toByteArray())
            output.flush()
        }
    }

    private fun mount(procedure: Int, call: In, reply: Out) {
        reply.i(0)
        when (procedure) {
            1 -> {
                val root = roots[call.s().trimEnd('/')]
                when {
                    root == null -> reply.i(2)
                    refuses -> reply.i(13)
                    else -> reply.i(0).o(handle(root)).i(1).i(1)
                }
            }
            5 -> {
                for (e in exports) reply.i(1).s(e).i(1).s("192.168.0.0/16").i(1).s("10.0.0.0/8").i(0)
                reply.i(0)
            }
        }
    }

    private fun handle(n: Node): ByteArray = ByteBuffer.allocate(20).putLong(0x0FE27A11L).putLong(n.id).putInt(7).array()

    private fun attributes(n: Node) = Out().i(if (n.isFolder) 2 else 1).i(n.mode).i(if (n.isFolder) 2 else 1).i(n.uid).i(n.gid)
        .l(if (n.isFolder) 4096 else n.data.size.toLong()).l(n.data.size.toLong()).i(0).i(0).l(77).l(n.id)
        .also { o -> repeat(3) { o.i((n.changed / 1000).toInt()).i((n.changed % 1000 * 1_000_000).toInt()) } }.bytes.toByteArray()

    private fun Out.after(n: Node?) = if (n == null) i(0) else i(1).raw(attributes(n))
    private fun Out.changes(n: Node?) = i(0).after(n)

    private class Failed(val status: Int) : Exception()

    private fun nfs(procedure: Int, call: In, reply: Out, uid: Int, gid: Int) {
        reply.i(0)
        fun node(): Node {
            val h = ByteBuffer.wrap(call.o())
            if (h.remaining() != 20 || h.getLong() != 0x0FE27A11L) throw Failed(10001)
            return nodes[h.getLong()] ?: throw Failed(70)
        }
        fun folder() = node().also { if (!it.isFolder) throw Failed(20) }
        fun writable() { if (readOnly) throw Failed(30); if (refuses) throw Failed(13) }
        fun settings(n: Node) {
            if (call.i() != 0) n.mode = call.i()
            if (call.i() != 0) n.uid = call.i()
            if (call.i() != 0) n.gid = call.i()
            if (call.i() != 0) call.l().let { n.data = n.data.copyOf(it.toInt()); n.onDisk = n.data }
            repeat(2) { if (call.i() == 2) call.l() }
        }
        val answer = Out()
        var about: Node? = null
        val status = try {
            if (later > 0) { later--; throw Failed(10008) }
            when (procedure) {
                1 -> answer.raw(attributes(node()))
                2 -> { val n = node(); about = n; writable(); settings(n); call.i(); answer.changes(n) }
                3 -> {
                    val f = folder(); about = f
                    val name = call.s()
                    val n = when (name) { "." -> f; ".." -> f; else -> f.children[name] ?: throw Failed(2) }
                    answer.o(handle(n)).after(n).after(f)
                }
                4 -> { val n = node(); answer.after(n).i(call.i() and if (readOnly) 0x23 else 0x3F) }
                6 -> {
                    val n = node(); about = n
                    if (n.isFolder) throw Failed(21)
                    val from = call.l(); val count = call.i()
                    val part = if (from >= n.data.size) ByteArray(0) else n.data.copyOfRange(from.toInt(), minOf(n.data.size.toLong(), from + minOf(count, 128 * 1024)).toInt())
                    answer.after(n).i(part.size).i(if (from + part.size >= n.data.size) 1 else 0).o(part)
                }
                7 -> {
                    val n = node(); about = n
                    writable()
                    if (full) throw Failed(28)
                    val at = call.l().toInt(); call.i(); val stable = call.i(); val all = call.o()
                    // Fewer than were sent, now and then.
                    val data = if (all.size > largestWrite) all.copyOf(largestWrite) else all
                    if (at + data.size > n.data.size) n.data = n.data.copyOf(at + data.size) else n.data = n.data.copyOf()
                    data.copyInto(n.data, at)
                    if (stable != 0) n.onDisk = n.data
                    n.changed = System.currentTimeMillis()
                    answer.changes(n).i(data.size).i(stable).l(run)
                }
                8, 9 -> {
                    val f = folder(); about = f
                    val name = call.s()
                    writable()
                    val making = procedure == 9
                    val there = f.children[name]
                    val how = if (making) 1 else call.i()
                    if (there != null && how != 0) throw Failed(17)
                    val n = there ?: node(making).also { it.uid = uid; it.gid = gid; f.children[name] = it }
                    if (how == 2) call.l() else settings(n)
                    answer.i(1).o(handle(n)).after(n).changes(f)
                }
                12, 13 -> {
                    val f = folder(); about = f
                    val name = call.s()
                    writable()
                    val n = f.children[name] ?: throw Failed(2)
                    if (n.isFolder != (procedure == 13)) throw Failed(if (n.isFolder) 21 else 20)
                    if (n.children.isNotEmpty()) throw Failed(66)
                    f.children.remove(name)
                    nodes.remove(n.id)
                    answer.changes(f)
                }
                14 -> {
                    val f = folder(); val name = call.s(); val to = folder(); val new = call.s()
                    writable()
                    to.children[new] = f.children.remove(name) ?: throw Failed(2)
                    answer.changes(f).changes(to)
                }
                16, 17 -> {
                    val f = folder(); about = f
                    val from = call.l().toInt(); call.raw(8)
                    val most = if (procedure == 17) { call.i(); call.i() } else call.i()
                    answer.after(f).l(1)
                    val all = listOf("." to f, ".." to f) + f.children.map { it.key to it.value }
                    var k = from
                    while (k < all.size) {
                        val (name, n) = all[k]
                        val one = Out().i(1).l(n.id).s(name).l(k + 1L)
                        if (procedure == 17) one.after(n).i(1).o(handle(n))
                        if (answer.size + one.size + 128 > most) break
                        answer.raw(one.bytes.toByteArray())
                        k++
                    }
                    answer.i(0).i(if (k >= all.size) 1 else 0)
                }
                18 -> answer.after(node()).l(8_000_000_000_000).l(3_000_000_000_000).l(if (full) 0 else 2_500_000_000_000).l(1_000_000).l(900_000).l(900_000).i(0)
                19 -> answer.after(node()).i(128 * 1024).i(128 * 1024).i(4096).i(128 * 1024).i(128 * 1024).i(4096).i(8192).l(Long.MAX_VALUE).i(0).i(1_000_000).i(0x1B)
                20 -> answer.after(node()).i(32000).i(255).i(1).i(1).i(0).i(1)
                21 -> { val n = node(); about = n; n.onDisk = n.data; answer.changes(n).l(run) }
                else -> throw Failed(10004)
            }
            0
        } catch (e: Failed) {
            e.status
        }
        reply.i(status)
        if (status == 0) reply.raw(answer.bytes.toByteArray())
        else when (procedure) {
            1 -> Unit
            2, 7, 8, 9, 12, 13, 21 -> reply.changes(about)
            14 -> reply.changes(null).changes(null)
            else -> reply.after(about)
        }
    }

    companion object {
        private val NAMES = mapOf(
            (100000 to 3) to "GETPORT", (100005 to 1) to "MNT", (100005 to 5) to "EXPORT",
            (100003 to 1) to "GETATTR", (100003 to 2) to "SETATTR", (100003 to 3) to "LOOKUP", (100003 to 4) to "ACCESS",
            (100003 to 6) to "READ", (100003 to 7) to "WRITE", (100003 to 8) to "CREATE", (100003 to 9) to "MKDIR",
            (100003 to 12) to "REMOVE", (100003 to 13) to "RMDIR", (100003 to 14) to "RENAME", (100003 to 16) to "READDIR",
            (100003 to 17) to "READDIRPLUS", (100003 to 18) to "FSSTAT", (100003 to 19) to "FSINFO", (100003 to 20) to "PATHCONF",
            (100003 to 21) to "COMMIT",
        )

        /**
         * Runs by itself until it is stopped, for a phone or a television: FakeNfs [port]. Says what it is asked.
         * Takes a word on the next port, from this machine only: "off", "on", "full", "room", "refuse", "allow", "hangup".
         */
        @JvmStatic
        fun main(args: Array<String>) {
            val nas = FakeNfs(listOf("/volume1/video", "/volume1/photo"), args.firstOrNull()?.toInt() ?: 2049, everywhere = true)
            nas.inPieces = false
            println("A pretend NAS on port ${nas.port}")
            val orders = ServerSocket(nas.port + 1, 5, InetAddress.getByName("127.0.0.1"))
            thread(isDaemon = true) {
                while (true) orders.accept().use { from ->
                    val word = from.getInputStream().bufferedReader().readLine().orEmpty().trim()
                    when (word) {
                        "off" -> nas.switchOff()
                        "on" -> nas.switchOn()
                        "full" -> nas.full = true
                        "room" -> nas.full = false
                        "refuse" -> nas.refuses = true
                        "allow" -> nas.refuses = false
                        "hangup" -> nas.hangUp()
                    }
                    from.getOutputStream().write("$word\n".toByteArray())
                }
            }
            var said = 0
            while (true) {
                Thread.sleep(1_000)
                val new = nas.calls.drop(said)
                if (new.isNotEmpty()) println(new.groupingBy { it }.eachCount().entries.joinToString { "${it.key} x${it.value}" })
                said += new.size
                System.out.flush()
            }
        }
    }
}
