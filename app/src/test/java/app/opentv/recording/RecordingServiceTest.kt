/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.room.withTransaction
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.player.PlaybackErrors
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeNfs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Recording a channel whose provider breaks off again and again. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class RecordingServiceTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph = ServiceLocator.get(app)
    private val file = File(app.cacheDir, "recording-test.ts")
    private val sources = mutableListOf<Long>()
    private var service: ServiceController<RecordingService>? = null
    private var id = 0L

    private var asked = 0
    private var answer: (n: Int, FakeHttpServer.Request) -> FakeHttpServer.Response = { _, _ -> FakeHttpServer.Response(503) }
    private val server = FakeHttpServer { request -> answer(++asked, request) }
    private val nas = FakeNfs()

    @After
    fun tearDown() = runBlocking<Unit> {
        service?.destroy()
        server.close()
        nas.close()
        graph.settings.setNfs(NfsConfig("", "", "OpenTV", ""))
        graph.recordingRepository.delete(id)
        for (source in sources) {
            graph.database.channels().deleteForSource(source)
            graph.database.sources().delete(source)
        }
        file.delete()
    }

    /** Half a minute of picture, to be told apart by its [mark]. */
    private fun picture(mark: Int): ByteArray {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        return ByteArray(600_000) { mark.toByte() }.also { it[0] = 0x47 }
    }

    private fun record(
        url: String, sourceId: Long = 0, booked: Boolean = false, to: String = file.absolutePath, meanwhile: () -> Unit = {},
    ) = runBlocking {
        file.delete()
        id = graph.recordingRepository.insert(
            Recording(
                channelId = 1, sourceId = sourceId, channelName = "News", title = "News", filePath = to, streamUrl = url,
                scheduledEndMillis = if (booked) System.currentTimeMillis() + 600_000 else 0, status = RecordingStatus.SCHEDULED,
            ),
        )
        meanwhile()
        RecordingService.start(app, id)
        val intent = shadowOf(app).nextStartedService
        service = Robolectric.buildService(RecordingService::class.java, intent).create().startCommand(0, 1)
    }

    private fun stop(meanwhile: () -> Unit = {}): Recording {
        RecordingService.stop(app, id)
        service!!.withIntent(shadowOf(app).nextStartedService).startCommand(0, 2)
        meanwhile()
        return finished()
    }

    private fun until(what: String, there: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (!there()) {
            check(System.nanoTime() < end) { "Never: $what. Asked $asked times, saved ${file.length()}" }
            Thread.sleep(20)
        }
    }

    private fun row(): Recording = runBlocking { graph.recordingRepository.byId(id)!! }

    private fun finished(): Recording {
        until("finished") { row().status in setOf(RecordingStatus.COMPLETED, RecordingStatus.FAILED) }
        return row()
    }

    /** What was recorded, as the marks of its pieces. */
    private fun saved(bytes: ByteArray = file.readBytes()): List<Int> {
        assertThat(bytes.size % 600_000).isEqualTo(0)
        return (bytes.indices step 600_000).map { bytes[it + 1].toInt() }
    }

    /** Up to 0.15.8 each of them counted as one that had brought nothing, and the fifth was the last. */
    @Test
    fun `connections that end with an error have still brought what they have`() {
        answer = { n, _ ->
            when {
                n <= 7 -> FakeHttpServer.Response(200, picture(n), cutOff = true)
                n == 8 -> FakeHttpServer.Response(200, "<html>Back soon</html>", "text/html")
                else -> FakeHttpServer.Response(503)
            }
        }
        record("${server.url}/live/7.ts")
        until("all seven") { asked >= 9 }
        val recording = stop()
        assertThat(saved()).containsExactly(1, 2, 3, 4, 5, 6, 7).inOrder()
        assertThat(recording.status).isEqualTo(RecordingStatus.COMPLETED)
        assertThat(recording.sizeBytes).isEqualTo(7 * 600_000L)
    }

    /**
     * As when Record is pressed twice while a refresh keeps the database busy. Up to 0.15.8 nothing tidied
     * up after that: the app went on as if it were recording, notification and all, until it was closed.
     */
    @Test
    fun `one that is stopped before it has begun is over as well`() {
        answer = { _, _ -> FakeHttpServer.Response(200, picture(1)) }
        val free = CountDownLatch(1)
        record("${server.url}/live/7.ts") {
            val busy = CountDownLatch(1)
            thread { runBlocking { graph.database.withTransaction { busy.countDown(); free.await() } } }
            busy.await()
        }
        assertThat(stop { free.countDown() }.status).isEqualTo(RecordingStatus.FAILED)
        until("let go of") { !RecordingLiveState.isClaimed(id) }
        assertThat(asked).isEqualTo(0)

        repeat(25) {
            record("${server.url}/live/7.ts")
            stop()
            until("let go of") { !RecordingLiveState.isClaimed(id) }
        }
    }

    @Test
    fun `a web page is not a recording, and the user is told what came`() {
        answer = { _, _ -> FakeHttpServer.Response(200, "<html>Your account has expired</html>", "text/html; charset=utf-8") }
        record("${server.url}/live/7")
        val recording = finished()
        assertThat(recording.status).isEqualTo(RecordingStatus.FAILED)
        assertThat(recording.error).isEqualTo(PlaybackErrors.WEB_PAGE)
        assertThat(file.length()).isEqualTo(0)
        assertThat(asked).isEqualTo(5)
    }

    /** Scripts that pass a channel on often forget to say what it is. */
    @Test
    fun `a channel that is called a web page is recorded all the same`() {
        answer = { n, _ -> if (n > 1) FakeHttpServer.Response(503) else FakeHttpServer.Response(200, picture(3), mapOf("Content-Type" to "text/html; charset=UTF-8")) }
        record("${server.url}/play/live.php")
        until("the channel") { file.length() == 600_000L }
        assertThat(stop().status).isEqualTo(RecordingStatus.COMPLETED)
        assertThat(saved()).containsExactly(3)
    }

    /** Up to 0.15.8 a provider that was down when a booking began was only ever asked for the playlist after that. */
    @Test
    fun `whichever address the channel has, it is found when the server is up`() {
        for (works in listOf("ts", "m3u8")) {
            asked = 0
            val paths = mutableListOf<String>()
            var shown = false
            answer = { n, request ->
                paths += request.path.substringAfterLast('/')
                when {
                    n <= 2 || shown -> FakeHttpServer.Response(503)
                    request.path.startsWith("/live/p") -> FakeHttpServer.Response(200, picture(5)).also { shown = true }
                    !request.path.endsWith(works) -> FakeHttpServer.Response(403)
                    works == "ts" -> FakeHttpServer.Response(200, picture(5)).also { shown = true }
                    else -> FakeHttpServer.Response(200, "#EXTM3U\n#EXTINF:4,\np1.ts\n#EXT-X-ENDLIST\n", "application/vnd.apple.mpegurl")
                }
            }
            record("${server.url}/live/7.ts")
            until("the channel") { file.length() == 600_000L }
            if (works == "ts") stop() else finished()
            assertThat(paths.take(3)).containsExactly("7.ts", "7.m3u8", "7.ts").inOrder()
            assertThat(row().status).isEqualTo(RecordingStatus.COMPLETED)
            runBlocking { graph.recordingRepository.delete(id) }
            service!!.destroy()
        }
    }

    @Test
    fun `a temporary web page between two parts of a recording is never written to the file`() {
        val first = picture(1)
        val second = picture(2)
        answer = { n, _ ->
            when (n) {
                1 -> FakeHttpServer.Response(200, first, cutOff = true)
                2 -> FakeHttpServer.Response(200, "<html>Back soon</html>", "text/html")
                3 -> FakeHttpServer.Response(200, second)
                else -> FakeHttpServer.Response(503)
            }
        }
        record("${server.url}/live/7.ts")
        until("the connection after both pictures") { asked >= 4 }
        val recording = stop()
        assertThat(recording.status).isEqualTo(RecordingStatus.COMPLETED)
        assertThat(recording.sizeBytes).isEqualTo(1_200_000L)
        assertThat(file.readBytes()).isEqualTo(first + second)
    }

    private fun playlist(from: Int, to: Int, over: Boolean = false) = FakeHttpServer.Response(
        200,
        "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$from\n" + (from..to).joinToString("") { "#EXTINF:1,\np$it.ts\n" } +
            if (over) "#EXT-X-ENDLIST\n" else "",
        "application/vnd.apple.mpegurl",
    )

    @Test
    fun `an overlapping live playlist after a break does not duplicate saved segments`() {
        var lists = 0
        answer = { _, request ->
            when {
                request.path.endsWith(".ts") -> FakeHttpServer.Response(
                    200, picture(request.path.substringAfterLast("/p").removeSuffix(".ts").toInt()),
                )
                else -> when (++lists) {
                    1 -> playlist(41, 43)
                    2 -> playlist(41, 44, over = true)
                    3 -> FakeHttpServer.Response(503)
                    else -> playlist(43, 46)
                }
            }
        }
        record("${server.url}/live/7.m3u8", booked = true)
        until("the resumed stream") { file.length() >= 6 * 600_000L }
        val recording = stop()
        assertThat(recording.status).isEqualTo(RecordingStatus.COMPLETED)
        assertThat(recording.sizeBytes).isEqualTo(6 * 600_000L)
        assertThat(saved()).containsExactly(41, 42, 43, 44, 45, 46).inOrder()
    }

    @Test
    fun `a channel in pieces goes on after a break, booked or not`() = listOf(true, false).forEach { booked ->
        var lists = 0
        answer = { _, request ->
            when {
                request.path.endsWith(".ts") -> FakeHttpServer.Response(200, picture(request.path.substringAfterLast("/p").removeSuffix(".ts").toInt()))
                else -> when (++lists) {
                    1 -> playlist(41, 43)
                    2 -> playlist(41, 44, over = true)
                    3 -> FakeHttpServer.Response(503)
                    // The provider has started the channel again.
                    else -> playlist(1, 2)
                }
            }
        }
        record("${server.url}/live/7.m3u8", booked = booked)
        until("the channel is back") { file.length() == 6 * 600_000L }
        stop()
        assertThat(saved()).containsExactly(41, 42, 43, 44, 1, 2).inOrder()
        runBlocking { graph.recordingRepository.delete(id) }
        service!!.destroy()
    }

    private fun nasIsSetUp(): NfsConfig = NfsConfig(nas.host, "/volume1/video", "OpenTV", "").also(graph.settings::setNfs)

    @Test
    fun `a NAS that is switched off for a moment costs nothing`() {
        val nfs = nasIsSetUp()
        // Without a proper end, or it would be over with the first.
        answer = { n, _ -> if (n <= 12) FakeHttpServer.Response(200, picture(n), cutOff = true) else FakeHttpServer.Response(503) }
        record("${server.url}/live/7.ts", to = nfs.locator("Новости.ts"))
        until("some of it") { asked >= 4 }
        nas.switchOff()
        Thread.sleep(1_500)
        assertThat(row().status).isEqualTo(RecordingStatus.RECORDING)
        nas.switchOn()
        until("all of it") { asked > 12 }

        assertThat(stop().status).isEqualTo(RecordingStatus.COMPLETED)
        assertThat(saved(nas.file("OpenTV/Новости.ts")!!)).containsExactlyElementsIn(1..12).inOrder()
        assertThat(row().error).isNull()
    }

    /** Up to 0.15.8 it went on asking the provider for the channel until the end, and called it complete. */
    @Test
    fun `a NAS that is full ends the recording, which can still be played`() {
        val nfs = nasIsSetUp()
        answer = { n, _ ->
            if (n == 6) nas.full = true
            FakeHttpServer.Response(200, picture(n), cutOff = true)
        }
        record("${server.url}/live/7.ts", to = nfs.locator("x.ts"))
        val recording = finished()
        assertThat(recording.status).isEqualTo(RecordingStatus.COMPLETED)
        assertThat(recording.error).isEqualTo("The NAS is full.")
        assertThat(asked).isEqualTo(6)
        assertThat(saved(nas.file("OpenTV/x.ts")!!.copyOf(5 * 600_000))).containsAtLeast(1, 2, 3, 4).inOrder()

        runBlocking { graph.recordingRepository.delete(id) }
        asked = 100
        record("${server.url}/live/7.ts", to = nfs.locator("y.ts"))
        assertThat(finished().status).isEqualTo(RecordingStatus.FAILED)
        assertThat(row().error).isEqualTo("The NAS is full.")
    }

    @Test
    fun `a NAS that turns the device away is not a recording`() {
        val nfs = nasIsSetUp()
        nas.refuses = true
        record("${server.url}/live/7.ts", to = nfs.locator("x.ts"))
        assertThat(finished().status).isEqualTo(RecordingStatus.FAILED)
        assertThat(row().error).contains("turned this device away")
        assertThat(asked).isEqualTo(0)
    }

    /** Two televisions may record the same programme to the same folder, at the same minute. */
    @Test
    fun `another recording is never written over`() {
        val nfs = nasIsSetUp()
        nas.put("OpenTV/x.ts", ByteArray(5))
        nas.put("OpenTV/x (2).ts", ByteArray(6))
        file.parentFile!!.mkdirs()
        for (to in listOf(nfs.locator("x.ts"), File(app.cacheDir, "taken.ts").apply { writeBytes(ByteArray(5)) }.absolutePath)) {
            asked = 0
            answer = { n, _ -> if (n == 1) FakeHttpServer.Response(200, picture(7), cutOff = true) else FakeHttpServer.Response(503) }
            record("${server.url}/live/7.ts", to = to)
            until("the channel") { asked >= 2 }
            assertThat(stop().status).isEqualTo(RecordingStatus.COMPLETED)
            if (to.startsWith("nfs:")) {
                assertThat(row().filePath).isEqualTo(nfs.locator("x (3).ts"))
                assertThat(saved(nas.file("OpenTV/x (3).ts")!!)).containsExactly(7)
                assertThat(nas.file("OpenTV/x.ts")).hasLength(5)
            } else {
                val other = File(app.cacheDir, "taken (2).ts")
                assertThat(row().filePath).isEqualTo(other.absolutePath)
                assertThat(saved(other.readBytes())).containsExactly(7)
                assertThat(File(to).length()).isEqualTo(5)
                other.delete()
                File(to).delete()
            }
            runBlocking { graph.recordingRepository.delete(id) }
            service!!.destroy()
        }
    }

    /** Nobody is there to do something about a server that is down when it begins, or that goes down meanwhile. */
    @Test
    fun `it goes on at another of the provider's servers`() = runBlocking<Unit> {
        // Only the second server is there for the first two parts, and after that only the first.
        val parts = AtomicInteger()
        fun panel(request: FakeHttpServer.Request) = when {
            request.path.endsWith("/7.ts") && parts.get() < 4 -> FakeHttpServer.Response(200, picture(parts.incrementAndGet()))
            request.path.startsWith("/live/") -> FakeHttpServer.Response(503)
            else -> FakeHttpServer.Response(200, """{"user_info":{"auth":1}}""")
        }
        FakeHttpServer { request -> if (parts.get() < 2) panel(request) else FakeHttpServer.Response(502) }.use { second ->
            answer = { _, request -> if (parts.get() < 2) FakeHttpServer.Response(502) else panel(request) }
            val provider = graph.sourceRepository.save(
                Source(name = "Harbour", kind = SourceKind.XTREAM, url = "${server.url} ${second.url}", username = "ann", password = "x"),
            ).also { sources += it }
            record("${server.url}/live/ann/x/7.ts", sourceId = provider)
            until("all four parts") { file.length() == 4 * 600_000L }
            assertThat(stop().status).isEqualTo(RecordingStatus.COMPLETED)
        }
        assertThat(saved()).containsExactly(1, 2, 3, 4).inOrder()
    }

    @Test
    fun `a portal is asked for another link after every connection`() = runBlocking<Unit> {
        val portal = graph.database.sources().insert(
            Source(name = "Portal", kind = SourceKind.STALKER, url = "${server.url}/c", macAddress = "00:1A:79:00:00:01"),
        ).also { sources += it }
        val address = "stalker://$portal/7"
        graph.database.channels().upsertAll(
            listOf(
                Channel(
                    sourceId = portal, streamId = "7", name = "News", streamUrl = address, categoryId = null, logoUrl = null,
                    epgChannelId = null, number = null, cmd = "ffmpeg http://localhost/ch/7_",
                ),
            ),
        )
        var links = 0
        val opened = mutableListOf<String>()
        answer = { _, request ->
            when (request.query["action"]) {
                "handshake" -> FakeHttpServer.Response(200, """{"js":{"token":"t"}}""")
                "get_profile" -> FakeHttpServer.Response(200, """{"js":{"id":1}}""")
                "create_link" -> FakeHttpServer.Response(200, """{"js":{"cmd":"ffmpeg ${server.url}/play/live.php?play=${++links}"}}""")
                else -> synchronized(opened) {
                    opened += request.query.getValue("play")
                    if (opened.size <= 3) FakeHttpServer.Response(200, picture(opened.size)) else FakeHttpServer.Response(503)
                }
            }
        }
        record(address, sourceId = portal)
        until("three connections") { synchronized(opened) { opened.size >= 4 } }
        stop()
        assertThat(saved()).containsExactly(1, 2, 3).inOrder()
        // A link opened twice would have been refused.
        assertThat(opened).containsNoDuplicates()
    }
}
