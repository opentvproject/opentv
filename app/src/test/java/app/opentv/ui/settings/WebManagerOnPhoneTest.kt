/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.app.Application
import app.opentv.R
import app.opentv.pairing.ManagerServer
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The page that says where a browser finds the channel manager. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WebManagerOnPhoneTest {

    @get:Rule
    val screen = ComposeScreen()

    private val session = ManagerServer.Session("http://192.168.0.14:41234/?t=0123456789", "192.168.0.14", 41234)
    private val code get() = screen.boundsOf(screen.activity.getString(R.string.webmanager_qr_desc))

    @Test
    fun `on an upright phone the address is under the code`() {
        var closed = false
        screen.show { Listening(session, onBack = { closed = true }) }
        assertThat(screen.texts()).contains(screen.activity.getString(R.string.webmanager_title))
        assertThat(screen.cutOff()).isEmpty()
        val address = screen.bounds(session.url)
        assertThat(address.top).isAtLeast(code.bottom)
        assertThat(address.right).isAtMost(411f)
        screen.press(screen.activity.getString(R.string.common_done))
        assertThat(closed).isTrue()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-mdpi")
    fun `on a television it is beside the code`() {
        screen.show { Listening(session, onBack = {}) }
        assertThat(screen.bounds(session.url).left).isAtLeast(code.right)
    }
}
