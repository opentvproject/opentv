/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.SubtitleLook
import app.opentv.data.remote.server.ServerSubtitle
import app.opentv.player.ServedStream
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Moving about in a film that is on a television, and its subtitles. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class CastFilmTest {
    @get:Rule val folder = TemporaryFolder()

    private val clip = javaClass.classLoader!!.getResourceAsStream("cast/sample.ts")!!.use { it.readBytes() }.let { it.copyOf(it.size / 188 * 188) }
    private val film = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(5_000)

    private val provider = FakeHttpServer { request ->
        when (val path = request.path) {
            "/film.mkv" -> {
                val range = request.headers["range"]
                val type = "Content-Type" to "video/x-matroska"
                if (range == null) Response(200, film, mapOf(type, "Accept-Ranges" to "bytes"))
                else Response(206, film.copyOfRange(0, 1), mapOf(type, "Content-Range" to "bytes 0-0/${film.size}"))
            }
            "/film.m3u8" -> Response(
                200, "#EXTM3U\n#EXT-X-TARGETDURATION:600\n#EXT-X-MEDIA-SEQUENCE:0\n" + (0..5).joinToString("") { "#EXTINF:600.0,\npiece$it.ts\n" } + "#EXT-X-ENDLIST\n",
                "application/vnd.apple.mpegurl",
            )
            "/news.m3u8" -> Response(200, "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:7\n#EXTINF:4.0,\npiece7.ts\n", "application/x-mpegURL")
            "/server.srt" -> Response(200, srt("From the server"), "text/plain")
            else -> if (path.startsWith("/piece")) Response(200, clip, mapOf("Content-Type" to "video/mp2t")) else Response(404)
        }
    }

    private val chromecast = FakeReceiver().apply { length = 5_400.0 }
    private val dlna = FakeDlnaTv(fetches = true).apply { length = 5_400.0; inHandMillis = 60_000 }
    private val http = OkHttpClient()
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val look = MutableStateFlow(SubtitleLook())
    private val manager = CastManager(
        ApplicationProvider.getApplicationContext(), http, scope,
        newClient = {
            if (it.dlna != null) DlnaClient(it, http, pollMillis = 40, lostMillis = 2_000, startMillis = 2_000, silentMillis = 300)
            else CastClient(it, openSocket = { d -> Socket(d.host, d.port) }, heartbeatMillis = 100, pollMillis = 100)
        },
        confirmMillis = 100, look = look, pressesMillis = 150,
    )
    private val told = CopyOnWriteArrayList<CastState>().also { all -> scope.launch { manager.state.collect { all += it } } }

    @After
    fun tearDown() {
        runBlocking {
            val ending = withContext(main) { manager.stop() }
            assertWithMessage("ended").that(withTimeoutOrNull(15_000) { ending.join() }).isNotNull()
        }
        scope.cancel()
        main.close()
        chromecast.close()
        dlna.close()
        provider.close()
    }

    private fun until(what: String, seconds: Int = 15, holds: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1_000L
        while (!holds()) {
            assertWithMessage("Never: $what (${manager.state.value}, ${manager.subtitles.value}, ${dlna.names()}, ${chromecast.types()})")
                .that(System.currentTimeMillis()).isLessThan(deadline)
            Thread.sleep(20)
        }
    }

    private fun <T> onMain(what: () -> T): T = runBlocking { withContext(main) { what() } }
    private val casting get() = manager.state.value as? CastState.Casting
    private fun player() = casting?.status?.playerState

    private fun srt(vararg texts: String) = texts.withIndex().joinToString("") { (i, text) -> "${i + 1}\n00:00:${10 + 10 * i},000 --> 00:00:${15 + 10 * i},000\n$text\n\n" }
    private fun file(text: String, label: String = text, language: String? = "en"): CastSubtitle {
        val at = File(folder.root, "${folder.root.list()!!.size}.srt").apply { writeText(srt(text)) }
        return CastSubtitle(Uri.fromFile(at).toString(), "application/x-subrip", label, language)
    }

    private fun cast(
        path: String = "/film.mkv", to: CastDevice = CastDevice("Test TV", "127.0.0.1", chromecast.server.localPort),
        subtitles: CastSubtitles = CastSubtitles(), startMillis: Long = 0, live: Boolean = false, served: ServedStream? = null, own: CastSubtitle? = null,
    ) {
        onMain { manager.cast(to, CastRequest(provider.url + path, "A film", "OpenTVTest/1", live, startMillis, served = served, subtitles = subtitles, subtitleOfItsOwn = own)) }
        until("on the television") { player() == CastPlayerState.PLAYING }
        told.clear()
    }

    // ---- What the pretend televisions have been told -----------------------------------------

    private fun load() = chromecast.last("LOAD").second
    private fun tracks(): List<JsonObject> = load()["media"]!!.jsonObject["tracks"]?.jsonArray?.map { it.jsonObject }.orEmpty()
    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.contentOrNull
    private fun fetch(url: String, method: String = "GET", header: Pair<String, String>? = null) =
        http.newCall(Request.Builder().url(url).method(method, null).apply { header?.let { header(it.first, it.second) } }.build()).execute()
    private fun body(url: String) = fetch(url).use { assertThat(it.code).isEqualTo(200); it.body!!.string() }

    /** What the pretend Chromecast shows, if that is one of the files. */
    private fun shown(): String? = chromecast.active.singleOrNull()?.let { on -> tracks().firstOrNull { it["trackId"]!!.jsonPrimitive.int == on } }?.text("trackContentId")?.let(::body)
    private fun described() = dlna.last("SetAVTransportURI").getValue("CurrentURIMetaData")
    private fun given() = dlna.names().count { it == "SetAVTransportURI" }

    // ---- Back and forward ---------------------------------------------------------------------

    @Test
    fun `presses in a row are one jump`() {
        cast(startMillis = 600_000)
        onMain { repeat(3) { manager.skip(15.0) } }
        assertThat(manager.goingTo.value).isEqualTo(645.0)
        until("there") { casting!!.status.positionSeconds == 645.0 && manager.goingTo.value == null }
        assertThat(chromecast.types().count { it == "SEEK" }).isEqualTo(1)
        onMain { manager.skip(-15.0); manager.skip(-15.0) }
        until("back") { casting!!.status.positionSeconds == 615.0 }
        assertThat(chromecast.loads()).hasSize(1)
    }

    @Test
    fun `there is nothing before the beginning, and the end isn't gone past by accident`() {
        cast(startMillis = 20_000)
        onMain { repeat(3) { manager.skip(-15.0) } }
        until("at the beginning") { chromecast.types().contains("SEEK") && casting!!.status.positionSeconds == 0.0 }
        onMain { manager.seekTo(5_380.0) }
        until("near the end") { casting!!.status.positionSeconds == 5_380.0 && manager.goingTo.value == null }
        onMain { repeat(4) { manager.skip(15.0) } }
        until("nearer") { casting!!.status.positionSeconds == 5_390.0 && manager.goingTo.value == null }
        // Past that it stays where it is, and doesn't go back.
        onMain { manager.seekTo(5_395.0) }
        until("nearly over") { casting!!.status.positionSeconds == 5_395.0 && manager.goingTo.value == null }
        onMain { manager.skip(15.0) }
        assertThat(manager.goingTo.value).isEqualTo(5_395.0)
    }

    @Test
    fun `a paused film stays paused as one moves about in it`() {
        cast(startMillis = 600_000)
        onMain { manager.togglePause() }
        until("paused") { player() == CastPlayerState.PAUSED }
        onMain { manager.skip(15.0) }
        until("there") { casting!!.status.positionSeconds == 615.0 }
        assertThat(player()).isEqualTo(CastPlayerState.PAUSED)
    }

    @Test
    fun `a channel has no way back`() {
        chromecast.runs = true
        cast("/news.m3u8", live = true)
        onMain { manager.skip(-15.0) }
        assertThat(manager.goingTo.value).isNull()
        Thread.sleep(400)
        assertThat(chromecast.types()).doesNotContain("SEEK")
    }

    @Test
    fun `a television with DLNA moves about in a film as well`() {
        cast(to = dlna.device, startMillis = 600_000)
        until("begun") { casting!!.status.positionSeconds >= 600 && "Seek" in dlna.names() }
        onMain { repeat(2) { manager.skip(-15.0) } }
        until("there") { dlna.last("Seek")["Target"]!!.let { Didl.seconds(it)!! in 570.0..580.0 } && manager.goingTo.value == null }
        assertThat(given()).isEqualTo(1)
    }

    @Test
    fun `one that has the film as a single stream is given it anew from there`() {
        cast("/film.m3u8", to = dlna.device, startMillis = 1_300_000)
        onMain { repeat(2) { manager.skip(900.0) } }
        until("given again") { given() == 2 && player() == CastPlayerState.PLAYING }
        assertThat(provider.requests.map { it.path }).contains("/piece5.ts")
        assertThat(casting!!.status.positionSeconds).isAtLeast(3_000.0)
        assertThat(told.filterIsInstance<CastState.Failed>()).isEmpty()
    }

    // ---- Subtitles on a Chromecast --------------------------------------------------------------

    @Test
    fun `the subtitles go with the film`() {
        val english = file("Hello")
        val german = file("Hallo", language = "de")
        cast(subtitles = CastSubtitles(listOf(english, german), on = german))
        assertThat(tracks().map { it.text("name") }).containsExactly("Hello", "Hallo").inOrder()
        assertThat(tracks().map { it.text("language") }).containsExactly("en", "de").inOrder()
        for (track in tracks()) {
            assertThat(track.text("type")).isEqualTo("TEXT")
            assertThat(track.text("subtype")).isEqualTo("SUBTITLES")
            assertThat(track.text("trackContentType")).isEqualTo("text/vtt")
        }
        assertThat(shown()).isEqualTo("WEBVTT\n\n00:00:10.000 --> 00:00:15.000\nHallo\n\n")
        // The television fetches them with a page from somewhere else, which may only read what says that it may.
        fetch(tracks()[0].text("trackContentId")!!).use {
            assertThat(it.header("Access-Control-Allow-Origin")).isEqualTo("*")
            assertThat(it.header("Content-Type")).isEqualTo("text/vtt; charset=utf-8")
        }
        // They keep their own look unless the viewer has said how they want it.
        assertThat(load()["media"]!!.jsonObject["textTrackStyle"]).isNull()
    }

    @Test
    fun `a film without any is given as ever`() {
        cast()
        assertThat(tracks()).isEmpty()
        assertThat(load()["activeTrackIds"]).isNull()
    }

    @Test
    fun `it has them all, and is only told which one`() {
        val files = listOf(file("Hello"), file("Hallo"))
        cast(subtitles = CastSubtitles(files))
        assertThat(chromecast.active).isEmpty()
        onMain { manager.showSubtitle(files[1]) }
        until("on") { shown()?.contains("Hallo") == true }
        assertThat(manager.subtitles.value.on).isEqualTo(files[1])
        onMain { manager.showSubtitle(files[0]) }
        until("the other") { shown()?.contains("Hello") == true }
        onMain { manager.showSubtitle(null) }
        until("off") { chromecast.active.isEmpty() }
        assertThat(chromecast.loads()).hasSize(1)
    }

    @Test
    fun `one that is found later comes with the film anew, from where it is`() {
        cast(startMillis = 600_000)
        chromecast.position = 725.0
        until("seen") { casting!!.status.positionSeconds == 725.0 }
        val found = file("Found")
        onMain { manager.showSubtitle(found) }
        until("on") { chromecast.loads().size == 2 && shown()?.contains("Found") == true && player() == CastPlayerState.PLAYING }
        assertThat(load()["currentTime"]!!.jsonPrimitive.double).isEqualTo(725.0)
        assertThat(manager.subtitles.value).isEqualTo(CastSubtitles(listOf(found), on = found))
        assertThat(told.all { it is CastState.Casting }).isTrue()
    }

    @Test
    fun `a paused film stays paused with them`() {
        cast()
        onMain { manager.togglePause() }
        until("paused") { player() == CastPlayerState.PAUSED }
        onMain { manager.showSubtitle(file("Found")) }
        until("on") { chromecast.loads().size == 2 && player() == CastPlayerState.PAUSED }
        assertThat(load().text("autoplay")).isEqualTo("false")
    }

    @Test
    fun `their timing can be moved while one watches`() {
        val file = file("Hello")
        cast(subtitles = CastSubtitles(listOf(file), on = file, delayMillis = 1_000))
        assertThat(shown()).contains("00:00:11.000 --> 00:00:16.000")
        val before = tracks().single().text("trackContentId")
        onMain { repeat(5) { manager.delaySubtitles(1_250 + 250 * it) } }
        until("later") { chromecast.loads().size == 2 && shown()?.contains("00:00:12.250 --> 00:00:17.250") == true }
        // It may keep what it has had from an address.
        assertThat(tracks().single().text("trackContentId")).isNotEqualTo(before)
        Thread.sleep(500)
        assertThat(chromecast.loads()).hasSize(2)
        // With none on there is nothing to be moved.
        onMain { manager.showSubtitle(null) }
        until("off") { chromecast.active.isEmpty() }
        onMain { manager.delaySubtitles(0) }
        Thread.sleep(500)
        assertThat(chromecast.loads()).hasSize(2)
        onMain { manager.showSubtitle(file) }
        until("on again") { chromecast.loads().size == 3 && shown()?.contains("00:00:10.000 --> 00:00:15.000") == true }
    }

    @Test
    fun `a film that isn't taken with subtitles is shown without them`() {
        chromecast.refuses = { it["activeTrackIds"] != null }
        val file = file("Hello")
        cast(subtitles = CastSubtitles(listOf(file), on = file))
        assertThat(manager.subtitles.value.on).isNull()
        assertThat(manager.subtitles.value.unreadable).isEqualTo(file)
        assertThat(chromecast.loads()).hasSize(2)
        // Nor do they end it when they come later.
        val other = file("Other")
        onMain { manager.showSubtitle(other) }
        until("without") { manager.subtitles.value.unreadable == other && chromecast.loads().size == 4 && player() == CastPlayerState.PLAYING }
        assertThat(told.all { it is CastState.Casting }).isTrue()
    }

    @Test
    fun `a film that isn't taken either way isn't blamed on them`() {
        chromecast.acceptsMedia = false
        val file = file("Hello")
        onMain {
            manager.cast(
                CastDevice("Test TV", "127.0.0.1", chromecast.server.localPort),
                CastRequest(provider.url + "/film.mkv", "A film", "OpenTVTest/1", live = false, subtitles = CastSubtitles(listOf(file), on = file)),
            )
        }
        until("given up") { manager.state.value is CastState.Failed }
        assertThat(manager.subtitles.value).isEqualTo(CastSubtitles(listOf(file), on = file))
    }

    @Test
    fun `a file that can't be read is said to be so, and the film goes on`() {
        val broken = CastSubtitle(Uri.fromFile(File(folder.root, "gone.srt")).toString(), "application/x-subrip", "Gone")
        cast(subtitles = CastSubtitles(listOf(broken), on = broken))
        assertThat(manager.subtitles.value).isEqualTo(CastSubtitles(listOf(broken), on = null, unreadable = broken))
        val page = CastSubtitle("${provider.url}/nothing.srt", "application/x-subrip", "Nothing")
        onMain { manager.showSubtitle(page) }
        until("said") { manager.subtitles.value.unreadable == page }
        assertThat(chromecast.loads()).hasSize(1)
        assertThat(player()).isEqualTo(CastPlayerState.PLAYING)
        // Until something else is asked for.
        val good = file("Hello")
        onMain { manager.showSubtitle(good) }
        until("on") { shown()?.contains("Hello") == true }
        assertThat(manager.subtitles.value.unreadable).isNull()
    }

    /** A media server, whose addresses are new each time. */
    private inner class Server : ServedStream {
        val opened = CopyOnWriteArrayList<Boolean>()
        override suspend fun open(converted: Boolean, afresh: Boolean): ServedStream.Opened {
            opened += afresh
            fun file(language: String, label: String) = ServerSubtitle("${provider.url}/server.srt?n=${opened.size}&l=$language", "application/x-subrip", language, label)
            return ServedStream.Opened("${provider.url}/film.m3u8", listOf(file("eng", "English"), file("ger", "German")))
        }
    }

    @Test
    fun `those of a media server are offered, and what was on here is on there`() {
        cast(served = Server(), own = CastSubtitle("", "", "German", "de"))
        assertThat(manager.subtitles.value.files.map { it.label }).containsExactly("English", "German").inOrder()
        assertThat(manager.subtitles.value.on?.label).isEqualTo("German")
        assertThat(shown()).contains("From the server")
        assertThat(chromecast.toString() + load()).doesNotContain(provider.url)
    }

    @Test
    fun `they are still on after a film was begun somewhere else in it`() {
        val server = Server()
        cast(to = dlna.device, served = server)
        val added = file("Added")
        onMain { manager.showSubtitle(added) }
        until("given with it") { given() == 2 && player() == CastPlayerState.PLAYING }
        assertThat(manager.subtitles.value.on).isEqualTo(added)
        assertThat(manager.subtitles.value.files.map { it.label }).containsExactly("Added", "English", "German").inOrder()
        onMain { manager.showSubtitle(manager.subtitles.value.files.first { it.label == "German" }) }
        until("given with the other") { given() == 3 && player() == CastPlayerState.PLAYING }
        onMain { manager.seekTo(1_900.0) }
        until("given from there") { given() == 4 && player() == CastPlayerState.PLAYING }
        assertThat(manager.subtitles.value.on?.label).isEqualTo("German")
        assertThat(manager.subtitles.value.on?.address).contains("n=${server.opened.size}&")
        assertThat(manager.subtitles.value.files).hasSize(3)
        assertThat(told.filterIsInstance<CastState.Failed>()).isEmpty()
    }

    @Test
    fun `those in the stream itself can be had too`() {
        chromecast.finds = """{"trackId":1,"type":"AUDIO","language":"en"},{"trackId":2,"type":"TEXT","name":"English","language":"en"},{"trackId":3,"type":"TEXT","language":"de"}"""
        chromecast.runs = true
        cast("/news.m3u8", live = true)
        until("told of") { casting!!.status.ownTexts.size == 2 }
        chromecast.active = listOf(1)
        chromecast.mediaStatus(0)
        until("heard") { casting!!.status.tracksOn == setOf(1) }
        val german = casting!!.status.ownTexts.last()
        onMain { manager.showSubtitle(german) }
        // The device has it a moment before the phone has noted it.
        until("on") { chromecast.active == listOf(1, 3) && casting!!.status.tracksOn == setOf(1, 3) }
        // The channel breaks off and is put back.
        chromecast.finds = chromecast.finds.replace("\"trackId\":3", "\"trackId\":7")
        chromecast.say("IDLE", "ERROR")
        until("put back with them") { chromecast.loads().size == 2 && chromecast.active == listOf(7) && player() == CastPlayerState.PLAYING }
        onMain { manager.showSubtitle(null) }
        until("off") { chromecast.active.isEmpty() }
    }

    @Test
    fun `they look as the viewer wants them, also from now on`() {
        look.value = SubtitleLook(custom = true, sizePercent = 150, colour = SubtitleLook.Colour.YELLOW, background = SubtitleLook.Background.SHADE, edge = SubtitleLook.Edge.NONE)
        val file = file("Hello")
        cast(subtitles = CastSubtitles(listOf(file), on = file))
        val style = load()["media"]!!.jsonObject["textTrackStyle"]!!.jsonObject
        assertThat(style.text("foregroundColor")).isEqualTo("#FFEB3BFF")
        assertThat(style.text("backgroundColor")).isEqualTo("#00000099")
        assertThat(style.text("edgeType")).isEqualTo("NONE")
        assertThat(style["fontScale"]!!.jsonPrimitive.double).isEqualTo(1.5)
        look.value = look.value.copy(sizePercent = 200)
        until("told") { "EDIT_TRACKS_INFO" in chromecast.types() }
        val edit = chromecast.last("EDIT_TRACKS_INFO").second
        assertThat(edit["textTrackStyle"]!!.jsonObject["fontScale"]!!.jsonPrimitive.double).isEqualTo(2.0)
        // It says nothing about which are on, for they stay on.
        assertThat(edit["activeTrackIds"]).isNull()
        assertThat(shown()).contains("Hello")
    }

    // ---- And on a television with DLNA -----------------------------------------------------------

    @Test
    fun `a television with DLNA finds them beside the film`() {
        val file = file("Hello")
        cast(to = dlna.device, subtitles = CastSubtitles(listOf(file), on = file))
        val film = dlna.uri
        val text = film.replace(".mkv", ".srt")
        assertThat(described()).contains("<sec:CaptionInfo sec:type=\"srt\">$text</sec:CaptionInfo>")
        assertThat(described()).contains("<sec:CaptionInfoEx sec:type=\"srt\">$text</sec:CaptionInfoEx>")
        assertThat(described()).contains("pv:subtitleFileUri=\"$text\"")
        assertThat(described()).contains("<res protocolInfo=\"http-get:*:text/srt:*\">$text</res>")
        fetch(text).use {
            assertThat(it.header("Content-Type")).isEqualTo("text/srt; charset=utf-8")
            assertThat(it.body!!.string()).isEqualTo("1\r\n00:00:10,000 --> 00:00:15,000\r\nHello\r\n\r\n")
        }
        fetch(text, "HEAD").use { assertThat(it.code).isEqualTo(200) }
        // Samsung's ask for them so.
        fetch(film, "HEAD", "getCaptionInfo.sec" to "1").use { assertThat(it.header("CaptionInfo.sec")).isEqualTo(text) }
        fetch(film, "HEAD").use { assertThat(it.header("CaptionInfo.sec")).isNull() }
        fetch(text.replace(Regex("film\\d+"), "film99")).use { assertThat(it.code).isEqualTo(404) }
    }

    @Test
    fun `it is given the film anew to change them, from where it is`() {
        cast(to = dlna.device, startMillis = 600_000)
        until("begun") { casting!!.status.positionSeconds >= 600 && "Seek" in dlna.names() }
        assertThat(described()).doesNotContain("CaptionInfo")
        onMain { manager.showSubtitle(file("Hello")) }
        until("given with them") { given() == 2 && "CaptionInfo" in described() && player() == CastPlayerState.PLAYING }
        until("where it was") { Didl.seconds(dlna.last("Seek")["Target"])!! in 598.0..620.0 && dlna.orders.last { it.first in setOf("Seek", "Play") }.first == "Seek" }
        val first = dlna.uri
        onMain { manager.delaySubtitles(-2_000) }
        until("given with other times") { given() == 3 && player() == CastPlayerState.PLAYING }
        assertThat(dlna.uri).isNotEqualTo(first)
        assertThat(body(dlna.uri.replace(".mkv", ".srt"))).contains("00:00:08,000 --> 00:00:13,000")
        onMain { manager.showSubtitle(null) }
        until("given without") { given() == 4 && player() == CastPlayerState.PLAYING }
        assertThat(described()).doesNotContain("CaptionInfo")
        onMain { manager.showSubtitle(null) }
        Thread.sleep(400)
        assertThat(given()).isEqualTo(4)
        assertThat(told.all { it is CastState.Casting }).isTrue()
    }

    @Test
    fun `it stays paused there too`() {
        cast(to = dlna.device, startMillis = 600_000)
        until("begun") { "Seek" in dlna.names() }
        onMain { manager.togglePause() }
        until("paused") { player() == CastPlayerState.PAUSED }
        onMain { manager.showSubtitle(file("Hello")) }
        until("given with them, and left standing") { given() == 2 && dlna.state == "PAUSED_PLAYBACK" && player() == CastPlayerState.PAUSED }
        assertThat(dlna.names().takeLast(3)).containsExactly("Play", "Seek", "Pause").inOrder()
    }

    @Test
    fun `a film that is begun in the middle has them in the right place`() {
        val file = CastSubtitle(
            Uri.fromFile(folder.newFile("late.srt").apply { writeText("1\n00:20:05,000 --> 00:20:07,000\nLate\n\n2\n00:00:05,000 --> 00:00:06,000\nEarly\n\n") }).toString(),
            "application/x-subrip",
        )
        cast("/film.m3u8", to = dlna.device, startMillis = 1_300_000, subtitles = CastSubtitles(listOf(file), on = file))
        // It counts from the beginning of the piece that it was given first, twenty minutes into the film.
        assertThat(body(dlna.uri.substringBeforeLast('.') + ".srt")).isEqualTo("\uFEFF1\r\n00:00:05,000 --> 00:00:07,000\r\nLate\r\n\r\n".removePrefix("\uFEFF"))
    }

    @Test
    fun `one that can't make sense of them gets the film alone`() {
        dlna.refusals["SetAVTransportURI"] = mutableListOf(402)
        val file = file("Hello")
        cast(to = dlna.device, subtitles = CastSubtitles(listOf(file), on = file))
        assertThat(given()).isEqualTo(2)
        assertThat(described()).contains("<dc:title>A film</dc:title>")
        assertThat(described()).doesNotContain("CaptionInfo")
    }
}
