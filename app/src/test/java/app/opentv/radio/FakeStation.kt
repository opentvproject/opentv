/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList

/** Sends silent MP3 for as long as anybody listens, with a song title in between as stations do. */
internal class FakeStation : Closeable {
    val paths = CopyOnWriteArrayList<String>()
    /** What is answered instead for some paths: an HTTP status, or nothing at all for 0. */
    val refuses = ConcurrentHashMap<String, Int>()
    val open = AtomicInteger()
    val mostOpen = AtomicInteger()
    private val selector = Selector.open()
    private val server = ServerSocketChannel.open().apply {
        configureBlocking(false)
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        register(selector, SelectionKey.OP_ACCEPT)
    }
    val url = "http://127.0.0.1:${(server.localAddress as InetSocketAddress).port}"
    private val listeners = LinkedHashMap<SocketChannel, Listener>()
    private val input = ByteBuffer.allocate(4_096)
    private val failure = AtomicReference<Throwable?>()
    private val keeper = thread(isDaemon = true, name = "station-${server.localAddress}") { serve() }

    private class Listener(val channel: SocketChannel) {
        val request = ByteArrayOutputStream()
        var path: String? = null
        var playing = false
        var pending: ByteBuffer? = null
        var refusal: Int? = null
    }

    private fun serve() {
        try {
            while (server.isOpen) {
                selector.select(5)
                val ready = selector.selectedKeys().toList()
                selector.selectedKeys().clear()
                for (key in ready) if (key.isValid && key.isReadable) read(key.attachment() as Listener)
                for (key in ready) if (key.isValid && key.isAcceptable) accept()
                // Drain existing disconnects on the same thread before counting replacement streams.
                for (listener in listeners.values.toList()) if (listener.playing) read(listener)
                for (listener in listeners.values.toList()) {
                    val path = listener.path
                    if (!listener.playing && path != null) {
                        listener.playing = true
                        mostOpen.accumulateAndGet(open.incrementAndGet(), ::maxOf)
                        paths += path
                        listener.refusal = refuses[path]
                        listener.pending = ByteBuffer.wrap(
                            listener.refusal?.let { "HTTP/1.1 $it No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray() } ?: RESPONSE,
                        )
                    }
                    if (listener.playing) write(listener)
                }
            }
        } catch (problem: Throwable) {
            if (server.isOpen) failure.set(problem)
        } finally {
            listeners.values.toList().forEach(::end)
            server.close()
            selector.close()
        }
    }

    private fun accept() {
        var channel = server.accept()
        while (channel != null) {
            channel.configureBlocking(false)
            val listener = Listener(channel)
            listeners[channel] = listener
            channel.register(selector, SelectionKey.OP_READ, listener)
            channel = server.accept()
        }
    }

    private fun read(listener: Listener) {
        try {
            input.clear()
            val count = listener.channel.read(input)
            if (count < 0) {
                end(listener)
            } else if (count > 0 && listener.path == null) {
                listener.request.write(input.array(), 0, count)
                val request = listener.request.toString("ISO-8859-1")
                if ("\r\n\r\n" in request) {
                    listener.path = request.substringBefore("\r\n").split(' ').getOrNull(1)
                    if (listener.path == null) end(listener)
                }
            }
        } catch (_: IOException) {
            end(listener)
        }
    }

    private fun write(listener: Listener) {
        if (listener.refusal == 0) return
        try {
            val pending = listener.pending ?: ByteBuffer.wrap(SOUND).also { listener.pending = it }
            listener.channel.write(pending)
            if (!pending.hasRemaining()) listener.pending = null
            if (listener.pending == null && listener.refusal != null) end(listener)
        } catch (_: IOException) {
            end(listener)
        }
    }

    private fun end(listener: Listener) {
        if (listeners.remove(listener.channel) == null) return
        if (listener.playing) open.decrementAndGet()
        listener.channel.close()
    }

    override fun close() {
        server.close()
        selector.wakeup()
        keeper.join(5_000)
        check(!keeper.isAlive) { "The fake station did not stop" }
        failure.get()?.let { throw AssertionError("The fake station failed", it) }
    }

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
        private val RESPONSE = "HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nicy-metaint: $BLOCK\r\n\r\n"
            .toByteArray(Charsets.US_ASCII)
        private val SOUND = ByteArray(BLOCK + 49).also { sound ->
            for (at in 0 until BLOCK step FRAME) HEADER.copyInto(sound, at)
            sound[BLOCK] = 3
            "StreamTitle='The Example Band - A Song';".toByteArray(Charsets.US_ASCII).copyInto(sound, BLOCK + 1)
        }
    }
}
