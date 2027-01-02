/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.media.AudioManager.AUDIOFOCUS_GAIN
import android.media.AudioManager.AUDIOFOCUS_LOSS
import android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
import android.os.SystemClock
import android.view.KeyEvent
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_MENU
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.multiview.MultiviewLayout
import app.opentv.multiview.MultiviewState
import app.opentv.multiview.MultiviewStore
import app.opentv.radio.FakeStation
import app.opentv.testing.ComposeScreen
import app.opentv.ui.multiview.MultiviewScreen
import app.opentv.ui.vod.VodPlayerScreen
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

/** As [SharedSoundTest], for the screens with players of their own: films, and Multiview. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w891dp-h411dp-land")
class SharedSoundInFilmsTest {
    @get:Rule val screen = ComposeScreen()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val android = shadowOf(context.getSystemService(AudioManager::class.java))
    private val graph get() = ServiceLocator.get(context)
    private val server = FakeStation()

    @Before
    fun setUp() {
        ServiceLocator.resetForTests()
        FakeStation.addDecoder()
    }

    @After
    fun tearDown() {
        screen.show {}
        server.close()
        MultiviewStore.get(context).saveLast(MultiviewState.EMPTY)
        ServiceLocator.resetForTests()
    }

    private fun androidSays(change: Int) {
        android.lastAudioFocusRequest.listener.onAudioFocusChange(change)
        screen.settle()
    }

    private fun openFilm() {
        screen.show {
            VodPlayerScreen(
                mediaKey = "vod:1:1", streamUrl = "${server.url}/film", title = "A film", userAgent = "test",
                onPlayNext = { _, _, _ -> }, onBack = {},
            )
        }
        screen.until("the film") { android.lastAudioFocusRequest != null && screen.hasButton("Pause") }
    }

    @Test
    fun `a film pauses for a call and goes on after it`() {
        openFilm()
        androidSays(AUDIOFOCUS_LOSS_TRANSIENT)
        assertThat(screen.hasButton("Play")).isTrue()
        androidSays(AUDIOFOCUS_GAIN)
        assertThat(screen.hasButton("Pause")).isTrue()
        assertThat(android.lastAbandonedAudioFocusRequest).isNull()
    }

    @Test
    fun `a film pauses when another app starts to play, and gives the sound back when it closes`() {
        openFilm()
        val asked = android.lastAudioFocusRequest
        androidSays(AUDIOFOCUS_LOSS)
        assertThat(screen.hasButton("Play")).isTrue()
        androidSays(AUDIOFOCUS_GAIN)
        assertThat(screen.hasButton("Play")).isTrue()

        screen.press("Play")
        assertThat(android.lastAudioFocusRequest).isNotSameInstanceAs(asked)
        screen.show {}
        assertThat(android.lastAbandonedAudioFocusRequest).isNotNull()
    }

    @Test
    fun `in Multiview the sound moves from tile to tile without being let go of`() {
        checkMultiviewSound(MultiviewLayout.SIDE_BY_SIDE)
    }

    @Test
    fun `switching sound between main picture and inset keeps both streams open`() {
        checkMultiviewSound(MultiviewLayout.PIP_LARGE)
    }

    private fun checkMultiviewSound(layout: MultiviewLayout) {
        runBlocking {
            graph.database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = server.url))
            graph.database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
            graph.database.channels().upsertAll(
                listOf(1L, 2L).map { id ->
                    Channel(
                        id = id, sourceId = 1, streamId = "$id", name = "Channel $id", categoryId = "b", logoUrl = null,
                        epgChannelId = null, number = id.toInt(), streamUrl = "${server.url}/$id", sortIndex = id.toInt(),
                    )
                },
            )
        }
        MultiviewStore.get(context).saveLast(MultiviewState(listOf(1, 2), layout, focused = 0))
        screen.show { MultiviewScreen(onOpenChannel = {}, onBack = {}) }
        screen.until("both channels") { server.open.get() == 2 && android.lastAudioFocusRequest != null }
        val asked = android.lastAudioFocusRequest

        if (layout == MultiviewLayout.PIP_LARGE) {
            val store = MultiviewStore.get(context)
            screen.key(KEYCODE_DPAD_RIGHT)
            screen.key(KEYCODE_MENU)
            screen.key(KEYCODE_MENU)
            val original = store.last()
            fun holdOK() {
                val start = SystemClock.uptimeMillis()
                val window = screen.activity.window.decorView
                window.dispatchKeyEvent(KeyEvent(start, start, KeyEvent.ACTION_DOWN, KEYCODE_DPAD_CENTER, 0))
                window.dispatchKeyEvent(KeyEvent(start, start + 600, KeyEvent.ACTION_DOWN, KEYCODE_DPAD_CENTER, 1))
                window.dispatchKeyEvent(KeyEvent(start, start + 650, KeyEvent.ACTION_UP, KEYCODE_DPAD_CENTER, 0))
                screen.settle()
            }
            screen.key(KEYCODE_DPAD_LEFT)
            screen.key(KEYCODE_BACK)
            assertThat(store.last()).isEqualTo(original)
            screen.key(KEYCODE_MENU)
            screen.key(KEYCODE_DPAD_LEFT)
            screen.key(KEYCODE_DPAD_CENTER)
            assertThat(store.last().position).isNotNull()
            assertThat(store.last().focused).isEqualTo(1)
            assertThat(server.open.get()).isEqualTo(2)
            holdOK()
            assertThat(store.last().channelIds).containsExactly(2L, 1L).inOrder()
            assertThat(store.last().focused).isEqualTo(0)
            assertThat(store.last().layout).isEqualTo(MultiviewLayout.PIP_LARGE)
            assertThat(server.open.get()).isEqualTo(2)
        }

        screen.key(KEYCODE_DPAD_RIGHT)
        assertThat(android.lastAudioFocusRequest).isSameInstanceAs(asked)
        assertThat(android.lastAbandonedAudioFocusRequest).isNull()

        // It has no pause button, so the pictures go on, and moving on asks for the sound again.
        androidSays(AUDIOFOCUS_LOSS)
        assertThat(server.open.get()).isEqualTo(2)
        screen.key(KEYCODE_DPAD_LEFT)
        assertThat(android.lastAudioFocusRequest).isNotSameInstanceAs(asked)

        // Pinning keeps sound with the original channel while the cursor visits the other one.
        val regained = android.lastAudioFocusRequest
        screen.key(KEYCODE_DPAD_CENTER)
        screen.press("Pin sound to this channel")
        val first = screen.boundsOf("Sound pinned").center.x
        screen.key(KEYCODE_DPAD_RIGHT)
        assertThat(screen.boundsOf("Sound pinned").center.x).isEqualTo(first)
        assertThat(android.lastAudioFocusRequest).isSameInstanceAs(regained)
        screen.key(KEYCODE_DPAD_CENTER)
        screen.press("Let sound follow focus")
        screen.key(KEYCODE_DPAD_CENTER)
        screen.press("Pin sound to this channel")
        assertThat(screen.boundsOf("Sound pinned").center.x).isGreaterThan(first)
        assertThat(server.open.get()).isEqualTo(2)

        screen.show {}
        assertThat(android.lastAbandonedAudioFocusRequest).isNotNull()
    }
}
