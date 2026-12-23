/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * One message on a Cast connection.
 *
 * A Chromecast or Google TV listens on port 8009 for a TLS connection carrying length-prefixed
 * protocol buffer messages. Each has a sender, a receiver, a namespace (which conversation it
 * belongs to: connection, heartbeat, receiver, media) and a JSON payload. That is the whole
 * wire format a sender needs, so it is written out here by hand: six fields do not justify a
 * protobuf library, and Google's own Cast library is not open source and needs Play Services,
 * which plenty of the boxes OpenTV runs on do not have.
 */
data class CastMessage(
    val source: String,
    val destination: String,
    val namespace: String,
    val payload: String,
) {
    /** The message as protobuf bytes, without the length prefix. */
    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        out.writeVarintField(FIELD_PROTOCOL_VERSION, 0) // CASTV2_1_0
        out.writeStringField(FIELD_SOURCE, source)
        out.writeStringField(FIELD_DESTINATION, destination)
        out.writeStringField(FIELD_NAMESPACE, namespace)
        out.writeVarintField(FIELD_PAYLOAD_TYPE, 0) // STRING
        out.writeStringField(FIELD_PAYLOAD_UTF8, payload)
        return out.toByteArray()
    }

    /** Writes the message with its four-byte big-endian length in front, as the socket wants it. */
    fun writeTo(stream: OutputStream) {
        val body = encode()
        val framed = ByteArray(4 + body.size)
        framed[0] = (body.size ushr 24).toByte()
        framed[1] = (body.size ushr 16).toByte()
        framed[2] = (body.size ushr 8).toByte()
        framed[3] = body.size.toByte()
        body.copyInto(framed, 4)
        // One write: two would let another thread's message land between the length and the body.
        stream.write(framed)
        stream.flush()
    }

    companion object {
        const val NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
        const val NS_MEDIA = "urn:x-cast:com.google.cast.media"

        /** The largest message a receiver sends is a few kilobytes; anything huge is not Cast. */
        const val MAX_MESSAGE_BYTES = 1 shl 20

        private const val FIELD_PROTOCOL_VERSION = 1
        private const val FIELD_SOURCE = 2
        private const val FIELD_DESTINATION = 3
        private const val FIELD_NAMESPACE = 4
        private const val FIELD_PAYLOAD_TYPE = 5
        private const val FIELD_PAYLOAD_UTF8 = 6

        private const val WIRE_VARINT = 0
        private const val WIRE_FIXED64 = 1
        private const val WIRE_BYTES = 2
        private const val WIRE_FIXED32 = 5

        /** Reads one length-prefixed message. Throws [EOFException] when the connection has closed. */
        fun readFrom(stream: InputStream): CastMessage {
            val data = DataInputStream(stream)
            val length = data.readInt()
            if (length < 0 || length > MAX_MESSAGE_BYTES) throw java.io.IOException("Cast message of $length bytes")
            val body = ByteArray(length)
            data.readFully(body)
            return decode(body)
        }

        /** Parses protobuf bytes. Unknown fields are skipped, so a newer receiver's extras are harmless. */
        fun decode(bytes: ByteArray): CastMessage {
            var source = ""
            var destination = ""
            var namespace = ""
            var payload = ""
            var at = 0
            fun varint(): Long {
                var value = 0L
                var shift = 0
                while (true) {
                    if (at >= bytes.size || shift > 63) throw java.io.IOException("Bad Cast message")
                    val b = bytes[at++].toInt()
                    value = value or ((b and 0x7F).toLong() shl shift)
                    if (b and 0x80 == 0) return value
                    shift += 7
                }
            }
            while (at < bytes.size) {
                val key = varint().toInt()
                val field = key ushr 3
                when (key and 7) {
                    WIRE_VARINT -> varint()
                    WIRE_FIXED64 -> at += 8
                    WIRE_FIXED32 -> at += 4
                    WIRE_BYTES -> {
                        val length = varint().toInt()
                        if (length < 0 || at + length > bytes.size) throw java.io.IOException("Bad Cast message")
                        if (field in FIELD_SOURCE..FIELD_PAYLOAD_UTF8) {
                            val text = String(bytes, at, length, Charsets.UTF_8)
                            when (field) {
                                FIELD_SOURCE -> source = text
                                FIELD_DESTINATION -> destination = text
                                FIELD_NAMESPACE -> namespace = text
                                FIELD_PAYLOAD_UTF8 -> payload = text
                            }
                        }
                        at += length
                    }
                    else -> throw java.io.IOException("Bad Cast message")
                }
            }
            return CastMessage(source, destination, namespace, payload)
        }

        private fun ByteArrayOutputStream.writeVarint(value: Int) {
            var v = value
            while (true) {
                if (v and 0x7F.inv() == 0) { write(v); return }
                write((v and 0x7F) or 0x80)
                v = v ushr 7
            }
        }

        private fun ByteArrayOutputStream.writeVarintField(field: Int, value: Int) {
            writeVarint((field shl 3) or WIRE_VARINT)
            writeVarint(value)
        }

        private fun ByteArrayOutputStream.writeStringField(field: Int, value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            writeVarint((field shl 3) or WIRE_BYTES)
            writeVarint(bytes.size)
            write(bytes)
        }
    }
}
