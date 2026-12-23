/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import kotlin.random.Random

/** Writing to a NAS over SMB, whose connections come and go. */
class LastingOutputTest {
    /** The file on the NAS. */
    private var data = ByteArray(0)
    private var opened = 0
    private var open = 0
    private var writes = 0

    /** What goes wrong with the write that has this number. */
    private var trouble: (Int) -> Exception? = { null }

    private inner class Handle : RemoteFile {
        private var works = true

        init {
            opened++
            open++
        }

        override fun write(at: Long, data: ByteArray, length: Int) {
            check(works) { "A handle that has failed was used again" }
            trouble(++writes)?.let {
                works = false
                // Half of it got through.
                put(at.toInt(), data, length / 2)
                throw it
            }
            put(at.toInt(), data, length)
        }

        private fun put(at: Int, from: ByteArray, length: Int) {
            data = data.copyOf(maxOf(data.size, at + length))
            from.copyInto(data, at, 0, length)
        }

        override fun close() {
            open--
        }
    }

    private class Full : RuntimeException("full")

    private fun output(at: Long = 0, goOn: () -> Boolean = { true }) =
        LastingOutput(Handle(), at, Patience.toGoOn(goOn), { it is Full }) { Handle() }

    @Test
    fun `what was under way when the connection broke is written again, to the same place`() {
        val all = Random(1).nextBytes(3_000_000)
        trouble = { if (it == 3 || it == 7) IOException("reset") else if (it == 9) IllegalStateException("session deleted") else null }
        output().use { out -> for (from in all.indices step 70_000) out.write(all, from, minOf(70_000, all.size - from)) }

        assertThat(data).isEqualTo(all)
        assertThat(opened).isEqualTo(4)
        assertThat(open).isEqualTo(0)
    }

    @Test
    fun `it goes on where a file ends`() {
        val all = Random(2).nextBytes(500_000)
        data = all.copyOf(200_000)
        trouble = { if (it == 1) IOException("reset") else null }
        output(at = 200_000).use { it.write(all, 200_000, 300_000) }
        assertThat(data).isEqualTo(all)
    }

    @Test
    fun `a full NAS is not asked again, not even when it is closed`() {
        trouble = { if (it == 2) Full() else null }
        val out = output()
        assertThrows(IOException::class.java) { out.write(ByteArray(3_000_000)) }.let { assertThat(it).hasMessageThat().isEqualTo("full") }
        out.close()
        assertThat(writes).isEqualTo(2)
        assertThat(open).isEqualTo(0)
    }

    @Test
    fun `nobody waits for a NAS after the recording was stopped`() {
        trouble = { IOException("gone") }
        val out = output { false }
        val began = System.nanoTime()
        assertThrows(IOException::class.java) { out.write(ByteArray(3_000_000)) }
        out.close()
        assertThat(System.nanoTime() - began).isLessThan(1_000_000_000L)
        assertThat(open).isEqualTo(0)
    }
}
