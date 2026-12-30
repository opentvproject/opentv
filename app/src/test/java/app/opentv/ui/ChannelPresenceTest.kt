/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import app.opentv.testing.ComposeScreen
import app.opentv.ui.channels.channelPresence
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChannelPresenceTest {
    @get:Rule val screen = ComposeScreen()

    @Test
    fun `a completed sync and a provider switch each wait for a fresh answer`() {
        val syncing = mutableStateOf(false)
        val source = mutableStateOf<Long?>(null)
        val answers = MutableSharedFlow<Boolean>(extraBufferCapacity = 1)
        var present: Boolean? = null
        screen.show { present = channelPresence(source.value, syncing.value) { answers } }
        answers.tryEmit(false)
        screen.settle()
        assertThat(present).isFalse()

        syncing.value = true
        screen.settle()
        syncing.value = false
        screen.settle()
        assertThat(present).isNull()
        answers.tryEmit(true)
        screen.settle()
        assertThat(present).isTrue()

        source.value = 2
        screen.settle()
        assertThat(present).isNull()
        answers.tryEmit(false)
        screen.settle()
        assertThat(present).isFalse()
    }
}
