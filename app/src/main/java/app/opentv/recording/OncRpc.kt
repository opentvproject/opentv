/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.random.Random

/*
 * Remote procedure calls as NFS makes them: RFC 5531, with the values written down as RFC 4506 has it,
 * four bytes at a time and the highest first.
 */

/** The values that go into a call. */
internal class XdrOut {
    private val bytes = ByteArrayOutputStream()

    fun int(value: Int) = apply { for (shift in 24 downTo 0 step 8) bytes.write(value ushr shift) }
    fun long(value: Long) = apply { int((value ushr 32).toInt()).int(value.toInt()) }
    fun bool(value: Boolean) = int(if (value) 1 else 0)

    /** Bytes whose number both sides know. */
    fun fixed(value: ByteArray, offset: Int = 0, length: Int = value.size) = apply {
        bytes.write(value, offset, length)
        repeat(padding(length)) { bytes.write(0) }
    }

    fun opaque(value: ByteArray, offset: Int = 0, length: Int = value.size) = int(length).fixed(value, offset, length)
    fun string(value: String) = opaque(value.toByteArray())

    fun toByteArray(): ByteArray = bytes.toByteArray()
}

/** The values that come back. Reading past the end is an [IOException], as is a length that can't be. */
internal class XdrIn(private val bytes: ByteArray) {
    private var at = 0

    fun int(): Int {
        need(4)
        var value = 0
        repeat(4) { value = (value shl 8) or (bytes[at++].toInt() and 0xFF) }
        return value
    }

    fun long(): Long = (int().toLong() shl 32) or (int().toLong() and 0xFFFFFFFFL)
    fun bool(): Boolean = int() != 0

    fun fixed(length: Int): ByteArray {
        val from = at
        skip(length)
        return bytes.copyOfRange(from, from + length)
    }

    fun skip(length: Int) {
        need(length)
        at += length
        // The last value may do without.
        at = minOf(at + padding(length), bytes.size)
    }

    fun opaque(): ByteArray = fixed(int())
    fun string(): String = String(opaque(), Charsets.UTF_8)

    /** Puts bytes of a known number straight where they are wanted, and returns that number. */
    fun opaqueInto(target: ByteArray, offset: Int, most: Int): Int {
        val length = int()
        need(length)
        if (length > most) throw IOException("More data than was asked for")
        System.arraycopy(bytes, at, target, offset, length)
        skip(length)
        return length
    }

    private fun need(length: Int) {
        if (length < 0 || length > bytes.size - at) throw IOException("The answer is cut short")
    }
}

private fun padding(length: Int) = (4 - length % 4) % 4

/** Who asks: the numbers that a user and a group have on the server. */
internal data class RpcUser(val uid: Int, val gid: Int)

/** The server has answered, and turned the call down. */
internal class RpcRefused(val reason: Reason) : IOException("RPC: $reason") {
    enum class Reason { NOT_ALLOWED, NOT_OFFERED, FAILED }
}

/** One connection to a server, for one call at a time. */
internal class RpcConnection(host: String, port: Int, user: RpcUser) : Closeable {
    private val socket = Socket()
    private val credentials = XdrOut().int(0).string("OpenTV").int(user.uid).int(user.gid).int(0).toByteArray()
    private val input: DataInputStream
    private var call = Random.nextInt()

    init {
        try {
            // Servers prefer callers from the low ports, which most systems keep from ordinary apps. Where
            // one is to be had, no setting has to be changed on the server.
            for (i in 1..3) if (runCatching { socket.bind(InetSocketAddress(Random.nextInt(700, 1023))) }.isSuccess) break
            socket.tcpNoDelay = true
            socket.soTimeout = ANSWER_MILLIS
            socket.connect(InetSocketAddress(host, port), CONNECT_MILLIS)
            input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e as? IOException ?: IOException(e)
        }
    }

    @Synchronized
    fun call(program: Int, version: Int, procedure: Int, arguments: ByteArray): XdrIn {
        val id = ++call
        val header = XdrOut().int(id).int(CALL).int(RPC_VERSION).int(program).int(version).int(procedure)
            .int(AUTH_SYS).opaque(credentials).int(AUTH_NONE).int(0).toByteArray()
        val message = ByteArray(4 + header.size + arguments.size)
        XdrOut().int(LAST_PIECE or (message.size - 4)).toByteArray().copyInto(message)
        header.copyInto(message, 4)
        arguments.copyInto(message, 4 + header.size)
        socket.getOutputStream().run { write(message); flush() }

        while (true) {
            val reply = XdrIn(readMessage())
            if (reply.int() != id || reply.int() != REPLY) continue
            if (reply.int() != ACCEPTED) {
                throw RpcRefused(if (reply.int() == AUTH_ERROR) RpcRefused.Reason.NOT_ALLOWED else RpcRefused.Reason.NOT_OFFERED)
            }
            reply.int()
            reply.opaque()
            when (reply.int()) {
                SUCCESS -> return reply
                PROGRAM_UNKNOWN, VERSION_UNKNOWN, PROCEDURE_UNKNOWN -> throw RpcRefused(RpcRefused.Reason.NOT_OFFERED)
                else -> throw RpcRefused(RpcRefused.Reason.FAILED)
            }
        }
    }

    /** A message comes in one or more pieces, each with its length in front. */
    private fun readMessage(): ByteArray {
        var message = ByteArray(0)
        while (true) {
            val mark = input.readInt()
            val length = mark and Int.MAX_VALUE
            if (length > LONGEST_MESSAGE - message.size) throw IOException("The answer is too long")
            val from = message.size
            message = message.copyOf(from + length)
            input.readFully(message, from, length)
            if (mark and LAST_PIECE != 0) return message
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    private companion object {
        const val CONNECT_MILLIS = 6_000
        const val ANSWER_MILLIS = 30_000
        const val LONGEST_MESSAGE = 4 * 1024 * 1024
        const val LAST_PIECE = Int.MIN_VALUE

        const val RPC_VERSION = 2
        const val CALL = 0
        const val REPLY = 1
        const val ACCEPTED = 0
        const val AUTH_ERROR = 1
        const val AUTH_NONE = 0
        const val AUTH_SYS = 1
        const val SUCCESS = 0
        const val PROGRAM_UNKNOWN = 1
        const val VERSION_UNKNOWN = 2
        const val PROCEDURE_UNKNOWN = 3
    }
}
