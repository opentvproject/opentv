/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
import android.view.KeyEvent.KEYCODE_MEDIA_PLAY
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Download
import app.opentv.data.model.DownloadStatus
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.radio.FakeStation
import app.opentv.testing.AppDriver
import app.opentv.testing.FakeHttpServer
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** An evening with a show, in the real app on a television: nobody touches the remote, and it goes on. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-hdpi-keyshidden-dpad")
class GoingOnTest {
    private val graph get() = ServiceLocator.get(ApplicationProvider.getApplicationContext<Context>())
    private val modeAsBefore = graph.settings.appMode.value
    private var driver: AppDriver? = null
    private val app get() = driver!!

    /** The episodes as the provider lists them: season, number and name. No number, and it says nothing of one. */
    private var episodes: List<Triple<Int, Int?, String>> =
        listOf(Triple(1, 1, "Fog"), Triple(1, 2, "Slack Water"), Triple(2, 1, "Landfall"))

    private val provider = FakeHttpServer { request ->
        when {
            request.query["action"] == "get_series_info" -> FakeHttpServer.Response(200, listing())
            request.path.endsWith("player_api.php") -> FakeHttpServer.Response(200, "[]")
            request.path.startsWith("/series/") -> film(request)
            else -> FakeHttpServer.Response(404)
        }
    }

    private fun listing() = episodes.withIndex().groupBy { it.value.first }.entries.joinToString(",", """{"episodes":{""", "}}") { (season, list) ->
        list.joinToString(",", "\"$season\":[", "]") { (at, episode) ->
            val number = episode.second?.let { """"episode_num":$it,""" }.orEmpty()
            """{"id":"${at + 1}",$number"season":$season,"title":"${episode.third}","container_extension":"mkv"}"""
        }
    }

    /** The number of the one whose file has less in it than the provider says. */
    private var incomplete: Int? = null

    /** The number of the one that takes as long to come as to play, unless it is wanted from further on. */
    private var slow: Int? = null

    private val FakeHttpServer.Request.film get() = path.substringAfterLast('/').substringBefore('.').toInt()
    private val FakeHttpServer.Request.from get() = headers["range"]?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0

    /** What is in the file of each of them. */
    private var file = SILENCE

    /** Some seconds of silence, from where they are wanted. */
    private fun film(request: FakeHttpServer.Request): FakeHttpServer.Response {
        val from = request.from
        val head = buildMap {
            put("Content-Type", "audio/mpeg")
            put("Accept-Ranges", "bytes")
            put("Content-Length", "${file.size - from}")
            if (from > 0) put("Content-Range", "bytes $from-${file.size - 1}/${file.size}")
        }
        val end = if (request.film == incomplete) file.size * 9 / 10 else file.size
        return FakeHttpServer.Response(if (from == 0) 200 else 206, headers = head) {
            if (from == 0 && request.film == slow) {
                for (at in 0 until end step FRAME) {
                    it.write(file, at, minOf(FRAME, end - at))
                    Thread.sleep(FRAME_MILLIS)
                }
            } else if (from < end) it.write(file, from, end - from)
        }
    }

    /** Which episodes the provider was asked for, by name, each once however often its file was opened. */
    private fun played() = provider.requests.filter { it.path.startsWith("/series/") }
        .map { episodes[it.film - 1].third }
        .fold(emptyList<String>()) { list, name -> if (list.lastOrNull() == name) list else list + name }

    @Before
    fun setUp() = runBlocking<Unit> {
        ServiceLocator.resetForTests()
        FakeStation.addDecoder()
        val database = graph.database
        database.sources().insert(
            Source(id = 1, name = "Quay", kind = SourceKind.XTREAM, url = provider.url, username = "u", password = "p"),
        )
        database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
        database.channels().upsertAll(
            listOf(
                Channel(
                    id = 1, sourceId = 1, streamId = "1", name = "News One", categoryId = "b", logoUrl = null, epgChannelId = null,
                    number = 1, streamUrl = "http://127.0.0.1:9/1", sortIndex = 1,
                ),
            ),
        )
        database.series().upsertAll(
            listOf(
                Series(
                    id = 5, sourceId = 1, seriesId = "7", name = "Tidewater", categoryId = "1", posterUrl = null, rating = null, year = 2020,
                    plot = "A ferry crew.", genre = "Drama", addedMillis = 1_000,
                ),
            ),
        )
        graph.settings.setAppMode(AppSettings.AppMode.TV)
    }

    @After
    fun tearDown() = runBlocking<Unit> {
        driver?.close()
        graph.settings.setAppMode(modeAsBefore)
        provider.close()
        withContext(Dispatchers.IO) { graph.database.clearAllTables() }
        ServiceLocator.resetForTests()
    }

    private fun shows(what: String) = app.words.any { what in it }

    /** Goes to the page with the shows, with the remote. It stays on the menu. */
    private fun openShows() {
        driver = AppDriver(remote = true)
        app.waitFor("the Shows tab") { "Shows" in app.words }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Shows", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the show") { shows("Tidewater") }
    }

    /**
     * A page forgets which card was opened in its first second and a half, by the clock on the wall. After
     * that, Back leads to the card again.
     */
    private fun lookAround() {
        Thread.sleep(2_000)
        app.settle()
    }

    /** Opens the show's page with the remote. */
    private fun openShow(atOnce: Boolean = true) {
        openShows()
        if (!atOnce) lookAround()
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("Tidewater", KEYCODE_DPAD_RIGHT)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the episodes") { "S1E" in app.focused }
    }

    private fun position(name: String) = runBlocking {
        val episode = graph.database.episodes().all().single { it.title == name }
        graph.playbackPositions.get(1, "ep:${episode.id}")
    }

    @Test
    fun `the guide and the shows tab leave the shared details model until a title opens`() {
        openShows()
        assertThat(app.titleDetailsOpened).isFalse()
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("Tidewater", KEYCODE_DPAD_RIGHT)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the episodes") { "S1E" in app.focused }
        assertThat(app.titleDetailsOpened).isTrue()
    }

    @Test
    fun `one episode follows the other, into the next season, and the last is the end`() {
        openShow()
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the last one to end") { position("Landfall")?.isFinished == true }
        assertThat(played()).containsExactly("Fog", "Slack Water", "Landfall").inOrder()
        assertThat(position("Fog")!!.isFinished).isTrue()
        assertThat(position("Slack Water")!!.isFinished).isTrue()
    }

    @Test
    fun `one that was begun before goes on from there, when nobody says otherwise`() {
        // Or all of it may have come before the player asks for the rest.
        slow = 2
        openShow()
        begun("Slack Water")
        app.reach("Fog", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the question") { shows("You stopped at 0:16") && "Resume" in app.focused }
        app.waitFor("the end of it") { position("Slack Water")!!.isFinished }
        assertThat(provider.requests.last { it.path.endsWith("/2.mkv") }.from).isAtLeast(15 * BYTES_PER_SECOND)
        app.waitFor("the one after it") { played().lastOrNull() == "Landfall" }
    }

    @Test
    fun `somebody who is there is asked, and has all the time they want`() {
        openShow()
        begun("Slack Water")
        app.reach("Fog", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the question") { shows("Playing automatically in") && "Resume" in app.focused }
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).contains("Start from beginning")
        assertThat(shows("Playing automatically in")).isFalse()
        app.settle(TWICE_THE_TIME)
        assertThat(played()).containsExactly("Fog")
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("it to start") { played().lastOrNull() == "Slack Water" }
    }

    @Test
    fun `an episode that somebody opens themselves waits for the answer`() {
        openShow()
        begun("Fog")
        app.waitFor("the button to say so") { "Resume · S1E1" in app.focused }
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the question") { shows("You stopped at 0:16") }
        app.settle(TWICE_THE_TIME)
        assertThat(shows("You stopped at 0:16")).isTrue()
        assertThat(shows("Playing automatically in")).isFalse()
        assertThat(played()).isEmpty()
    }

    @Test
    fun `nothing starts by itself while the app is out of sight`() {
        openShow()
        begun("Slack Water")
        app.reach("Fog", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the question") { shows("You stopped at 0:16") && shows("Playing automatically in") }
        app.leave()
        app.settle(TWICE_THE_TIME)
        assertThat(played()).containsExactly("Fog")
        app.comeBack()
        app.waitFor("it to go on") { played().lastOrNull() == "Slack Water" }
    }

    /** Played on unseen, it would be over by then and the next one on. A television may have the layout for phones, too. */
    @Test
    fun `on a television an episode stops when nobody can see it, and goes on when somebody can`() {
        shadowOf(ApplicationProvider.getApplicationContext<Context>().packageManager).setSystemFeature("android.software.leanback", true)
        openShow()
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("it to start") { played().isNotEmpty() }
        graph.settings.setAppMode(AppSettings.AppMode.PHONE)
        app.settle()
        app.leave()
        app.settle(LONGER_THAN_ONE)
        assertThat(played()).containsExactly("Fog")
        app.comeBack()
        app.waitFor("the next one") { played().lastOrNull() == "Slack Water" }
    }

    @Test
    fun `what has been watched says so, on the page of the show`() {
        openShow()
        assertThat(watched()).isEmpty()
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the second") { played().size == 2 }
        app.press(KEYCODE_BACK)
        app.waitFor("the page") { shows("Season 1") }
        app.reach("Slack Water", KEYCODE_DPAD_DOWN)
        app.waitFor("the mark") { watched().isNotEmpty() }
        assertThat(watched()).containsExactly("S1E1 | Fog | Watched")
        assertThat(app.words).contains("1/2")

        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).isEqualTo("Mark as watched")
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the tick") { app.focused == "Mark as not watched" }
        assertThat(watched()).containsExactly("S1E1 | Fog | Watched", "S1E2 | Slack Water | Watched").inOrder()
        // The season has the word now, and no number.
        assertThat(app.words).contains("Watched")
        assertThat(app.words).doesNotContain("2/2")
    }

    @Test
    fun `the show stays at hand with the episode that comes next, until there is none`() {
        openShow(atOnce = false)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the second") { played().lastOrNull() == "Slack Water" }
        app.press(KEYCODE_BACK)
        app.waitFor("the page") { shows("Season 1") }
        app.press(KEYCODE_BACK)
        app.waitFor("the row") { cards() == listOf("Tidewater | S1E2 · Slack Water") }
        assertThat(app.focused).isEqualTo("Tidewater | 2020")
        app.reach("Tidewater | S1E2 · Slack Water", KEYCODE_DPAD_UP)

        // It has hardly been seen, so nobody is asked where to start.
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the last one to end") { position("Landfall")?.isFinished == true }
        assertThat(played()).containsExactly("Fog", "Slack Water", "Landfall").inOrder()
        app.press(KEYCODE_BACK)
        app.waitFor("the row to go") { "Tidewater" in app.words.joinToString() && !shows("Continue watching") }
    }

    @Test
    fun `the highlight goes along with a card that comes to the front`() {
        file = silence(60)
        val now = System.currentTimeMillis()
        runBlocking {
            graph.catalogRepository.ensureEpisodes(graph.database.sources().byId(1)!!, "7")
            graph.database.series().upsertAll(listOf(graph.database.series().byProviderId(1, "7")!!.copy(id = 6, seriesId = "8", name = "Ebb")))
            val stored = graph.database.episodes()
            stored.upsertAll(listOf(stored.all().first().copy(id = 900, seriesId = "8", episodeId = "900", title = "Low Water")))
            val fog = stored.all().single { it.title == "Fog" }
            graph.playbackPositions.upsert(PlaybackPosition(1, "ep:${fog.id}", 20_000, 20_000, now - 60_000))
            graph.playbackPositions.upsert(PlaybackPosition(1, "ep:900", 10_000, 20_000, now - 30_000))
        }
        openShows()
        app.waitFor("the posters") { shows("Ebb | 2020") }
        repeat(9) {
            if ("Tidewater | S1E2" !in app.focused) app.press(if ("| 2020" in app.focused) KEYCODE_DPAD_UP else KEYCODE_DPAD_RIGHT)
        }
        assertThat(app.focused).isEqualTo("Tidewater | S1E2 · Slack Water")
        assertThat(cards()).containsExactly("Ebb | S1E1 · Low Water", "Tidewater | S1E2 · Slack Water").inOrder()

        lookAround()
        // One is enough for tonight.
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the next to be offered") { shows("Playing automatically in") }
        app.tap("Dismiss")
        app.waitFor("the end of it") { position("Slack Water")?.isFinished == true }
        // By then the page has stopped following what is watched. It begins with how the row was.
        app.settle(6_000)
        app.press(KEYCODE_BACK)
        app.waitFor("the row to have its new order") { cards().firstOrNull().orEmpty().startsWith("Tidewater") }
        app.settle(1_000)
        assertThat(cards()).containsExactly("Tidewater | S2E1 · Landfall", "Ebb | S1E1 · Low Water").inOrder()
        assertThat(app.focused).isEqualTo("Tidewater | S2E1 · Landfall")
    }

    @Test
    fun `episodes that come without numbers are gone through one by one`() {
        episodes = episodes.map { it.copy(second = null) }
        openShow()
        assertThat(app.focused).contains("S1E1")
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the third") { played().size == 3 }
        assertThat(played()).containsExactly("Fog", "Slack Water", "Landfall").inOrder()
    }

    @Test
    fun `an episode that came out since the page was opened is found`() {
        val all = episodes
        episodes = all.take(1)
        openShow()
        episodes = all
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the new one") { played().lastOrNull() == "Slack Water" }
    }

    @Test
    fun `episodes that an earlier version stored without numbers are put in order as well`() {
        openShow()
        runBlocking {
            val stored = graph.database.episodes()
            stored.upsertAll(stored.all().map { it.copy(episodeNumber = 0) })
        }
        app.settle()
        app.reach("Fog", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the second") { played().size == 2 }
        assertThat(played().last()).isEqualTo("Slack Water")
    }

    @Test
    fun `one that breaks off in its last minute is followed by the next all the same`() {
        incomplete = 1
        openShow()
        app.press(KEYCODE_DPAD_CENTER)
        val began = SystemClock.uptimeMillis()
        app.waitFor("the second") { played().lastOrNull() == "Slack Water" }
        assertThat(position("Fog")!!.isFinished).isTrue()
        // It is given some time to get further, but not try after try for minutes.
        assertThat(SystemClock.uptimeMillis() - began).isIn(Range.closed(30_000L, 90_000L))
    }

    @Test
    fun `one that is paused in its last minute stays`() {
        incomplete = 1
        openShow()
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("it to play") { "0:20" in app.words }
        app.press(KEYCODE_MEDIA_PAUSE)
        app.settle(TWICE_THE_TIME * 3)
        assertThat(played()).containsExactly("Fog")
        app.press(KEYCODE_MEDIA_PLAY)
        // The time it stood there doesn't count.
        app.settle(5_000)
        assertThat(played()).containsExactly("Fog")
        app.waitFor("the second") { played().lastOrNull() == "Slack Water" }
    }

    @Test
    fun `the last of the specials isn't followed by the first episode`() {
        episodes = listOf(Triple(0, 1, "Making of"), Triple(0, 2, "Outtakes"), Triple(1, 1, "Fog"))
        openShow()
        app.reach("Making of", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the second special to end") { position("Outtakes")?.isFinished == true }
        app.settle(5_000)
        assertThat(played()).containsExactly("Making of", "Outtakes").inOrder()
    }

    @Test
    fun `out of the Library it goes on with the next copy there`() {
        val folder = Files.createTempDirectory("copies").toFile()
        runBlocking {
            graph.catalogRepository.ensureEpisodes(graph.database.sources().byId(1)!!, "7")
            for (episode in graph.database.episodes().all().filter { it.season == 1 }) {
                val file = File(folder, "${episode.title}.mp3").apply { writeBytes(SILENCE) }
                graph.downloadRepository.insert(
                    Download(
                        sourceId = 1, mediaKey = "ep:${episode.id}", title = episode.numberedTitle, posterUrl = null, streamUrl = episode.streamUrl,
                        userAgent = "test", filePath = file.path, status = DownloadStatus.COMPLETED, createdAtMillis = 1,
                        seriesTitle = "Tidewater", season = 1, episodeNumber = episode.episodeNumber,
                    ),
                )
            }
        }
        driver = AppDriver(remote = true)
        app.waitFor("the Library tab") { "Library" in app.words }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Library", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("TV Shows", KEYCODE_DPAD_RIGHT)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the copies") { shows("S1E1 · Fog") && shows("S1E2 · Slack Water") }
        app.reach("Play", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the first one to end") { position("Fog")?.isFinished == true }
        app.waitFor("the second one to end") { position("Slack Water")?.isFinished == true }
        // Of the one after that there is no copy.
        app.waitFor("the third") { played().isNotEmpty() }
        assertThat(played()).containsExactly("Landfall")
        app.press(KEYCODE_BACK)
        app.tap("TV Shows")
        app.waitFor("the Library to say so") { app.words.count { it == "Watched" } == 2 }
        folder.deleteRecursively()
    }

    /** What there is to carry on with, on the page with the shows. */
    private fun cards() = app.words.filter { " | S1E" in it || " | S2E" in it }

    /** The episodes on the page that are said to have been watched. */
    private fun watched() = app.words.filter { it.startsWith("S") && "| Watched" in it }

    /** Leaves [name] a little before its end, some time ago. */
    private fun begun(name: String) = runBlocking {
        val episode = graph.database.episodes().all().single { it.title == name }
        graph.playbackPositions.upsert(PlaybackPosition(1, "ep:${episode.id}", 16_000, SECONDS * 1_000L, 1_000))
        app.settle()
    }

    private companion object {
        const val SECONDS = 20

        /** Twice as long as the question waits for an answer. */
        const val TWICE_THE_TIME = 20_000L

        /** Than an episode. */
        const val LONGER_THAN_ONE = (SECONDS + 10) * 1_000L

        /** MPEG 1 layer III, 128 kbit/s, 48 kHz, as in [FakeStation]: a frame has 384 bytes and lasts 24 ms. */
        const val FRAME = 384
        const val FRAME_MILLIS = 24L
        const val BYTES_PER_SECOND = 16_000
        val SILENCE = silence(SECONDS)

        fun silence(seconds: Int) = ByteArray(seconds * BYTES_PER_SECOND).also { all ->
            for (at in all.indices step FRAME) if (at + 4 <= all.size) byteArrayOf(-1, 0xFB.toByte(), 0x94.toByte(), 0).copyInto(all, at)
        }
    }
}
