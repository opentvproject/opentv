/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.opentv.core.ServiceLocator
import app.opentv.player.LivePlaybackSession
import app.opentv.player.PlayerController
import app.opentv.testing.ComposeScreen
import app.opentv.ui.channels.HomeScreen
import com.google.common.truth.Truth.assertThat
import java.net.InetAddress
import java.net.ServerSocket
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The guide and the player share one live player. Opening a channel turns a phone on its side, and
 * the guide is then rebuilt in its wide layout while it is already behind the player.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class GuideBehindPlayerTest {

    @get:Rule
    val screen = ComposeScreen()

    /** A provider that takes its time: it lets the player in and says nothing, so the channel stays about to start. */
    private val provider = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
    private val request = PlayerController.Request(
        url = "http://127.0.0.1:${provider.localPort}/live.ts", title = "News", userAgent = "test",
    )
    private lateinit var live: LivePlaybackSession

    @Before
    fun openChannel() {
        live = ServiceLocator.get(screen.activity).livePlaybackSession
        live.attach(LivePlaybackSession.Surface.PLAYER)
        live.play(request, debounce = false)
        assertThat(isStarting()).isTrue()
    }

    @After
    fun close() {
        live.stop()
        provider.close()
    }

    private fun isStarting() = live.controller.canReuse(request)

    private fun buildGuide(state: Lifecycle.State) {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this).apply { currentState = state }
        }
        screen.show {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                HomeScreen(
                    isTelevision = false, hasSources = true, isSyncing = false,
                    onPlayChannel = {}, onAddSource = {}, onProviderSetup = {}, onRefresh = {},
                )
            }
        }
    }

    /** Up to 0.15.8 this was a black screen every so often, on a phone held upright. */
    @Test
    fun `a guide built out of sight leaves the channel that is starting alone`() {
        buildGuide(Lifecycle.State.CREATED)
        assertThat(isStarting()).isTrue()
    }

    @Test
    fun `a guide that comes on screen without a preview stops it`() {
        buildGuide(Lifecycle.State.RESUMED)
        assertThat(isStarting()).isFalse()
    }
}
