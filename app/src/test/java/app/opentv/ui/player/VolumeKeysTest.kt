/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_VOLUME_DOWN
import android.view.KeyEvent.KEYCODE_VOLUME_MUTE
import android.view.KeyEvent.KEYCODE_VOLUME_UP
import androidx.compose.runtime.Composable
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.testing.ComposeScreen
import app.opentv.ui.vod.VodPlayerScreen
import com.google.common.truth.Truth.assertThat
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Any key brings up a player's hidden buttons, and is used up by that. The volume keys are not for the player. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w891dp-h411dp-land")
class VolumeKeysTest {
    @get:Rule val screen = ComposeScreen()

    /** A provider that lets the player in and says nothing. */
    private val provider = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
    private val address = "http://127.0.0.1:${provider.localPort}"
    private val graph get() = ServiceLocator.get(screen.activity)

    @After
    fun tidyUp() {
        screen.show {}
        graph.livePlaybackSession.stop()
        provider.close()
        runBlocking(Dispatchers.IO) { graph.database.clearAllTables() }
    }

    private fun `volume keys pass`(player: @Composable () -> Unit) {
        val button = screen.activity.getString(R.string.player_pause)
        screen.show(player)
        // A film opens with the buttons there, and a channel with them fading away.
        repeat(3) { screen.settle() }
        if (screen.hasButton(button)) screen.touchPicture()
        repeat(3) { screen.settle() }
        assertThat(screen.hasButton(button)).isFalse()

        for (key in listOf(KEYCODE_VOLUME_UP, KEYCODE_VOLUME_DOWN, KEYCODE_VOLUME_MUTE)) {
            assertThat(screen.key(key)).isFalse()
            assertThat(screen.hasButton(button)).isFalse()
        }
        assertThat(screen.key(KEYCODE_DPAD_CENTER)).isTrue()
        assertThat(screen.hasButton(button)).isTrue()
    }

    @Test
    fun `the player for channels leaves the volume keys alone`() {
        runBlocking {
            val database = graph.database
            database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = "$address/none"))
            database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
            database.channels().upsertAll(
                listOf(
                    Channel(
                        id = 1, sourceId = 1, streamId = "1", name = "News One", categoryId = "b", logoUrl = null,
                        epgChannelId = null, number = 1, streamUrl = "$address/1", sortIndex = 1,
                    ),
                ),
            )
        }
        `volume keys pass` { PlayerScreen(channelId = 1, onOpenStation = {}, onBack = {}) }
    }

    @Test
    fun `the player for films leaves the volume keys alone`() = `volume keys pass` {
        VodPlayerScreen(
            mediaKey = "vod:1:1", streamUrl = "$address/film.mp4", title = "A film", userAgent = "test",
            onPlayNext = { _, _, _ -> }, onBack = {},
        )
    }
}
