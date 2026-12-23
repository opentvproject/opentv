/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import app.opentv.pairing.PairingHttp
import app.opentv.player.PlaybackErrors
import app.opentv.player.Reopening
import app.opentv.player.Restarts
import app.opentv.player.StreamCalls
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The phone as a go-between for one cast.
 *
 * A Chromecast fetches what it plays itself, and it is a poor fit for IPTV three ways: it will
 * not play a raw MPEG-TS channel at all, it refuses HLS from a server that does not grant
 * cross-origin access, and it cannot send the User-Agent or Referer some providers demand. So
 * the phone fetches the stream properly and serves it on the local network in a form the
 * Chromecast takes:
 *
 *  - a raw `.ts` channel is cut into HLS segments ([TsHlsSegmenter]);
 *  - an HLS channel is passed through with its addresses pointed back here ([HlsRewriter]);
 *  - a film file is passed through byte for byte, seeking included.
 *
 * Nothing is re-encoded. The provider's address, and the login inside it, never leaves the
 * phone: the television only ever sees this server's address with a random token in it, and
 * what it needs to ask for the pieces of an HLS channel only means something here
 * ([SealedAddresses]).
 *
 * One relay serves one stream. [start] looks at the stream to decide which of the three it is.
 */
class CastRelay(
    http: OkHttpClient,
    upstreamUrl: String,
    upstreamHeaders: Map<String, String>,
    /** The address the Chromecast should use to reach this phone. */
    private val advertisedHost: String,
    private val bindAddress: InetAddress? = null,
    private val port: Int = 0,
    /** Asks where a live channel is to be had now, if its address may not work a second time. Blocks. */
    private val renew: ((CastRelay) -> Upstream?)? = null,
) {
    enum class Kind { TS_LIVE, HLS, FILE }

    /** Where the stream comes from, and what has to be sent along to get it. */
    data class Upstream(val url: String, val headers: Map<String, String>)

    @Volatile private var upstream = Upstream(upstreamUrl, upstreamHeaders)

    private val calls = StreamCalls()
    private val http = http.newBuilder().eventListener(calls).build()

    /** What [start] found, and the address to hand to the Chromecast. */
    data class Started(
        val kind: Kind,
        val url: String,
        val contentType: String,
        /** It has no end that the provider knows of, as a channel or a radio station hasn't. */
        val endless: Boolean,
    )

    private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val addresses = SealedAddresses()
    private val workers: ExecutorService = Executors.newCachedThreadPool { r -> Thread(r, "cast-relay").apply { isDaemon = true } }
    private var server: ServerSocket? = null
    @Volatile private var stopped = false
    @Volatile private var kind: Kind? = null
    @Volatile private var fileContentType = "video/mp4"
    private val segmenter = TsHlsSegmenter()

    // When the last of a TS_LIVE channel came in, and since when that has gone on without a gap.
    @Volatile private var lastCameAt = System.nanoTime()
    @Volatile private var comingSince = lastCameAt

    /**
     * For how long the provider has been sending a [Kind.TS_LIVE] channel; zero while it isn't, which
     * is for this relay to wait for and not for the television. Null for the other kinds.
     */
    val comingMillis: Long?
        get() = when {
            kind != Kind.TS_LIVE -> null
            System.nanoTime() - lastCameAt > GAP_NANOS -> 0
            else -> (System.nanoTime() - comingSince) / 1_000_000
        }

    /** It has something to give. Until then [start] may still be waiting for the provider. */
    val isUp: Boolean get() = kind != null

    /** Bytes sent to the Chromecast so far; shown nowhere, but handy in a bug report. */
    @Volatile var bytesServed = 0L
        private set

    /** The television needs a piece of the channel that isn't kept any more, after a long pause for example. */
    val leftBehind: Boolean get() = segmenter.leftBehind

    /** Set when the provider's stream could not be read at all; the cast should be abandoned. */
    @Volatile var upstreamFailed = false
        private set

    private val base: String get() = "http://$advertisedHost:${server?.localPort ?: port}/$token"

    /**
     * Opens the stream, works out what it is, and starts serving. Blocking: call it off the main
     * thread. Throws [IOException] when the provider can't be reached or answers with an error.
     */
    fun start(): Started {
        val response = open(upstream.url, null)
        val detected: Kind
        val endless: Boolean
        try {
            if (!response.isSuccessful) throw IOException("The provider answered ${response.code}")
            val body = response.body ?: throw IOException("The provider sent nothing")
            val peeked = response.peekBody(PEEK_BYTES).bytes()
            val type = body.contentType()?.let { it.type + "/" + it.subtype }?.lowercase().orEmpty()
            detected = when {
                HlsRewriter.looksLikePlaylist(String(peeked, Charsets.UTF_8)) -> Kind.HLS
                looksLikeTs(peeked) || type == "video/mp2t" -> Kind.TS_LIVE
                else -> Kind.FILE
            }
            if (detected == Kind.FILE) {
                if (PlaybackErrors.isWebPage(type, peeked)) throw IOException("A web page")
                fileContentType = fileType(type, peeked, upstream.url)
            }
            endless = detected != Kind.FILE || body.contentLength() < 0
        } catch (e: Exception) {
            response.close()
            throw e
        }
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(bindAddress, port))
        server = socket
        // Stopped while the provider was still answering: nothing is to be left listening.
        if (stopped) {
            runCatching { socket.close() }
            response.close()
            throw IOException("Stopped")
        }
        kind = detected
        workers.execute { acceptLoop(socket) }
        return when (detected) {
            Kind.TS_LIVE -> {
                workers.execute { pumpLoop(response) }
                Started(detected, "$base/live.m3u8", HLS_TYPE, endless)
            }
            Kind.HLS -> {
                // Where it was sent on to, as a player would go on from there: the address before
                // that may be good for one time only.
                val from = response.request.url.toString()
                response.close()
                Started(detected, "$base/hls?u=" + addresses.seal(from), HLS_TYPE, endless)
            }
            Kind.FILE -> {
                response.close()
                Started(detected, "$base/file", fileContentType, endless)
            }
        }
    }

    fun stop() {
        stopped = true
        runCatching { server?.close() }
        // At once, whether the provider is sending or hasn't answered yet: what is cast next would be
        // held up, or be one connection too many.
        calls.hangUp()
        workers.shutdownNow()
    }

    private fun open(url: String, range: String?): Response {
        val request = Request.Builder().url(url)
        upstream.headers.forEach { (name, value) -> runCatching { request.header(name, value) } }
        if (range != null) request.header("Range", range)
        if (stopped) throw IOException("Stopped")
        return http.newCall(request.build()).execute()
    }

    // ---- The provider's live stream, into the segmenter ---------------------------------------

    private fun pumpLoop(first: Response) {
        var response: Response? = first
        // Live streams drop; reopen, but not forever against a provider that has gone.
        val reopening = Reopening { tries ->
            // Nobody would want to wait for long while there has been nothing to watch yet.
            if (segmenter.producedCount > 0) Restarts.patientMillis(tries) else FIRST_WAIT_MILLIS.takeIf { tries < FIRST_TRIES }
        }
        val buffer = ByteArray(64 * 1024)
        while (!stopped) {
            var got = 0L
            val began = System.nanoTime()
            try {
                val r = response ?: reopen()
                response = null
                r.use {
                    if (!it.isSuccessful) throw IOException("The provider answered ${it.code}")
                    if (PlaybackErrors.isWebPage(it.header("Content-Type"), it.peekBody(PEEK_BYTES).bytes())) throw IOException("A web page")
                    val input = it.body?.byteStream() ?: throw IOException("Empty stream")
                    while (!stopped) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        val now = System.nanoTime()
                        if (now - lastCameAt > GAP_NANOS) comingSince = now
                        lastCameAt = now
                        segmenter.feed(buffer, 0, n)
                        got += n
                    }
                }
            } catch (_: Exception) {
                // Reopened below.
            }
            if (stopped) return
            segmenter.interrupted()
            val wait = reopening.waitMillis(got, (System.nanoTime() - began) / 1_000_000)
            if (wait == null) {
                upstreamFailed = true
                return
            }
            try {
                Thread.sleep(wait)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun reopen(): Response {
        if (renew != null) upstream = renew.invoke(this) ?: throw IOException("The provider gave no address")
        return open(upstream.url, null)
    }

    // ---- The Chromecast's requests ----------------------------------------------------------

    private fun acceptLoop(socket: ServerSocket) {
        while (!stopped) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                return
            }
            try {
                workers.execute { serve(client) }
            } catch (_: Exception) {
                runCatching { client.close() }
            }
        }
    }

    private fun serve(client: Socket) {
        client.use { socket ->
            try {
                // Only ever a device on the same network; anything else is not a Chromecast of ours.
                if (!PairingHttp.isPrivateAddress(socket.inetAddress?.hostAddress)) return
                socket.soTimeout = CLIENT_TIMEOUT_MILLIS
                val input = BufferedInputStream(socket.getInputStream())
                val output = socket.getOutputStream()
                val requestLine = readLine(input) ?: return
                val (method, path, query) = PairingHttp.parseRequestLine(requestLine) ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: return
                    if (line.isEmpty()) break
                    PairingHttp.parseHeader(line)?.let { headers[it.first] = it.second }
                }
                val prefix = "/$token/"
                if (!path.startsWith(prefix)) return respond(output, 404, "text/plain", ByteArray(0))
                val head = method == "HEAD"
                when {
                    method == "OPTIONS" -> respond(output, 204, "text/plain", ByteArray(0))
                    method != "GET" && !head -> respond(output, 405, "text/plain", ByteArray(0))
                    else -> route(path.removePrefix(prefix), query, headers, output, head)
                }
            } catch (_: Exception) {
                // The Chromecast hung up, or the provider did. Either way this request is over.
            }
        }
    }

    private fun route(name: String, query: Map<String, String>, headers: Map<String, String>, output: OutputStream, head: Boolean) {
        when {
            name == "live.m3u8" && kind == Kind.TS_LIVE -> {
                val playlist = awaitPlaylist() ?: return respond(output, 503, "text/plain", ByteArray(0))
                respond(output, 200, HLS_TYPE, playlist.toByteArray(Charsets.UTF_8), head)
            }
            name.startsWith("seg") && name.endsWith(".ts") && kind == Kind.TS_LIVE -> {
                val number = name.substring(3, name.length - 3).toLongOrNull() ?: return respond(output, 404, "text/plain", ByteArray(0))
                val segment = segmenter.handOut(number) ?: return respond(output, 404, "text/plain", ByteArray(0))
                respond(output, 200, "video/mp2t", segment.bytes, head)
            }
            name == "hls" && kind == Kind.HLS -> hls(addresses.open(query["u"]), output, head)
            name == "p" && kind == Kind.HLS -> passThrough(addresses.open(query["u"]), headers["range"], null, output, head)
            name == "file" && kind == Kind.FILE -> passThrough(upstream.url, headers["range"], fileContentType, output, head)
            else -> respond(output, 404, "text/plain", ByteArray(0))
        }
    }

    /**
     * The first playlist request arrives before there is a segment; hold it rather than fail it. Later
     * ones are held for a moment too if there is nothing new yet. The television only asks every few
     * seconds, and what comes just after it has asked would reach it that much later, which counts when
     * the channel has broken off and it is running out.
     */
    private fun awaitPlaylist(): String? {
        val asked = System.nanoTime()
        while (!stopped && !upstreamFailed) {
            val waited = (System.nanoTime() - asked) / 1_000_000
            val there = segmenter.producedCount
            if (there > offered || (there > 0 && waited > NEWS_WAIT_MILLIS)) {
                offered = there
                return segmenter.playlist({ "seg$it.ts" })
            }
            if (waited > FIRST_PLAYLIST_WAIT_MILLIS) return null
            Thread.sleep(50)
        }
        return null
    }

    /** How many segments there were when the playlist was last handed out. */
    @Volatile private var offered = 0L

    private fun hls(url: String?, output: OutputStream, head: Boolean) {
        if (url == null) return respond(output, 400, "text/plain", ByteArray(0))
        open(url, null).use { response ->
            if (!response.isSuccessful) return respond(output, response.code.coerceIn(400, 599), "text/plain", ByteArray(0))
            val text = response.body?.string().orEmpty()
            if (!HlsRewriter.looksLikePlaylist(text)) return respond(output, 502, "text/plain", ByteArray(0))
            // After redirects, relative addresses are relative to where the playlist really came from.
            val from = response.request.url.toString()
            val rewritten = HlsRewriter.rewrite(text, from) { target ->
                val leaf = target.substringBefore('?').substringBefore('#')
                if (leaf.endsWith(".m3u8", true) || leaf.endsWith(".m3u", true)) "$base/hls?u=" + addresses.seal(target)
                else "$base/p?u=" + addresses.seal(target)
            }
            respond(output, 200, HLS_TYPE, HlsRewriter.withEnoughInHand(rewritten).toByteArray(Charsets.UTF_8), head)
        }
    }

    private fun passThrough(url: String?, range: String?, forcedType: String?, output: OutputStream, head: Boolean) {
        if (url == null) return respond(output, 400, "text/plain", ByteArray(0))
        open(url, range).use { response ->
            val body = response.body
            // A playlist reached through a segment address (some providers nest them without the extension).
            if (forcedType == null && response.isSuccessful && body != null) {
                val peeked = runCatching { response.peekBody(PEEK_BYTES).bytes() }.getOrNull()
                if (peeked != null && HlsRewriter.looksLikePlaylist(String(peeked, Charsets.UTF_8))) {
                    val from = response.request.url.toString()
                    val rewritten = HlsRewriter.rewrite(body.string(), from) { "$base/p?u=" + addresses.seal(it) }
                    return respond(output, 200, HLS_TYPE, HlsRewriter.withEnoughInHand(rewritten).toByteArray(Charsets.UTF_8), head)
                }
            }
            val type = forcedType ?: body?.contentType()?.toString() ?: "application/octet-stream"
            val header = StringBuilder()
            header.append("HTTP/1.1 ").append(response.code).append(' ').append(reason(response.code)).append("\r\n")
            header.append(COMMON_HEADERS)
            header.append("Content-Type: ").append(type).append("\r\n")
            val length = body?.contentLength() ?: -1L
            if (length >= 0) header.append("Content-Length: ").append(length).append("\r\n")
            response.header("Content-Range")?.let { header.append("Content-Range: ").append(it).append("\r\n") }
            header.append("Accept-Ranges: ").append(response.header("Accept-Ranges") ?: if (response.code == 206) "bytes" else "none").append("\r\n")
            header.append("\r\n")
            output.write(header.toString().toByteArray(Charsets.ISO_8859_1))
            if (!head && body != null) copy(body.byteStream(), output)
            output.flush()
        }
    }

    private fun copy(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (!stopped) {
            val n = input.read(buffer)
            if (n < 0) return
            output.write(buffer, 0, n)
            bytesServed += n
        }
    }

    private fun respond(output: OutputStream, code: Int, type: String, body: ByteArray, head: Boolean = false) {
        val header = "HTTP/1.1 $code ${reason(code)}\r\n" + COMMON_HEADERS +
            "Content-Type: $type\r\nContent-Length: ${body.size}\r\nCache-Control: no-cache\r\n\r\n"
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        if (!head) {
            output.write(body)
            bytesServed += body.size
        }
        output.flush()
    }

    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (line.length < MAX_LINE) {
            val c = input.read()
            if (c < 0) return if (line.isEmpty()) null else line.toString()
            if (c == '\n'.code) return line.toString().trimEnd('\r')
            line.append(c.toChar())
        }
        return null
    }

    companion object {
        const val HLS_TYPE = "application/x-mpegURL"
        // Eight transport packets: enough to tell the three kinds apart, little enough that a
        // slow-starting channel has sent it within a moment.
        private const val PEEK_BYTES = 188L * 8
        private const val MAX_LINE = 16 * 1024
        private const val CLIENT_TIMEOUT_MILLIS = 30_000
        private const val FIRST_PLAYLIST_WAIT_MILLIS = 25_000L
        private const val NEWS_WAIT_MILLIS = 3_000L
        private const val FIRST_WAIT_MILLIS = 1_000L
        private const val FIRST_TRIES = 5
        private const val GAP_NANOS = 5_000_000_000L

        // The Chromecast's player is a web page: without these it may not read what it is sent.
        private const val COMMON_HEADERS = "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Headers: *\r\n" +
            "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" +
            "Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n" +
            "Connection: close\r\n"

        /** MPEG-TS packets are 188 bytes, each starting 0x47. */
        fun looksLikeTs(bytes: ByteArray): Boolean {
            for (start in 0 until minOf(188, bytes.size)) {
                if (bytes[start] != 0x47.toByte()) continue
                var hits = 0
                var at = start
                while (at < bytes.size && bytes[at] == 0x47.toByte()) { hits++; at += 188 }
                if (hits >= 4 && at >= bytes.size) return true
            }
            return false
        }

        /** The type to tell the Chromecast for a film file, from what the server and the file itself say. */
        fun fileType(declared: String, head: ByteArray, url: String): String {
            val leaf = url.substringBefore('?').substringBefore('#').lowercase()
            return when {
                head.size >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() ->
                    if (declared == "video/webm" || leaf.endsWith(".webm")) "video/webm" else "video/x-matroska"
                head.size >= 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> "video/mp4"
                declared.startsWith("video/") || declared.startsWith("audio/") -> declared
                leaf.endsWith(".mkv") -> "video/x-matroska"
                leaf.endsWith(".webm") -> "video/webm"
                else -> "video/mp4"
            }
        }

        private fun reason(code: Int): String = when (code) {
            200 -> "OK"; 204 -> "No Content"; 206 -> "Partial Content"; 400 -> "Bad Request"; 404 -> "Not Found"
            405 -> "Method Not Allowed"; 416 -> "Range Not Satisfiable"; 502 -> "Bad Gateway"; 503 -> "Service Unavailable"
            else -> "Status"
        }
    }
}
