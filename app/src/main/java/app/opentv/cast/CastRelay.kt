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
import app.opentv.recording.HlsCapture
import app.opentv.recording.HlsControl
import app.opentv.recording.HlsFetcher
import app.opentv.recording.HlsPlaylist
import app.opentv.recording.OkHttpHlsFetcher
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
import java.util.concurrent.ConcurrentHashMap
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
 * A television that has DLNA instead ([tv]) is the other way round: it can't follow a playlist, and
 * plays a transport stream that never ends. So it gets every channel as one, for which the pieces of
 * an HLS channel are fetched here and put together again ([TsSplice]), at the pace at which it is
 * watched ([EvenFlow]). Films are the same for both.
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
    /** Asks where a live channel is to be had now, if its address may not work a second time. Is told whether that has failed. Blocks. */
    private val renew: ((asking: CastRelay, failed: Boolean) -> Upstream?)? = null,
    /** The television it is for, if that has DLNA. Null for Google Cast. */
    private val tv: DlnaControls? = null,
    /** Where to begin in a film that comes in pieces, for a television that gets those as one stream. */
    private val startSeconds: Double = 0.0,
    /** The subtitle files that the television may want to have with it. */
    private val texts: CastTexts? = null,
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
        /** The television can ask for any part of it. */
        val seekable: Boolean = !endless,
        /** How far into a film it begins, which the television doesn't know of, and how long that is. */
        val fromSeconds: Double = 0.0,
        val lengthSeconds: Double? = null,
    )

    private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val addresses = SealedAddresses()
    private val workers: ExecutorService = Executors.newCachedThreadPool { r -> Thread(r, "cast-relay").apply { isDaemon = true } }
    private var server: ServerSocket? = null
    @Volatile private var stopped = false
    @Volatile private var kind: Kind? = null
    @Volatile private var fileContentType = "video/mp4"

    /** What the provider said about a film when it was opened: its length, and whether it gives parts of it. */
    @Volatile private var fileLength = -1L
    @Volatile private var fileRanges = false

    // The pieces are as short as they can be where they are only made to be put together again.
    private val segmenter = if (tv == null) TsHlsSegmenter() else TsHlsSegmenter(targetSeconds = 1.0, keepSegments = 30)

    /** The television's connections, some of which may be waiting for it to read on. */
    private val clients: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

    // When the last of a TS_LIVE channel came in, and since when that has gone on without a gap.
    @Volatile private var lastCameAt = System.nanoTime()
    @Volatile private var comingSince = lastCameAt

    /**
     * For how long the provider has been sending a [Kind.TS_LIVE] channel; zero while it isn't, which
     * is for this relay to wait for and not for the television. Null for the other kinds.
     */
    val comingMillis: Long?
        get() = when {
            kind != Kind.TS_LIVE || isFilm -> null
            System.nanoTime() - lastCameAt > gapNanos -> 0
            else -> (System.nanoTime() - comingSince) / 1_000_000
        }

    /** How long nothing may come in before that is called a gap. What is fetched in pieces comes in bursts. */
    @Volatile private var gapNanos = GAP_NANOS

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

    /** Where a Chromecast gets subtitle file [number], to be shown [delayMillis] later than it says in there. */
    fun textAddress(number: Int, delayMillis: Int): String = "$base/text${number}_$delayMillis.vtt"

    /** The subtitle files that a television with DLNA has been told of, and their delays, by the name they share with the film. */
    private val beside = ConcurrentHashMap<String, Pair<Int, Int>>()

    /**
     * Where a television with DLNA gets the film that it was going to get at [url], and subtitle file
     * [number] with it. They have a name in common, because some look for the one beside the other, and
     * a new one each time: it may not ask again for what it has had already.
     */
    fun together(url: String, number: Int, delayMillis: Int): Pair<String, String> {
        val name = "film${beside.size + 2}"
        beside[name] = number to delayMillis
        return "$base/$name.${url.substringAfterLast('.')}" to "$base/$name.srt"
    }

    /** How far into the film the television is when it has only just begun. It counts from there. */
    @Volatile private var beginsAtMillis = 0L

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
            val isTs = looksLikeTs(peeked) || type == "video/mp2t"
            detected = when {
                HlsRewriter.looksLikePlaylist(String(peeked, Charsets.UTF_8)) -> Kind.HLS
                // A recording, say, which one can play as it is.
                isTs && tv != null && body.contentLength() > 0 -> Kind.FILE
                isTs -> Kind.TS_LIVE
                else -> Kind.FILE
            }
            if (detected == Kind.FILE) {
                if (PlaybackErrors.isWebPage(type, peeked)) throw IOException("A web page")
                fileContentType = if (isTs) "video/mp2t" else fileType(type, peeked, upstream.url)
                fileLength = body.contentLength()
                fileRanges = response.header("Accept-Ranges").equals("bytes", ignoreCase = true)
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
        if (detected == Kind.HLS && tv != null) return joined(response, tv, socket)
        kind = detected
        workers.execute { acceptLoop(socket) }
        return when (detected) {
            Kind.TS_LIVE -> {
                workers.execute { pumpLoop(response) }
                if (tv != null) Started(detected, "$base/live.ts", tv.nameFor(TS_TYPE), endless)
                else Started(detected, "$base/live.m3u8", HLS_TYPE, endless)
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
                if (tv != null && !fileRanges && fileLength > 0) fileRanges = givesParts()
                // Some go by the end of the name more than by what they are told.
                if (tv != null) Started(detected, "$base/film.${extension(fileContentType)}", tv.nameFor(fileContentType), endless, fileRanges)
                else Started(detected, "$base/file", fileContentType, endless)
            }
        }
    }

    fun stop() {
        stopped = true
        runCatching { server?.close() }
        clients.forEach { runCatching { it.close() } }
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
        val reopening = Reopening { tries -> patience(tries) }
        val buffer = ByteArray(64 * 1024)
        while (!stopped) {
            var got = 0L
            val began = System.nanoTime()
            try {
                val r = response ?: reopen(reopening.failures > 0)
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

    private fun reopen(failed: Boolean): Response {
        if (renew != null) upstream = renew.invoke(this, failed) ?: throw IOException("The provider gave no address")
        return open(upstream.url, null)
    }

    /** Whether a provider that doesn't say so gives parts of a film. Without that nobody can seek in it. */
    private fun givesParts(): Boolean = try {
        open(upstream.url, "bytes=0-0").use { it.code == 206 }
    } catch (_: IOException) {
        false
    }

    // ---- An HLS stream, put together for a television that can't follow a playlist ---------------

    /** The pieces are those of a film, with a beginning and an end, which has been reached. */
    @Volatile private var isFilm = false
    @Volatile private var isOver = false

    /** How long one piece of a channel is, and so how long it may be until there is a new one. */
    @Volatile private var pieceSeconds = 0.0

    /** Why the pieces can't be put together. */
    @Volatile private var hopeless: HlsPlaylist.Unsupported? = null

    private fun joined(response: Response, tv: DlnaControls, socket: ServerSocket): Started {
        gapNanos = PIECES_GAP_NANOS
        val list = mediaList(listIn(response))
        val media = HlsPlaylist.parse(list.text, list.url) as? HlsPlaylist.Media ?: throw IOException("The playlist lists no pieces")
        // Pieces of another kind (fMP4) have a beginning of their own, and don't make one stream.
        if (media.segments.any { it.init != null }) throw HlsPlaylist.Unsupported("The pieces are of another kind")
        isFilm = media.ended
        if (isFilm) segmenter.holdAll() else pieceSeconds = media.segments.maxOfOrNull { it.seconds } ?: 0.0
        // A film can be begun anywhere, but only at the beginning of a piece.
        var from = 0.0
        val before = if (!media.ended || startSeconds < 1) null else media.segments
            .takeWhile { piece -> (from + piece.seconds <= startSeconds).also { if (it) from += piece.seconds } }.lastOrNull()?.sequence
        beginsAtMillis = (from * 1000).toLong()
        workers.execute { joinLoop(list, before) }
        val asked = System.nanoTime()
        while (segmenter.producedCount == 0L && !isOver) {
            if (stopped) throw IOException("Stopped")
            if (upstreamFailed || (System.nanoTime() - asked) / 1_000_000 > FIRST_PLAYLIST_WAIT_MILLIS) throw hopeless ?: IOException("Nothing came in")
            Thread.sleep(20)
        }
        // A film none of whose pieces could be had is over before it began.
        if (segmenter.producedCount == 0L) throw IOException("Nothing came in")
        kind = Kind.TS_LIVE
        workers.execute { acceptLoop(socket) }
        return Started(
            Kind.HLS, "$base/live.ts", tv.nameFor(TS_TYPE), endless = !media.ended, seekable = false,
            fromSeconds = from, lengthSeconds = if (media.ended) media.segments.sumOf { it.seconds } else null,
        )
    }

    private fun listIn(response: Response): HlsFetcher.Fetched = response.use {
        if (!it.isSuccessful) throw IOException("The provider answered ${it.code}")
        HlsFetcher.Fetched(it.peekBody(MOST_PLAYLIST_BYTES).string(), it.request.url.toString()).also(::check)
    }

    private fun check(list: HlsFetcher.Fetched) {
        if (!HlsRewriter.looksLikePlaylist(list.text)) throw IOException("Not a playlist")
    }

    /** [first] itself if it lists the pieces, or else the list of the best quality in it. */
    private fun mediaList(first: HlsFetcher.Fetched): HlsFetcher.Fetched {
        val all = HlsPlaylist.parse(first.text, first.url) as? HlsPlaylist.Master ?: return first
        val best = all.bestVariant() ?: throw IOException("The playlist is empty")
        if (best.audioUrl != null) throw HlsPlaylist.Unsupported("The sound comes separately")
        return pieces().playlist(best.url).also(::check)
    }

    private fun pieces(): HlsFetcher = OkHttpHlsFetcher(http, upstream.headers) { if (stopped) throw IOException("Stopped") }

    private fun joinLoop(first: HlsFetcher.Fetched, before: Long?) {
        var next: HlsFetcher.Fetched? = first
        var last = before
        val patience = Reopening { tries -> patience(tries) }
        while (!stopped) {
            val began = System.nanoTime()
            val sink = PieceSink()
            val capture = HlsCapture(
                pieces(), sink, JoinControl(), last, onBreak = segmenter::interrupted,
                remux = { _, _ -> throw HlsPlaylist.Unsupported("The sound comes separately") },
            )
            try {
                val list = next ?: mediaList(listIn(reopen(patience.failures > 0)))
                next = null
                capture.run(list)
                if (isFilm && !stopped) {
                    // What there is of the last piece belongs to it.
                    segmenter.interrupted()
                    isOver = true
                    return
                }
            } catch (e: HlsPlaylist.Unsupported) {
                hopeless = e
                upstreamFailed = true
                return
            } catch (_: Exception) {
                // Asked for again below.
            }
            if (stopped) return
            // A list with an address of its own begins to count anew.
            last = if (renew == null) capture.lastSequence else null
            segmenter.interrupted()
            val wait = patience.waitMillis(sink.received, (System.nanoTime() - began) / 1_000_000)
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

    /** Takes the pieces to the segmenter, but no faster than a film is watched. */
    private inner class PieceSink : OutputStream() {
        var received = 0L
            private set

        override fun write(b: Int) = write(byteArrayOf(b.toByte()))

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (received == 0L && len > 0 && !looksLikeTs(b.copyOfRange(off, off + minOf(len, PEEK_BYTES.toInt())), least = 1)) {
                throw HlsPlaylist.Unsupported("The pieces are of another kind")
            }
            val now = System.nanoTime()
            if (now - lastCameAt > gapNanos) comingSince = now
            lastCameAt = now
            received += len
            segmenter.feed(b, off, len)
            while (isFilm && !stopped && segmenter.isAhead(FILM_AHEAD_SECONDS)) Thread.sleep(100)
        }
    }

    private inner class JoinControl : HlsControl {
        override fun shouldStop() = stopped
        override fun sleep(millis: Long) {
            if (!stopped) Thread.sleep(millis)
        }
        override fun waitMillis(tries: Int): Long? = if (renew == null) patience(tries) else super.waitMillis(tries)

        /** Unless a new address is to be had for the asking. */
        override val outlastsEnd get() = renew == null
    }

    private fun patience(tries: Int): Long? =
        // Nobody would want to wait for long while there has been nothing to watch yet.
        if (segmenter.producedCount > 0) Restarts.patientMillis(tries) else FIRST_WAIT_MILLIS.takeIf { tries < FIRST_TRIES }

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
        clients += client
        client.use { socket ->
            try {
                if (stopped) return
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
            } finally {
                clients -= client
            }
        }
    }

    private fun route(name: String, query: Map<String, String>, headers: Map<String, String>, output: OutputStream, head: Boolean) {
        when {
            name == "live.m3u8" && kind == Kind.TS_LIVE -> {
                val playlist = awaitPlaylist() ?: return respond(output, 503, "text/plain", ByteArray(0))
                respond(output, 200, HLS_TYPE, playlist.toByteArray(Charsets.UTF_8), head)
            }
            tv != null && kind == Kind.TS_LIVE && FILM_NAME.matches(name) -> stream(output, tv, head, captions(name, headers))
            name.startsWith("seg") && name.endsWith(".ts") && kind == Kind.TS_LIVE -> {
                val number = name.substring(3, name.length - 3).toLongOrNull() ?: return respond(output, 404, "text/plain", ByteArray(0))
                val segment = segmenter.handOut(number) ?: return respond(output, 404, "text/plain", ByteArray(0))
                respond(output, 200, "video/mp2t", segment.bytes, head)
            }
            name == "hls" && kind == Kind.HLS -> hls(addresses.open(query["u"]), output, head)
            name == "p" && kind == Kind.HLS -> passThrough(addresses.open(query["u"]), headers["range"], null, output, head)
            (name == "file" || tv != null && FILM_NAME.matches(name)) && kind == Kind.FILE -> {
                val more = captions(name, headers)
                // Asked first what it is, as many televisions do: that is known, and the provider may only allow one connection.
                if (head) respondAbout(output, more)
                else passThrough(upstream.url, headers["range"], tv?.nameFor(fileContentType) ?: fileContentType, output, false, more)
            }
            tv != null && name.endsWith(".srt") -> {
                val (number, delay) = beside[name.removeSuffix(".srt")] ?: return respond(output, 404, "text/plain", ByteArray(0))
                text(number, "text/srt; charset=utf-8", output, head, "transferMode.dlna.org: Interactive\r\n") { it.srt(delay - beginsAtMillis) }
            }
            else -> TEXT_NAME.matchEntire(name)?.destructured?.let { (number, delay) ->
                text(number.toInt(), "text/vtt; charset=utf-8", output, head) { it.webVtt(delay.toLong() - beginsAtMillis) }
            } ?: respond(output, 404, "text/plain", ByteArray(0))
        }
    }

    private fun text(number: Int, type: String, output: OutputStream, head: Boolean, more: String = "", written: (SubtitleLines) -> String) {
        val lines = try {
            texts?.lines(number)
        } catch (_: IOException) {
            null
        } ?: return respond(output, 404, "text/plain", ByteArray(0))
        respond(output, 200, type, written(lines).toByteArray(Charsets.UTF_8), head, more)
    }

    /** Samsung's asks for the subtitles as it asks for the film. */
    private fun captions(name: String, headers: Map<String, String>): String {
        val film = name.substringBeforeLast('.')
        return if ("getcaptioninfo.sec" in headers && beside.containsKey(film)) "CaptionInfo.sec: $base/$film.srt\r\n" else ""
    }

    /**
     * A channel from one end to the other, for a television that has DLNA. It may hang up and ask again
     * a few times before it settles; each time it gets the last few seconds first, so that it has
     * something in hand.
     */
    private fun stream(output: OutputStream, tv: DlnaControls, head: Boolean, more: String) {
        val first = (if (head) 0 else awaitStart()) ?: return respond(output, 503, "text/plain", ByteArray(0))
        output.write("HTTP/1.1 200 OK\r\n${COMMON_HEADERS}${dlnaHeaders(seekable = false)}${more}Content-Type: ${tv.nameFor(TS_TYPE)}\r\nAccept-Ranges: none\r\nCache-Control: no-cache\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        output.flush()
        if (head) return
        val splice = TsSplice()
        // A film it takes as fast as it likes, as it would a file.
        val flow = if (isFilm) null else EvenFlow(inHand = (segmenter.secondsFrom(first) - spareSeconds).coerceIn(LEAST_GIVEN_SECONDS, MOST_GIVEN_SECONDS))
        var next = first
        while (!stopped) {
            // It has stopped because nothing came in. One wait for enough to go on with is better than stopping again and again.
            if (flow?.ranDry == true && awaitMore(next)) flow.startOver()
            // Looked at before the piece is asked for. One that comes in between the two is still to be given.
            val noMore = isOver || upstreamFailed
            val piece = segmenter.handOut(next)
            if (piece == null) {
                // Dropped before the television came for it, or there won't be any more.
                if (noMore || segmenter.isGone(next)) return
                Thread.sleep(20)
                continue
            }
            val bytes = splice.join(piece.bytes, piece.discontinuity && next != first)
            val write = { from: Int, length: Int ->
                output.write(bytes, from, length)
                output.flush()
                bytesServed += length
            }
            if (flow == null) write(0, bytes.size)
            else flow.give(bytes, piece.seconds, hurry = { segmenter.isAhead(MOST_KEPT_SECONDS) }, write)
            next++
        }
    }

    /** What is held back of a channel so that it lasts until more comes in, with something to spare. */
    private val spareSeconds: Double get() = maxOf(pieceSeconds, segmenter.longestSeconds) + SPARE_SECONDS

    /** Waits until there is enough to begin with. */
    private fun awaitStart(): Long? =
        // A film isn't joined halfway.
        if (awaitMore(0)) segmenter.startWith(if (isFilm) Double.MAX_VALUE else MOST_GIVEN_SECONDS + spareSeconds) else null

    /** Waits until there is enough from segment [next] on. If there is at least something, not for long. */
    private fun awaitMore(next: Long): Boolean {
        val asked = System.nanoTime()
        while (!stopped && !upstreamFailed) {
            val waited = (System.nanoTime() - asked) / 1_000_000
            val there = segmenter.secondsFrom(next)
            if (there >= if (isFilm) START_SECONDS else LEAST_GIVEN_SECONDS + spareSeconds) return true
            if (there > 0 && (isOver || waited > if (isFilm) NEWS_WAIT_MILLIS else START_WAIT_MILLIS)) return true
            if (waited > FIRST_PLAYLIST_WAIT_MILLIS) return false
            Thread.sleep(20)
        }
        return false
    }

    /** What a television that has DLNA wants to hear about a stream, or nothing for another. */
    private fun dlnaHeaders(seekable: Boolean): String =
        if (tv == null) "" else "transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: ${Didl.features(seekable)}\r\n"

    private fun respondAbout(output: OutputStream, more: String) {
        val length = if (fileLength >= 0) "Content-Length: $fileLength\r\n" else ""
        output.write(
            ("HTTP/1.1 200 OK\r\n$COMMON_HEADERS${dlnaHeaders(fileRanges)}${more}Content-Type: ${tv?.nameFor(fileContentType) ?: fileContentType}\r\n$length" +
                "Accept-Ranges: ${if (fileRanges) "bytes" else "none"}\r\n\r\n").toByteArray(Charsets.ISO_8859_1),
        )
        output.flush()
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

    private fun passThrough(url: String?, range: String?, forcedType: String?, output: OutputStream, head: Boolean, more: String = "") {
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
            header.append(COMMON_HEADERS).append(dlnaHeaders(fileRanges)).append(more)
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

    private fun respond(output: OutputStream, code: Int, type: String, body: ByteArray, head: Boolean = false, more: String = "") {
        val header = "HTTP/1.1 $code ${reason(code)}\r\n" + COMMON_HEADERS + more +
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
        private const val TS_TYPE = "video/mp2t"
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
        private const val PIECES_GAP_NANOS = 20_000_000_000L
        private const val MOST_PLAYLIST_BYTES = 2L * 1024 * 1024

        /** What there has to be of a film before a television that has DLNA gets anything. */
        private const val START_SECONDS = 4.0

        /** How long a channel may take to come in with enough. After that it begins with what there is. */
        private const val START_WAIT_MILLIS = 6_000L

        /** How much of a channel it gets at once, and has in hand from then on. It depends on how much there is. */
        private const val LEAST_GIVEN_SECONDS = 4.0
        private const val MOST_GIVEN_SECONDS = 10.0

        /** What is kept back beyond the length of a piece, which also takes a while to be listed and fetched. */
        private const val SPARE_SECONDS = 3.0

        /** With more than this waiting, as after a long pause, the television gets it as fast as it takes it. */
        private const val MOST_KEPT_SECONDS = 40.0

        /** As much of a film as is fetched before it is wanted. */
        private const val FILM_AHEAD_SECONDS = 60.0

        // The Chromecast's player is a web page: without these it may not read what it is sent.
        private const val COMMON_HEADERS = "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Headers: *\r\n" +
            "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" +
            "Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n" +
            "Connection: close\r\n"

        /** A film, or a stream made of pieces, for a television that has DLNA; with a number when there are subtitles beside it. */
        private val FILM_NAME = Regex("(film|live)\\d*\\.(?!srt)\\w+")

        /** Subtitles for a Chromecast: which file, and by how much later. */
        private val TEXT_NAME = Regex("text(\\d{1,9})_(-?\\d{1,9})\\.vtt")

        /** MPEG-TS packets are 188 bytes, each starting 0x47. */
        fun looksLikeTs(bytes: ByteArray, least: Int = 4): Boolean {
            for (start in 0 until minOf(188, bytes.size)) {
                if (bytes[start] != 0x47.toByte()) continue
                var hits = 0
                var at = start
                while (at < bytes.size && bytes[at] == 0x47.toByte()) { hits++; at += 188 }
                if (hits >= least && at >= bytes.size) return true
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
                head.size >= 12 && String(head, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(head, 8, 4, Charsets.ISO_8859_1) == "AVI " -> "video/x-msvideo"
                declared.startsWith("video/") || declared.startsWith("audio/") -> declared
                leaf.endsWith(".mkv") -> "video/x-matroska"
                leaf.endsWith(".webm") -> "video/webm"
                else -> "video/mp4"
            }
        }

        private fun extension(type: String): String = when (type) {
            "video/x-matroska" -> "mkv"
            "video/webm" -> "webm"
            "video/mp2t", "video/mpeg" -> "ts"
            "video/x-msvideo" -> "avi"
            "video/quicktime" -> "mov"
            "video/x-flv" -> "flv"
            "audio/mpeg" -> "mp3"
            "audio/aac", "audio/aacp" -> "aac"
            else -> "mp4"
        }

        private fun reason(code: Int): String = when (code) {
            200 -> "OK"; 204 -> "No Content"; 206 -> "Partial Content"; 400 -> "Bad Request"; 404 -> "Not Found"
            405 -> "Method Not Allowed"; 416 -> "Range Not Satisfiable"; 502 -> "Bad Gateway"; 503 -> "Service Unavailable"
            else -> "Status"
        }
    }
}
