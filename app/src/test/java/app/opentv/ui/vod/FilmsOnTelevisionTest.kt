/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import android.app.Application
import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import app.opentv.R
import app.opentv.cast.CastRequest
import app.opentv.cast.CastState
import app.opentv.cast.FakeDlnaTv
import app.opentv.core.ServiceLocator
import app.opentv.data.model.PlaybackPosition
import app.opentv.testing.ComposeScreen
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.testing.stopAndWait
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** On a phone: a film that is opened while a channel is on a television goes there, as another channel would (#132). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w411dp-h891dp-port")
class FilmsOnTelevisionTest {
    @get:Rule val screen = ComposeScreen()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val clip = javaClass.classLoader!!.getResourceAsStream("cast/sample.ts")!!.use { it.readBytes() }
    private val film = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(5_000)
    private val provider = FakeHttpServer { request ->
        val type = "Content-Type" to "video/x-matroska"
        when {
            request.path != "/film.mkv" -> Response(
                headers = mapOf("Content-Type" to "video/mp2t"),
                stream = { out ->
                    while (true) {
                        out.write(clip)
                        out.flush()
                        Thread.sleep(100)
                    }
                },
            )
            request.headers["range"] == null -> Response(200, film, mapOf(type, "Accept-Ranges" to "bytes"))
            else -> Response(206, film.copyOfRange(0, 1), mapOf(type, "Content-Range" to "bytes 0-0/${film.size}"))
        }
    }
    private val television = FakeDlnaTv()

    /** What is on the television, or on its way there. */
    private val onTelevision get() = when (val state = graph.castManager.state.value) {
        is CastState.Connecting -> state.title
        is CastState.Casting -> state.title
        else -> null
    }
    private val filmPlaysThere get() = onTelevision == "A film" && graph.castManager.state.value is CastState.Casting

    /** Whoever plays on the phone asks for its sound. */
    private val playsHere get() = shadowOf(context.getSystemService(AudioManager::class.java)).lastAudioFocusRequest != null

    @Before
    fun setUp() {
        ServiceLocator.resetForTests()
        castChannel("${provider.url}/news")
        assertThat(onTelevision).isEqualTo("News")
    }

    @After
    fun tearDown() {
        graph.castManager.stopAndWait()
        screen.show {}
        television.close()
        provider.close()
        ServiceLocator.resetForTests()
    }

    private fun castChannel(address: String) =
        graph.castManager.cast(television.device, CastRequest(address, "News", "test", live = true))

    private fun openFilm(address: String = "${provider.url}/film.mkv") = screen.show {
        VodPlayerScreen(
            mediaKey = "vod:1:1", streamUrl = address, title = "A film", userAgent = "test",
            onPlayNext = { _, _, _ -> }, onBack = {},
        )
    }

    private fun leftAt(seconds: Int) = runBlocking {
        graph.playbackPositions.upsert(
            PlaybackPosition(
                profileId = graph.settings.activeProfileId.value, mediaKey = "vod:1:1",
                positionMillis = seconds * 1_000L, durationMillis = 5_400_000L, updatedAtMillis = System.currentTimeMillis(),
            ),
        )
    }

    /** Leaves the television the time it takes: it is asked once a second how things stand, by the real clock. */
    private fun until(what: String, met: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!met()) {
            if (System.currentTimeMillis() > end) {
                throw AssertionError("Never: $what. ${graph.castManager.state.value}, ${television.names()}, ${screen.texts()}")
            }
            screen.settle()
            Thread.sleep(50)
        }
    }

    private fun says(what: Int) = context.getString(what) in screen.texts()
    private fun asksWhereToBegin() = says(R.string.vod_resume)

    @Test
    fun `a film takes the channel's place on the television`() {
        openFilm()
        until("the film there") { filmPlaysThere }
        assertThat(screen.texts()).contains("Playing on Living Room TV")
        assertThat(television.names()).doesNotContain("Seek")
        assertThat(playsHere).isFalse()
    }

    @Test
    fun `one watched in part asks first where to begin, and the channel stays on meanwhile`() {
        leftAt(seconds = 600)
        openFilm()
        until("the question") { asksWhereToBegin() }
        assertThat(onTelevision).isEqualTo("News")
        screen.press(context.getString(R.string.vod_resume))
        assertThat(onTelevision).isEqualTo("A film")
        until("its place in it") { "Seek" in television.names() }
        assertThat(television.last("Seek")["Target"]).isEqualTo("00:10:00")
        assertThat(playsHere).isFalse()
    }

    @Test
    fun `starting it over starts it over there too`() {
        leftAt(seconds = 600)
        openFilm()
        until("the question") { asksWhereToBegin() }
        screen.press(context.getString(R.string.vod_start_over))
        until("the film there") { filmPlaysThere }
        assertThat(television.names()).doesNotContain("Seek")
        assertThat(playsHere).isFalse()
    }

    @Test
    fun `opened again while it is on there it goes on undisturbed`() {
        openFilm()
        until("the film there") { filmPlaysThere }
        val given = television.names().count { it == "SetAVTransportURI" }
        screen.show {}
        // Far enough for a question, if it asked one.
        leftAt(seconds = 600)
        openFilm()
        until("what is on the television") { "Playing on Living Room TV" in screen.texts() }
        assertThat(asksWhereToBegin()).isFalse()
        assertThat(television.names().count { it == "SetAVTransportURI" }).isEqualTo(given)
        assertThat(playsHere).isFalse()
    }

    @Test
    fun `what went wrong with a channel there is not shown in front of a film here`() {
        // What is protected can't be cast, which is known at once.
        castChannel("${provider.url}/news|opentv-license-type=clearkey")
        until("the refusal") { graph.castManager.state.value is CastState.Failed }
        openFilm()
        until("the film here") { playsHere }
        assertThat(says(R.string.cast_watch_here)).isFalse()
    }

    @Test
    fun `what a television can't be given plays here, with nothing in front of it`() {
        openFilm(address = "file:///recordings/none.ts")
        screen.settle()
        assertThat(onTelevision).isEqualTo("News")
        assertThat(screen.texts().none { "Living Room TV" in it }).isTrue()
    }
}
