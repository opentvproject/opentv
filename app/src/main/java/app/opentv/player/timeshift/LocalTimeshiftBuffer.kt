/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.timeshift

import android.content.Context
import android.util.Log
import app.opentv.player.StreamSpec
import app.opentv.recording.HlsCapture
import app.opentv.recording.HlsControl
import app.opentv.recording.HlsFetcher
import app.opentv.recording.HlsPlaylist
import app.opentv.recording.OkHttpHlsFetcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * OpenTV's own pause-and-rewind buffer for a live channel whose stream has no rewind window of its
 * own: the channel is captured to a rolling set of short chunk files on this device, listed as a
 * live HLS playlist the ordinary player plays from.
 *
 * The capture is the recorder's: the same reconnect-on-drop copy for a raw `.ts` endpoint, and the
 * same [HlsCapture] for an HLS one, writing into a [TsChunker] instead of a recording file. While
 * the player reads from here this is the only connection to the provider, so a one-connection
 * account keeps working.
 *
 * Disk use is capped twice (see [TimeshiftWindow]) and everything lives under the app's cache
 * directory: [stop] deletes it, and [cleanUpStale] clears anything a crash left behind.
 */
class LocalTimeshiftBuffer(
    context: Context,
    private val httpClient: OkHttpClient,
    private val streamUrl: String,
    private val userAgent: String,
    maxDurationMillis: Long,
) {
    private val dir = File(rootDir(context), "b${System.nanoTime()}")
    val playlistFile = File(dir, PLAYLIST)

    private val window = TimeshiftWindow(
        maxDurationMillis = maxDurationMillis,
        maxBytes = TimeshiftMath.diskBudget(rootDir(context).apply { mkdirs() }.usableSpace),
        maxChunkMillis = CHUNK_MILLIS * TsChunker.FORCE_FACTOR,
    )

    private val _ready = MutableStateFlow(false)

    /** True once the first chunk is listed and the playlist can be played. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val _failed = MutableStateFlow(false)

    /** True when the channel couldn't be buffered: nothing arrived, or nothing a chunk could be cut from. */
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    private val _bufferedMillis = MutableStateFlow(0L)
    val bufferedMillis: StateFlow<Long> = _bufferedMillis.asStateFlow()

    private val scope = CoroutineScope(Dispatchers.IO)
    private var job: Job? = null

    @Volatile
    private var call: Call? = null

    @Volatile
    private var stopped = false

    fun start() {
        if (job != null) return
        dir.mkdirs()
        job = scope.launch {
            val writer = ChunkWriter()
            try {
                capture(writer)
            } catch (t: Throwable) {
                if (!stopped) Log.w(TAG, "Timeshift capture ended (${t.javaClass.simpleName})")
            } finally {
                writer.closeQuietly()
                if (!stopped && !_ready.value) _failed.value = true
            }
        }
        // Nothing playable after a while is a stream this buffer can't take (fMP4, separate
        // sound, a refusal): say so rather than leave the viewer paused forever.
        scope.launch {
            delay(FIRST_CHUNK_TIMEOUT_MILLIS)
            if (!stopped && !_ready.value) _failed.value = true
        }
    }

    fun stop() {
        stopped = true
        runCatching { call?.cancel() }
        job?.cancel()
        job = null
        scope.launch { dir.deleteRecursively() }
    }

    private suspend fun capture(writer: ChunkWriter) {
        val spec = StreamSpec.parse(streamUrl)
        val headers = spec.requestHeaders(userAgent)
        val job = checkNotNull(kotlin.coroutines.coroutineContext[Job])
        var deadLegs = 0
        while (job.isActive && !stopped) {
            val request = Request.Builder()
                .url(spec.url)
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            val leg = httpClient.newCall(request).also { call = it }
            var playlist: HlsFetcher.Fetched? = null
            val bytes = try {
                leg.execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    if (HlsPlaylist.looksLikePlaylist(response.peekBody(SNIFF_BYTES).bytes())) {
                        playlist = HlsFetcher.Fetched(response.peekBody(MAX_PLAYLIST_BYTES).string(), response.request.url.toString())
                        return@use 0L
                    }
                    val input = response.body?.byteStream() ?: throw IOException("Empty response")
                    val buffer = ByteArray(BUFFER_BYTES)
                    var total = 0L
                    while (job.isActive && !stopped) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        writer.write(buffer, 0, read)
                        total += read
                    }
                    total
                }
            } catch (e: IOException) {
                if (stopped) return
                0L
            }
            playlist?.let { first ->
                val control = object : HlsControl {
                    override fun shouldStop() = stopped || !job.isActive
                    override fun sleep(millis: Long) {
                        val until = System.currentTimeMillis() + millis
                        while (!shouldStop() && System.currentTimeMillis() < until) Thread.sleep(SLEEP_STEP_MILLIS)
                    }
                }
                HlsCapture(OkHttpHlsFetcher(httpClient, headers) { call = it }, writer, control).run(first)
                return
            }
            if (bytes <= 0L) {
                if (++deadLegs >= MAX_DEAD_LEGS) return
                delay(RECONNECT_MILLIS)
            } else {
                deadLegs = 0
            }
        }
    }

    /** Feeds the chunker and turns its cuts into files, a shorter window and a fresh playlist. */
    private inner class ChunkWriter : OutputStream() {
        private var out: FileOutputStream? = null
        private var bytes = 0L

        private val chunker = TsChunker(CHUNK_MILLIS, object : TsChunker.Sink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                val stream = out ?: FileOutputStream(File(dir, window.nextFileName())).also { out = it }
                stream.write(bytes, offset, length)
                this@ChunkWriter.bytes += length
            }

            override fun cut(durationMillis: Long) {
                out?.close()
                out = null
                val dropped = window.add(durationMillis, this@ChunkWriter.bytes)
                this@ChunkWriter.bytes = 0
                dropped.forEach { File(dir, it.fileName).delete() }
                writePlaylist()
                _bufferedMillis.value = window.durationMillis
                _ready.value = true
            }
        })

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (stopped) throw IOException("stopped")
            chunker.feed(b, off, len)
        }

        fun closeQuietly() {
            runCatching { out?.close() }
            out = null
        }
    }

    /** Replaces the playlist in one step, so the player never reads a half-written one. */
    private fun writePlaylist() {
        if (stopped) return
        val tmp = File(dir, "$PLAYLIST.tmp")
        tmp.writeText(window.playlist())
        if (!tmp.renameTo(playlistFile)) {
            playlistFile.delete()
            tmp.renameTo(playlistFile)
        }
    }

    companion object {
        private const val TAG = "OpenTV"
        private const val PLAYLIST = "live.m3u8"

        /** Chunk length: short enough that "Live" is close to live, long enough to keep the playlist small. */
        const val CHUNK_MILLIS = 4_000L

        /** How close to the newest chunk "Live" plays. One and a half chunks: never waiting on a file being written. */
        const val LIVE_OFFSET_MILLIS = 6_000L

        private const val FIRST_CHUNK_TIMEOUT_MILLIS = 25_000L
        private const val BUFFER_BYTES = 64 * 1024
        private const val SNIFF_BYTES = 16L
        private const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024
        private const val MAX_DEAD_LEGS = 5
        private const val RECONNECT_MILLIS = 1_000L
        private const val SLEEP_STEP_MILLIS = 100L

        fun rootDir(context: Context): File = File(context.cacheDir, "timeshift")

        /** Deletes buffers left behind by a process that died mid-timeshift. Safe to call at start-up. */
        fun cleanUpStale(context: Context) {
            runCatching { rootDir(context).deleteRecursively() }
        }
    }
}
