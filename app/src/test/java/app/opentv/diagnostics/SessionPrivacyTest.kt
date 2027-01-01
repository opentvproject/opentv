/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.player.PlayerController
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SessionPrivacyTest {
    private val scope = MainScope()
    private val saved = mutableListOf<Long>()
    private val recorder = StreamHealthRecorder(ApplicationProvider.getApplicationContext(), scope) {
        saved.add(it.channelId)
    }

    @After
    fun close() {
        recorder.onStopped()
        scope.cancel()
    }

    private fun tune(id: Long, restart: Boolean = false) {
        recorder.onPlayRequested(
            PlayerController.Request("http://example.test/$id", "News", "test", channelId = id),
            restart,
        )
        // A long wait with no picture is normally a session worth recording.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
    }

    @Test
    fun ordinarySessionsAreStillRecorded() {
        tune(1)
        recorder.onStopped()
        assertThat(saved).containsExactly(1L)
    }

    @Test
    fun optingOutBeforeAChannelChangeAlsoProtectsTheOutgoingSession() {
        tune(1)
        recorder.privateViewing = true
        tune(2)
        recorder.privateViewing = false
        tune(3)
        recorder.onStopped()
        assertThat(saved).containsExactly(3L)
    }

    @Test
    fun optingBackInAndReconnectingDoesNotExposeAPrivateSession() {
        recorder.privateViewing = true
        tune(1)
        recorder.privateViewing = false
        tune(1, restart = true)
        recorder.onStopped()
        assertThat(saved).isEmpty()
    }
}
