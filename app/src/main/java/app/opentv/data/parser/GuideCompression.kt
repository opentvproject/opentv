/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.parser

import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import org.tukaani.xz.MemoryLimitException
import org.tukaani.xz.XZInputStream

/**
 * Turns a downloaded guide into a plain XML stream, whatever it was compressed with.
 *
 * The format is decided by the first bytes of the body, never by the URL or the
 * Content-Type: providers gzip `xmltv.php` without saying so, `.gz` URLs are sometimes served
 * already decompressed by a proxy, and `.xz` files go out as `application/octet-stream`. Magic
 * bytes are the only thing that is always right.
 *
 * Everything streams. A national guide is 150 MB+ of XML; only the decoder's own window is
 * held in memory (for xz that is the dictionary, 8 MiB at the default preset).
 */
object GuideCompression {

    enum class Format { PLAIN, GZIP, XZ, ZIP }

    private val XZ_MAGIC = byteArrayOf(0xFD.toByte(), 0x37, 0x7A, 0x58, 0x5A, 0x00)
    private const val SNIFF_BYTES = 6

    /**
     * Upper bound on what an xz guide may ask for to decode. `xz -9` needs about 65 MiB; a
     * file wanting more than this is either hostile or made for a desktop, and would take a
     * TV stick's heap down with it. Over the limit the feed fails with a readable message.
     */
    internal const val XZ_MEMORY_LIMIT_KIB = 80 * 1024

    fun sniff(head: ByteArray, length: Int = head.size): Format {
        fun at(i: Int) = if (i < length) head[i].toInt() and 0xFF else -1
        return when {
            at(0) == 0x1F && at(1) == 0x8B -> Format.GZIP
            length >= XZ_MAGIC.size && XZ_MAGIC.indices.all { head[it] == XZ_MAGIC[it] } -> Format.XZ
            // Local file header. An empty archive (PK 05 06) has nothing to read anyway.
            at(0) == 0x50 && at(1) == 0x4B && at(2) == 0x03 && at(3) == 0x04 -> Format.ZIP
            else -> Format.PLAIN
        }
    }

    /** Wraps [raw] in the right decoder. The returned stream owns [raw] and closes it. */
    fun open(raw: InputStream): InputStream {
        val buffered = BufferedInputStream(raw, 8 * 1024)
        buffered.mark(SNIFF_BYTES)
        val head = ByteArray(SNIFF_BYTES)
        var n = 0
        while (n < SNIFF_BYTES) {
            val r = buffered.read(head, n, SNIFF_BYTES - n)
            if (r < 0) break
            n += r
        }
        buffered.reset()
        return when (sniff(head, n)) {
            Format.GZIP -> GZIPInputStream(buffered, 64 * 1024)
            Format.XZ -> openXz(buffered)
            Format.ZIP -> openZip(buffered)
            Format.PLAIN -> buffered
        }
    }

    /**
     * The dictionary size is in each block header, so the memory check happens on the first
     * read rather than here; the wrapper turns the library's KiB arithmetic into a sentence.
     */
    private fun openXz(input: InputStream): InputStream =
        object : FilterInputStream(XZInputStream(input, XZ_MEMORY_LIMIT_KIB)) {
            override fun read(): Int = explained { super.read() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = explained { super.read(b, off, len) }

            private inline fun <T> explained(block: () -> T): T = try {
                block()
            } catch (e: MemoryLimitException) {
                throw IOException(
                    "This .xz guide needs ${e.memoryNeeded / 1024} MB to unpack, more than " +
                        "OpenTV allows. Use a version compressed at a lower xz level, or the .gz one.",
                    e,
                )
            }
        }

    /** First file in the archive; guide zips hold one XML file. */
    private fun openZip(input: InputStream): InputStream {
        val zip = ZipInputStream(input)
        while (true) {
            val entry = zip.nextEntry ?: run {
                zip.close()
                throw IOException("The guide .zip contains no files.")
            }
            if (!entry.isDirectory) return zip
        }
    }
}
