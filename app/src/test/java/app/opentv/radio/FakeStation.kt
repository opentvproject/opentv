/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import android.media.MediaFormat
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList

/** Sends silent MP3 for as long as anybody listens, with a song title in between as stations do. */
internal class FakeStation : Closeable {
    val paths = CopyOnWriteArrayList<String>()
    val open = AtomicInteger()
    val mostOpen = AtomicInteger()
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val listener = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { listener.use { runCatching { play(it) } } }
            }
        }
    }

    private fun play(listener: Socket) {
        val lines = listener.getInputStream().bufferedReader()
        paths += lines.readLine().split(' ')[1]
        while (lines.readLine().isNotEmpty()) Unit
        // The end of the last connection and the start of this one arrive on two threads. What matters
        // is which the app did first, so the end is given a moment to be noticed.
        for (wait in 1..15) if (wait <= 3 || open.get() > 0) Thread.sleep(10)
        mostOpen.accumulateAndGet(open.incrementAndGet(), ::maxOf)
        val gone = AtomicBoolean()
        val hungUp = { if (gone.compareAndSet(false, true)) open.decrementAndGet() }
        // Nothing more is asked on a connection that carries a stream: reading on it ends with it.
        thread(isDaemon = true) {
            runCatching { listener.getInputStream().read() }
            hungUp()
        }
        try {
            val out = listener.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nicy-metaint: $BLOCK\r\n\r\n".toByteArray())
            val title = "StreamTitle='The Example Band - A Song';".toByteArray()
            val metadata = ByteArray(1 + 48).also { it[0] = 3; title.copyInto(it, 1) }
            while (true) {
                out.write(ByteArray(BLOCK).also { block -> for (at in 0 until BLOCK step FRAME) HEADER.copyInto(block, at) })
                out.write(metadata)
                out.flush()
                Thread.sleep(5)
            }
        } finally {
            hungUp()
        }
    }

    override fun close() = socket.close()

    companion object {
        /** Every device can play MP3. Robolectric's can play nothing until it is told. */
        fun addDecoder() {
            val mp3 = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_MPEG, 48_000, 2)
            ShadowMediaCodecList.addCodec(
                MediaCodecInfoBuilder.newBuilder().setName("test.mp3.decoder").setCapabilities(
                    MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(mp3).build(),
                ).build(),
            )
        }

        /** MPEG 1 layer III, 128 kbit/s, 48 kHz: a round number of bytes a frame. */
        private val HEADER = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x94.toByte(), 0x00)
        private const val FRAME = 384
        private const val BLOCK = FRAME * 10
    }
}
