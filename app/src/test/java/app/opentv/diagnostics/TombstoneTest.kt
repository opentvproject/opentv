/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayOutputStream

class TombstoneTest {
    @Test
    fun `the thread it happened in, and where it was`() {
        assertThat(Tombstone.tell(DECODER)).isEqualTo(
            """
            |SIGSEGV, thread CodecLooper
            |    native: libcodec2_client.so android::Codec2Client::Component::queue
            |    native: libvendor.so 0x1f40
            """.trimMargin(),
        )
    }

    @Test
    fun `what it said last is there, without any address in it`() {
        val record = message { number(6, 7); part(10) { text(2, "SIGABRT") }; text(14, "can't open http://tv.example.com:8080/live/alex/secret/1.ts") }
        val told = Tombstone.tell(record)
        assertThat(told).startsWith("SIGABRT\ncan't open ")
        assertThat(told).doesNotContain("example")
        assertThat(told).doesNotContain("secret")
    }

    @Test
    fun `nothing comes of what is cut off or something else`() {
        assertThat(Tombstone.tell(ByteArray(0))).isEmpty()
        assertThat(Tombstone.tell(DECODER.copyOf(DECODER.size - 3))).isEmpty()
        assertThat(Tombstone.tell("No tombstone at all.".toByteArray())).isEmpty()
    }

    companion object {
        /** Writes such a message, the way Android does. */
        private class Writer {
            val out = ByteArrayOutputStream()
            fun raw(value: Long) {
                var left = value
                while (left > 0x7f) { out.write((left and 0x7f or 0x80).toInt()); left = left ushr 7 }
                out.write(left.toInt())
            }
            fun number(field: Int, value: Long) { raw((field shl 3).toLong()); raw(value) }
            fun bytes(field: Int, value: ByteArray) { raw((field shl 3 or 2).toLong()); raw(value.size.toLong()); out.write(value) }
            fun text(field: Int, value: String) = bytes(field, value.toByteArray())
            fun part(field: Int, content: Writer.() -> Unit) = bytes(field, message(content))
        }

        private fun message(content: Writer.() -> Unit): ByteArray = Writer().apply(content).out.toByteArray()

        private fun Writer.thread(id: Long, name: String, content: Writer.() -> Unit) =
            part(16) { number(1, id); part(2) { number(1, id); text(2, name); content() } }

        val DECODER = message {
            text(2, "Android/box/box:14/fingerprint")
            number(5, 4711); number(6, 4720)
            part(10) { number(1, 11); text(2, "SIGSEGV") }
            thread(4711, "app.opentv") { part(4) { text(4, "__epoll_pwait"); text(6, "/apex/com.android.runtime/lib64/bionic/libc.so") } }
            thread(4720, "CodecLooper") {
                part(3) { text(1, "x0"); number(2, 1L shl 40) }
                part(4) {
                    number(1, 0xb8658)
                    text(4, "android::Codec2Client::Component::queue(std::__1::list<int>*, int)")
                    number(5, 316)
                    text(6, "/system/lib64/libcodec2_client.so")
                }
                part(4) { number(1, 8000); text(6, "/vendor/lib64/libvendor.so") }
            }
        }
    }
}
