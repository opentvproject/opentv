/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.timeshift

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.opentv.player.PlaybackErrors
import app.opentv.player.Reopening
import app.opentv.player.Restarts
import app.opentv.player.StreamSpec
import app.opentv.player.StreamsInUse
import app.opentv.recording.HlsCapture
import app.opentv.recording.HlsControl
import app.opentv.recording.HlsFetcher
import app.opentv.recording.HlsPlaylist
import app.opentv.recording.HlsSegmentFeed
import app.opentv.recording.OkHttpHlsFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 * account keeps working. A channel that breaks off is waited for as long as the player would.
 *
 * Disk use is capped twice (see [TimeshiftWindow]) and everything lives under the app's cache
 * directory: [stop] deletes it, and [cleanUpStale] clears anything a crash left behind.
 */
internal class LocalTimeshiftBuffer(
    context: Context,
    private val httpClient: OkHttpClient,
    /** Where to get it first; null to ask. */
    private val streamUrl: String?,
    private val userAgent: String,
    maxDurationMillis: Long,
    /** Asks where to get it from now on, for a channel whose address may not work twice. Is told whether that has failed. */
    private val ask: (suspend (failed: Boolean) -> String?)? = null,
    /** What was on the screen when it was paused, for a channel in pieces. */
    private val pausedAt: Place? = null,
) {
    /** A place in a channel in pieces: so many [millis] into the piece with this [number]. */
    class Place(
        val number: Long,
        val millis: Long,
        /** The pieces from there on that the player knows of. */
        val pieces: HlsSegmentFeed.Known? = null,
    )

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

    /** Whether it has as much as it may hold, so that the oldest goes whenever something new comes. */
    @Volatile
    var isFull = false
        private set

    /**
     * Where to start playing it. A player stays a few pieces behind the newest, and what was on the
     * screen may still be there to begin with.
     */
    val startMillis: Long
        get() = pausedAt?.takeIf { it.number == firstCapture?.firstSequence }?.millis ?: 0L

    @Volatile
    private var firstCapture: HlsCapture? = null

    private val scope = CoroutineScope(Dispatchers.IO)
    private var job: Job? = null

    @Volatile
    private var call: Call? = null

    @Volatile
    private var stopped = false

    /** For a channel in pieces: the last one that has been saved. */
    private var lastPiece: Long? = pausedAt?.let { it.number - 1 }

    fun start() {
        if (job != null) return
        if (streamUrl != null) StreamsInUse.set(this, streamUrl)
        dir.mkdirs()
        job = scope.launch {
            val writer = ChunkWriter()
            try {
                capture(writer)
            } catch (t: Throwable) {
                if (!stopped) Log.w(TAG, "Timeshift capture ended (${t.javaClass.simpleName})")
            } finally {
                StreamsInUse.set(this@LocalTimeshiftBuffer, null)
                writer.closeQuietly()
                if (!_ready.value) _failed.value = !stopped else writePlaylist(over = true)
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
        StreamsInUse.set(this, null)
        runCatching { call?.cancel() }
        job?.cancel()
        job = null
        scope.launch { dir.deleteRecursively() }
    }

    /** Copies the channel until there is no more to be had of it, opening it again as often as it breaks off. */
    private suspend fun capture(writer: ChunkWriter) {
        val reopening = Reopening { tries ->
            // While there is nothing to watch yet, nobody would want to wait for long.
            if (_ready.value) Restarts.patientMillis(tries) else FIRST_WAIT_MILLIS.takeIf { tries < FIRST_TRIES }
        }
        var address = streamUrl
        while (!stopped) {
            val before = writer.received
            val began = SystemClock.elapsedRealtime()
            try {
                // Lets go of what has stopped working before asking: the server may have only one tuner.
                if (address == null) StreamsInUse.set(this, null)
                val from = address ?: ask?.invoke(reopening.failures > 0) ?: throw IOException("No address")
                StreamsInUse.set(this, from)
                val inPieces = copy(from, writer)
                // Those have been waited for already, and there is nowhere else to ask for more.
                if (inPieces && ask == null) return
            } catch (e: CancellationException) {
                throw e
            } catch (e: HlsPlaylist.Unsupported) {
                throw e
            } catch (e: Exception) {
                if (stopped) return
                Log.i(TAG, "Timeshift: the channel broke off (${e.javaClass.simpleName})")
            }
            if (ask != null) address = null
            writer.interrupted()
            delay(reopening.waitMillis(writer.received - before, SystemClock.elapsedRealtime() - began) ?: return)
        }
    }

    /** Copies what comes of [address] for as long as it comes. True if that was a playlist with the channel in pieces. */
    private suspend fun copy(address: String, writer: ChunkWriter): Boolean {
        val job = checkNotNull(kotlin.coroutines.coroutineContext[Job])
        val spec = StreamSpec.parse(address)
        val headers = spec.requestHeaders(userAgent)
        val request = Request.Builder()
            .url(spec.url)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        val playlist = httpClient.newCall(request).also { call = it }.execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val beginning = response.peekBody(PlaybackErrors.TELLING_BYTES).bytes()
            if (HlsPlaylist.looksLikePlaylist(beginning)) {
                return@use HlsFetcher.Fetched(response.peekBody(MAX_PLAYLIST_BYTES).string(), response.request.url.toString())
            }
            if (PlaybackErrors.isWebPage(response.header("Content-Type"), beginning)) throw IOException("A web page")
            val input = response.body?.byteStream() ?: throw IOException("Empty response")
            val buffer = ByteArray(BUFFER_BYTES)
            while (job.isActive && !stopped) {
                val read = input.read(buffer)
                if (read < 0) break
                writer.write(buffer, 0, read)
            }
            null
        } ?: return false
        val control = object : HlsControl {
            override fun shouldStop() = stopped || !job.isActive
            override fun sleep(millis: Long) {
                val until = System.currentTimeMillis() + millis
                while (!shouldStop() && System.currentTimeMillis() < until) Thread.sleep(SLEEP_STEP_MILLIS)
            }
            // One that has to be asked for is asked for again instead: its address may have stopped working.
            override fun waitMillis(tries: Int) =
                if (ask == null && _ready.value) Restarts.patientMillis(tries) else super.waitMillis(tries)
            override val outlastsEnd get() = ask == null
        }
        val capture = HlsCapture(
            OkHttpHlsFetcher(httpClient, headers) { call = it }, writer, control, lastPiece, writer::interrupted,
            known = pausedAt?.pieces,
            remux = { _, _ -> throw HlsPlaylist.Unsupported("The sound comes separately") },
        )
        if (writer.received == 0L) firstCapture = capture
        try {
            capture.run(playlist)
        } finally {
            lastPiece = capture.lastSequence
        }
        return true
    }

    /** Feeds the chunker and turns its cuts into files, a shorter window and a fresh playlist. */
    private inner class ChunkWriter : OutputStream() {
        private var out: FileOutputStream? = null
        private var bytes = 0L

        /** All that has arrived so far. */
        var received = 0L
            private set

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
                if (dropped.isNotEmpty()) isFull = true
                dropped.forEach { File(dir, it.fileName).delete() }
                writePlaylist()
                _ready.value = true
            }

            override fun jumped() = window.interrupted()
        })

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (stopped) throw IOException("stopped")
            received += len
            chunker.feed(b, off, len)
        }

        /** The channel broke off. What there is of it can be watched to the end. */
        fun interrupted() = chunker.interrupted()

        fun closeQuietly() {
            runCatching { out?.close() }
            out = null
        }
    }

    /** Replaces the playlist in one step, so the player never reads a half-written one. */
    private fun writePlaylist(over: Boolean = false) {
        if (stopped) return
        val tmp = File(dir, "$PLAYLIST.tmp")
        tmp.writeText(window.playlist(over))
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
        private const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024
        private const val FIRST_TRIES = 5
        private const val FIRST_WAIT_MILLIS = 1_000L
        private const val SLEEP_STEP_MILLIS = 100L

        fun rootDir(context: Context): File = File(context.cacheDir, "timeshift")

        /** Deletes buffers left behind by a process that died mid-timeshift. Safe to call at start-up. */
        fun cleanUpStale(context: Context) {
            runCatching { rootDir(context).deleteRecursively() }
        }
    }
}
