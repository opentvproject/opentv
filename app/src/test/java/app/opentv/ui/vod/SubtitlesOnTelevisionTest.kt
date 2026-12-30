/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import android.app.Application
import android.content.Context
import android.view.KeyEvent.KEYCODE_BACK
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.test.core.app.ApplicationProvider
import app.opentv.R
import app.opentv.cast.CastPlayerState
import app.opentv.cast.CastRequest
import app.opentv.cast.CastState
import app.opentv.cast.FakeDlnaTv
import app.opentv.core.ServiceLocator
import app.opentv.testing.ComposeScreen
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.testing.stopAndWait
import app.opentv.trakt.forgetOtherTests
import app.opentv.ui.cast.CastOverlay
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import java.net.URL
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a phone has to offer while its film is on a television: back and forward, and subtitles (#132). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w411dp-h891dp-port")
class SubtitlesOnTelevisionTest {
    @get:Rule val screen = ComposeScreen()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val film = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(5_000)
    private val provider = FakeHttpServer { request ->
        val type = "Content-Type" to "video/x-matroska"
        if (request.headers["range"] == null) Response(200, film, mapOf(type, "Accept-Ranges" to "bytes"))
        else Response(206, film.copyOfRange(0, 1), mapOf(type, "Content-Range" to "bytes 0-0/${film.size}"))
    }
    private val television = FakeDlnaTv().apply { length = 5_400.0 }
    private val key = "movie:1:1"

    private val casting get() = graph.castManager.state.value as? CastState.Casting

    @Before
    fun setUp() {
        ServiceLocator.resetForTests()
        forgetOtherTests()
        // The film that is opened next goes to where something is on already.
        graph.castManager.cast(television.device, CastRequest("${provider.url}/other.mkv", "Before", "test", live = false))
    }

    @After
    fun tearDown() {
        graph.castManager.stopAndWait()
        screen.show {}
        television.close()
        provider.close()
        runBlocking { graph.subtitles.kept(key).forEach { it.file.delete() } }
        forgetOtherTests()
        ServiceLocator.resetForTests()
    }

    private fun openFilm() {
        screen.show {
            VodPlayerScreen(
                mediaKey = key, streamUrl = "${provider.url}/film.mkv", title = "A film", userAgent = "test",
                onPlayNext = { _, _, _ -> }, onBack = {},
            )
        }
        until("the film there") { casting?.title == "A film" && casting?.status?.playerState == CastPlayerState.PLAYING && casting?.status?.durationSeconds == 5_400.0 }
    }

    /** A file from an earlier evening, which was [on] at the end of it. */
    private fun keep(name: String, words: String, on: Boolean) = runBlocking {
        graph.subtitles.keep(key, "1\n00:00:10,000 --> 00:00:15,000\n$words\n\n".toByteArray(), "srt", "application/x-subrip", name)
        if (!on) graph.subtitles.show(key, null)
    }
    private fun keptOn() = runBlocking { graph.subtitles.kept(key).filter { it.shown }.map { it.label } }

    private fun until(what: String, met: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!met()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Never: $what. ${graph.castManager.state.value}, ${television.names()}, ${screen.texts()}")
            screen.settle()
            Thread.sleep(50)
        }
    }

    private fun word(what: Int, vararg with: Any) = context.getString(what, *with)
    private fun says(what: Int) = word(what) in screen.texts()

    /** What the television was told to play last, and the subtitles it found with it, if any. */
    private fun subtitles(): String? = Regex("""http[^<"]*\.srt""").find(television.last("SetAVTransportURI").getValue("CurrentURIMetaData"))?.value?.let { URL(it).readText() }

    @Test
    fun `forward and back, and presses add up to one jump`() {
        openFilm()
        val given = television.names().count { it == "SetAVTransportURI" }
        repeat(3) { screen.press(word(R.string.player_forward)) }
        // The clock on the phone is ahead of the television's.
        assertThat(screen.texts().any { it == "0:45" || it == "0:46" || it == "0:47" }).isTrue()
        until("the jump") { "Seek" in television.names() }
        screen.press(word(R.string.player_rewind))
        until("the way back") { television.names().count { it == "Seek" } == 2 }
        val (there, back) = television.orders.filter { it.first == "Seek" }.map { (_, with) -> with.getValue("Target").split(":").map(String::toInt).let { (h, m, s) -> h * 3_600 + m * 60 + s } }
        assertThat(there).isIn(Range.closed(45, 50))
        assertThat(back - there).isIn(Range.closed(-15, -8))
        assertThat(television.names().count { it == "SetAVTransportURI" }).isEqualTo(given)
    }

    @Test
    fun `subtitles are picked here, seen there, and on the next time`() {
        keep("Harbour English", "Cast off!", on = false)
        openFilm()
        assertThat(subtitles()).isNull()
        screen.press(word(R.string.player_subtitles))
        assertThat(screen.ticked(word(R.string.player_subtitles_off))).isTrue()
        assertThat(says(R.string.player_add_external_subtitle)).isTrue()
        screen.press("Harbour English")
        // Whoever picks one wants to look at the television.
        assertThat(says(R.string.player_subtitles_off)).isFalse()
        until("the film with subtitles") { subtitles()?.contains("Cast off!") == true }
        until("the film to go on") { casting?.status?.playerState == CastPlayerState.PLAYING }
        until("that it is remembered") { keptOn() == listOf("Harbour English") }
        screen.press(word(R.string.player_subtitles))
        assertThat(screen.ticked("Harbour English")).isTrue()
        assertThat(screen.ticked(word(R.string.player_subtitles_off))).isFalse()
        screen.press(word(R.string.player_subtitles_off))
        until("the film without") { subtitles() == null }
        until("that this is remembered too") { keptOn().isEmpty() }
    }

    @Test
    fun `those that were on the last time are on there from the start`() {
        keep("Harbour English", "Cast off!", on = true)
        openFilm()
        assertThat(subtitles()).contains("Cast off!")
    }

    @Test
    fun `they can be moved in time, but how they look is up to such a television`() {
        keep("Harbour English", "Cast off!", on = true)
        openFilm()
        screen.press(word(R.string.player_subtitles))
        screen.press(word(R.string.tune_subtitles_title))
        assertThat(says(R.string.tune_subtitle_size)).isFalse()
        repeat(4) { screen.press(word(R.string.tune_subtitle_timing)) }
        until("them a second later") { subtitles()?.contains("00:00:11,000 --> 00:00:16,000") == true }
    }

    @Test
    fun `Back closes the list, and the film stays on`() {
        openFilm()
        screen.press(word(R.string.player_subtitles))
        assertThat(says(R.string.player_subtitles_off)).isTrue()
        screen.key(KEYCODE_BACK)
        assertThat(says(R.string.player_subtitles_off)).isFalse()
        assertThat(casting?.title).isEqualTo("A film")
        assertThat(says(R.string.cast_stop)).isTrue()
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land")
    fun `everything is in sight on a small phone held sideways`() {
        openFilm()
        val height = screen.activity.window.decorView.height
        for (what in listOf(R.string.player_rewind, R.string.player_forward)) {
            assertThat(screen.boundsOf(word(what)).bottom).isAtMost(height.toFloat())
        }
        assertThat(screen.bounds(word(R.string.cast_stop)).bottom).isAtMost(height.toFloat())
        // All in one row.
        assertThat(screen.bounds(word(R.string.player_subtitles)).center.y).isWithin(8f).of(screen.boundsOf(word(R.string.player_rewind)).center.y)
    }

    @Test
    fun `a channel has none of it`() {
        graph.castManager.stopAndWait()
        graph.castManager.cast(television.device, CastRequest("${provider.url}/news.mkv", "News", "test", live = true))
        screen.show {
            val state by graph.castManager.state.collectAsState()
            CastOverlay(state)
        }
        until("the channel there") { casting?.title == "News" && says(R.string.cast_stop) }
        assertThat(screen.hasButton(word(R.string.player_forward))).isFalse()
        assertThat(says(R.string.player_subtitles)).isFalse()
    }
}
