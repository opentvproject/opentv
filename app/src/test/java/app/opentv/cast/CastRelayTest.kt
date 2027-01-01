package app.opentv.cast

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Test
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A stand-in IPTV provider: insists on its User-Agent, as real ones do, and sends no CORS headers. */
private class FakeProvider(private val ts: ByteArray, private val file: ByteArray) {
    val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val requests = CopyOnWriteArrayList<String>()
    @Volatile var liveConnections = 0
    @Volatile var dropLiveAfterBytes = Int.MAX_VALUE

    /** Every address is good for one connection. */
    @Volatile var once = false

    /** Answers with a page that says why, as a provider does that has no channel just now. */
    @Volatile var webPage = false
    val base get() = "http://127.0.0.1:${server.localPort}"

    init {
        Thread {
            while (true) {
                val s = try { server.accept() } catch (_: Exception) { return@Thread }
                Thread {
                    s.use { socket ->
                        runCatching {
                            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
                            val path = reader.readLine().split(' ')[1]
                            val headers = HashMap<String, String>()
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
                            }
                            requests += path
                            val out = socket.getOutputStream()
                            fun send(code: String, type: String, body: ByteArray, extra: String = "") {
                                out.write("HTTP/1.1 $code\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n${extra}Connection: close\r\n\r\n".toByteArray())
                                out.write(body); out.flush()
                            }
                            if (headers["user-agent"] != "OpenTVTest/1") return@runCatching send("403 Forbidden", "text/html", "<html>no</html>".toByteArray())
                            if (once && requests.count { it == path } > 1) return@runCatching send("403 Forbidden", "text/html", "<html>no</html>".toByteArray())
                            when {
                                path == "/silent" -> Thread.sleep(60_000)
                                path == "/moved.m3u8" -> send("302 Found", "text/plain", ByteArray(0), "Location: /hls/variant/low.m3u8?t=1\r\n")
                                path == "/radio" -> {
                                    out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nConnection: close\r\n\r\n".toByteArray())
                                    out.write(ByteArray(4_000)); out.flush()
                                }
                                path.startsWith("/live/") && webPage -> {
                                    liveConnections++
                                    send("200 OK", "text/html", ByteArray(600_000) { 'x'.code.toByte() })
                                }
                                path.startsWith("/live/") -> {
                                    liveConnections++
                                    out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nConnection: close\r\n\r\n".toByteArray())
                                    var sent = 0
                                    while (sent < dropLiveAfterBytes) { // the same clip over and over, like a looping channel
                                        out.write(ts); out.flush(); sent += ts.size
                                        Thread.sleep(250) // about eight times real time: fast, but a segment outlives the test's fetch of it
                                    }
                                }
                                path == "/hls/master.m3u8" -> send("200 OK", "application/vnd.apple.mpegurl",
                                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nvariant/low.m3u8?t=1\n".toByteArray())
                                path == "/hls/variant/low.m3u8?t=1" -> send("200 OK", "application/vnd.apple.mpegurl",
                                    "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:7\n#EXTINF:4.0,\nseg7.ts?k=v&x=1\n".toByteArray())
                                path == "/hls/variant/seg7.ts?k=v&x=1" -> send("200 OK", "video/mp2t", ts.copyOfRange(0, 188 * 20))
                                path == "/movie/u/p/9.mkv" -> {
                                    val range = headers["range"]
                                    if (range == null) send("200 OK", "application/octet-stream", file, "Accept-Ranges: bytes\r\n")
                                    else {
                                        val from = range.removePrefix("bytes=").substringBefore('-').toInt()
                                        val to = range.substringAfter('-').toIntOrNull() ?: (file.size - 1)
                                        send("206 Partial Content", "application/octet-stream", file.copyOfRange(from, to + 1),
                                            "Accept-Ranges: bytes\r\nContent-Range: bytes $from-$to/${file.size}\r\n")
                                    }
                                }
                                else -> send("404 Not Found", "text/plain", ByteArray(0))
                            }
                        }
                    }
                }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
    }
}

class CastRelayTest {
    private val ts = javaClass.classLoader!!.getResourceAsStream("cast/sample.ts")!!.use { it.readBytes() }
    private val mkv = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(5000) { (it % 251).toByte() }
    private val provider = FakeProvider(ts, mkv)
    private val http = OkHttpClient()
    private val relays = ArrayList<CastRelay>()

    @After
    fun tearDown() {
        relays.forEach { it.stop() }
        provider.server.close()
    }

    private fun relay(path: String, userAgent: String = "OpenTVTest/1", renew: ((CastRelay, Boolean) -> CastRelay.Upstream?)? = null) =
        CastRelay(http, provider.base + path, mapOf("User-Agent" to userAgent), "127.0.0.1", InetAddress.getByName("127.0.0.1"), renew = renew).also { relays += it }

    /** Fetches as a Chromecast would: no special headers. */
    private fun get(url: String, range: String? = null) =
        http.newCall(Request.Builder().url(url).apply { range?.let { header("Range", it) } }.build()).execute()

    @Test
    fun `a raw ts channel is served as a live HLS playlist of real segments`() {
        val started = relay("/live/u/p/1.ts").start()
        assertThat(started.kind).isEqualTo(CastRelay.Kind.TS_LIVE)
        assertThat(started.contentType).isEqualTo("application/x-mpegURL")
        assertThat(started.url).endsWith("/live.m3u8")
        // The provider's address and login are not in what the television is given.
        assertThat(started.url).doesNotContain("/u/p/")

        get(started.url).use { response ->
            assertThat(response.code).isEqualTo(200)
            assertThat(response.header("Access-Control-Allow-Origin")).isEqualTo("*")
            val playlist = response.body!!.string()
            assertThat(playlist).startsWith("#EXTM3U")
            assertThat(playlist).doesNotContain("127.0.0.1:${provider.server.localPort}")
            // The newest one: on a loaded machine the oldest can leave the window before it is asked for.
            val first = playlist.lines().last { it.startsWith("seg") }
            get(started.url.replace("live.m3u8", first)).use { segment ->
                assertThat(segment.code).isEqualTo(200)
                assertThat(segment.header("Content-Type")).isEqualTo("video/mp2t")
                assertThat(segment.header("Access-Control-Allow-Origin")).isEqualTo("*")
                val bytes = segment.body!!.bytes()
                assertThat(bytes.size).isGreaterThan(188 * 10)
                assertThat(bytes.size % 188).isEqualTo(0)
                assertThat(bytes[0]).isEqualTo(0x47.toByte())
            }
        }
    }

    @Test
    fun `the playlist moves on as the channel plays`() {
        val started = relay("/live/u/p/1.ts").start()
        var first = -1
        until("moved on", seconds = 30) {
            val list = playlist(started)
            val now = Regex("MEDIA-SEQUENCE:(\\d+)").find(list)!!.groupValues[1].toInt()
            if (first < 0) first = now
            // The television takes what there is, and what it has had goes.
            list.lines().filter { it.startsWith("seg") }.forEach { get(started.url.substringBeforeLast('/') + "/" + it).close() }
            now > first + 2
        }
    }

    /** The break is in the playlist, or has already slid out of it and been counted. */
    private fun marked(playlist: String) = "#EXT-X-DISCONTINUITY\n" in playlist ||
        (Regex("DISCONTINUITY-SEQUENCE:(\\d+)").find(playlist)?.groupValues?.get(1)?.toInt() ?: 0) > 0

    private fun until(what: String, seconds: Int = 10, holds: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1_000L
        while (!holds()) {
            assertWithMessage("Never: $what").that(System.currentTimeMillis()).isLessThan(deadline)
            Thread.sleep(50)
        }
    }

    private fun playlist(started: CastRelay.Started) = get(started.url).use { it.body!!.string() }

    @Test
    fun `a channel that drops is reopened and marked`() {
        provider.dropLiveAfterBytes = ts.size
        val started = relay("/live/u/p/1.ts").start()
        assertThat(started.endless).isTrue()
        assertThat(marked(playlist(started))).isFalse()
        until("opened again and marked") { provider.liveConnections >= 2 && marked(playlist(started)) }
    }

    @Test
    fun `a channel whose addresses work once gets a new one each time`() {
        provider.dropLiveAfterBytes = ts.size
        provider.once = true
        var asked = 0
        val relay = relay("/live/u/p/link0.ts") { _, _ ->
            CastRelay.Upstream("${provider.base}/live/u/p/link${++asked}.ts", mapOf("User-Agent" to "OpenTVTest/1"))
        }
        val started = relay.start()
        until("a second and a third link") { provider.liveConnections >= 3 && marked(playlist(started)) }
        assertThat(provider.requests.filter { it.startsWith("/live/") }.take(3))
            .containsExactly("/live/u/p/link0.ts", "/live/u/p/link1.ts", "/live/u/p/link2.ts").inOrder()
        assertThat(relay.upstreamFailed).isFalse()
    }

    /** One that is asked for its address looks for another server only if the last had nothing. */
    @Test
    fun `it says whether the connection before has brought anything`() {
        provider.dropLiveAfterBytes = 600_000
        val told = CopyOnWriteArrayList<Boolean>()
        val relay = relay("/live/u/p/1.ts") { _, failed ->
            told += failed
            CastRelay.Upstream("${provider.base}/live/u/p/1.ts", mapOf("User-Agent" to "OpenTVTest/1"))
        }
        relay.start()
        until("opened again") { provider.liveConnections >= 2 }
        provider.webPage = true
        until("nothing came") { true in told }
        assertThat(told.first()).isFalse()
    }

    @Test
    fun `a page about why there is no channel is neither shown nor taken for it`() {
        provider.dropLiveAfterBytes = ts.size
        val relay = relay("/live/u/p/1.ts")
        relay.start()
        provider.webPage = true
        until("asked again") { provider.liveConnections >= 2 }
        Thread.sleep(1_000)
        // Taken for the channel it would have been asked for again and again without a pause.
        assertThat(provider.liveConnections).isAtMost(3)
        assertThat(relay.upstreamFailed).isFalse()
    }

    @Test
    fun `it knows how long a channel has been coming in, and leaves other kinds to the television`() {
        val relay = relay("/live/u/p/1.ts")
        relay.start()
        until("a second of it") { relay.comingMillis!! >= 1_000 }
        val pieces = relay("/hls/master.m3u8").also { it.start() }
        assertThat(pieces.comingMillis).isNull()
    }

    @Test
    fun `stopping hangs up at once, whether the provider is sending or has yet to answer`() {
        val sending = relay("/live/u/p/1.ts").also { it.start() }
        val waiting = relay("/silent")
        var outcome: Result<CastRelay.Started>? = null
        val opening = thread { outcome = runCatching { waiting.start() } }
        until("asked") { "/silent" in provider.requests }
        assertThat(waiting.isUp).isFalse()
        val began = System.nanoTime()
        waiting.stop()
        sending.stop()
        opening.join(5_000)
        assertThat(outcome!!.exceptionOrNull()).isInstanceOf(IOException::class.java)
        until("both connections closed", seconds = 2) { http.connectionPool.connectionCount() == 0 }
        assertThat((System.nanoTime() - began) / 1_000_000).isLessThan(2_000)
    }

    @Test
    fun `a channel in pieces goes on from where it was sent to`() {
        val started = relay("/moved.m3u8").start()
        assertThat(started.kind).isEqualTo(CastRelay.Kind.HLS)
        val asked = provider.requests.count { it == "/moved.m3u8" }
        assertThat(playlist(started)).contains("#EXT-X-MEDIA-SEQUENCE:7")
        // The first address may have been good for one time only.
        assertThat(provider.requests.count { it == "/moved.m3u8" }).isEqualTo(asked)
    }

    @Test
    fun `a station has no end, and a film has`() {
        assertThat(relay("/radio").start().endless).isTrue()
        assertThat(relay("/hls/master.m3u8").start().endless).isTrue()
        assertThat(relay("/movie/u/p/9.mkv").start().endless).isFalse()
    }

    @Test
    fun `an HLS channel is passed through with every address pointing at the phone`() {
        val started = relay("/hls/master.m3u8").start()
        assertThat(started.kind).isEqualTo(CastRelay.Kind.HLS)
        val master = get(started.url).use { r ->
            assertThat(r.header("Access-Control-Allow-Origin")).isEqualTo("*")
            r.body!!.string()
        }
        assertThat(master).doesNotContain("variant/low.m3u8")
        val variantUrl = master.lines().first { it.startsWith("http") }
        assertThat(variantUrl).startsWith(started.url.substringBefore("/hls?"))
        val variant = get(variantUrl).use { it.body!!.string() }
        assertThat(variant).contains("#EXT-X-MEDIA-SEQUENCE:7")
        val segmentUrl = variant.lines().first { it.startsWith("http") }
        get(segmentUrl).use { r ->
            assertThat(r.code).isEqualTo(200)
            assertThat(r.header("Access-Control-Allow-Origin")).isEqualTo("*")
            assertThat(r.body!!.bytes()).isEqualTo(ts.copyOfRange(0, 188 * 20))
        }
        // The provider saw its own addresses, query strings intact, with the header it insists on.
        assertThat(provider.requests).containsAtLeast("/hls/master.m3u8", "/hls/variant/low.m3u8?t=1", "/hls/variant/seg7.ts?k=v&x=1")
    }

    @Test
    fun `a film file is passed through, seeking included`() {
        val started = relay("/movie/u/p/9.mkv").start()
        assertThat(started.kind).isEqualTo(CastRelay.Kind.FILE)
        assertThat(started.contentType).isEqualTo("video/x-matroska") // from the file itself, not the server's octet-stream
        get(started.url).use { r ->
            assertThat(r.code).isEqualTo(200)
            assertThat(r.header("Content-Type")).isEqualTo("video/x-matroska")
            assertThat(r.header("Accept-Ranges")).isEqualTo("bytes")
            assertThat(r.body!!.bytes()).isEqualTo(mkv)
        }
        get(started.url, "bytes=1000-1999").use { r ->
            assertThat(r.code).isEqualTo(206)
            assertThat(r.header("Content-Range")).isEqualTo("bytes 1000-1999/${mkv.size}")
            assertThat(r.body!!.bytes()).isEqualTo(mkv.copyOfRange(1000, 2000))
        }
        get(started.url, "bytes=4000-").use { r ->
            assertThat(r.code).isEqualTo(206)
            assertThat(r.body!!.bytes()).isEqualTo(mkv.copyOfRange(4000, mkv.size))
        }
    }

    @Test
    fun `a provider that refuses the stream fails the start`() {
        val failure = runCatching { relay("/live/u/p/1.ts", userAgent = "SomethingElse").start() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(failure!!.message).contains("403")
        // Nor is the television given a page to play as a film.
        provider.webPage = true
        assertThat(runCatching { relay("/live/u/p/1.ts").start() }.exceptionOrNull()).isInstanceOf(IOException::class.java)
    }

    @Test
    fun `requests without the token get nothing`() {
        val started = relay("/movie/u/p/9.mkv").start()
        val root = started.url.substringBefore("/", "").ifEmpty { started.url }
        val origin = Regex("^http://[^/]+").find(started.url)!!.value
        get("$origin/file").use { assertThat(it.code).isEqualTo(404) }
        get("$origin/0000000000000000/file").use { assertThat(it.code).isEqualTo(404) }
        assertThat(root).isNotEmpty()
    }

    @Test
    fun `the relay fetches nothing that it didn't write itself`() {
        val started = relay("/hls/master.m3u8").start()
        val origin = started.url.substringBefore("/hls?")
        val asked = provider.requests.size
        for (address in listOf("file:///etc/passwd", "${provider.base}/hls/variant/low.m3u8?t=1")) {
            val written = address.encodeUtf8().base64Url()
            get("$origin/p?u=$written").use { assertThat(it.code).isEqualTo(400) }
            get("$origin/hls?u=$written").use { assertThat(it.code).isEqualTo(400) }
            // Nor what another cast has written.
            get("$origin/p?u=${SealedAddresses().seal(address)}").use { assertThat(it.code).isEqualTo(400) }
        }
        assertThat(provider.requests).hasSize(asked)
    }

    @Test
    fun `stream kinds are told apart by content, not by name`() {
        assertThat(CastRelay.looksLikeTs(ts.copyOfRange(0, 4096))).isTrue()
        assertThat(CastRelay.looksLikeTs(ByteArray(7) { 1 } + ts.copyOfRange(0, 4000))).isTrue()
        assertThat(CastRelay.looksLikeTs(mkv)).isFalse()
        assertThat(CastRelay.looksLikeTs("#EXTM3U\n".toByteArray())).isFalse()
        val mp4 = byteArrayOf(0, 0, 0, 0x18) + "ftypisom".toByteArray()
        assertThat(CastRelay.fileType("application/octet-stream", mp4, "http://h/movie/1.mkv")).isEqualTo("video/mp4")
        assertThat(CastRelay.fileType("", ByteArray(0), "http://h/movie/1.mkv?x=1")).isEqualTo("video/x-matroska")
        assertThat(CastRelay.fileType("video/webm", mkv, "http://h/1")).isEqualTo("video/webm")
    }
}
