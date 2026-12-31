/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.R
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.ServiceLocator
import app.opentv.diagnostics.CrashNotes
import app.opentv.testing.ComposeScreen
import app.opentv.trakt.forgetOtherTests
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where the settings mention Lite mode and the note about a crash. On a screen so tall that nothing is out of sight. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h9000dp-port-television-mdpi")
class LiteModeSettingsTest {
    @get:Rule val screen = ComposeScreen()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val settings get() = ServiceLocator.get(app).settings
    private val aboutThePicture by lazy {
        listOf(R.string.settings_preview_channel_title, R.string.settings_live_preview_title, R.string.settings_preview_sound_title).map(::word)
    }

    @Before
    fun setUp() {
        forgetOtherTests()
        settings.setAppMode(AppMode.TV)
    }

    /** The settings as well: on GitHub every test after this one runs in the same process. */
    @After
    fun tearDown() {
        ServiceLocator.resetForTests()
        forgetOtherTests()
    }

    private fun word(id: Int) = app.getString(id)
    private fun says(id: Int) = word(id) in screen.texts()

    @Test
    fun `with the switch on, the choices about the guide's picture give way to a line that says why`() {
        screen.show { AppSettingsScreen(onBack = {}) }
        assertThat(screen.texts()).containsAtLeastElementsIn(aboutThePicture)
        assertThat(says(R.string.lite_mode_guide_note)).isFalse()

        screen.press(word(R.string.lite_mode_title))
        assertThat(settings.liteMode.value).isTrue()
        assertThat(screen.texts()).containsNoneIn(aboutThePicture)
        assertThat(says(R.string.lite_mode_guide_note)).isTrue()

        screen.press(word(R.string.lite_mode_title))
        assertThat(settings.liteMode.value).isFalse()
        assertThat(screen.texts()).containsAtLeastElementsIn(aboutThePicture)
    }

    @Test
    fun `the page about live TV says the same`() {
        screen.show { LiveTvSettingsScreen(onOpenRemoteButtons = {}, onOpenToolbar = {}, onBack = {}) }
        assertThat(says(R.string.livetv_preview_delay_title)).isTrue()
        settings.setLiteMode(true)
        screen.settle()
        assertThat(says(R.string.livetv_preview_delay_title)).isFalse()
        assertThat(says(R.string.settings_live_preview_title)).isFalse()
        assertThat(says(R.string.lite_mode_guide_note)).isTrue()
    }

    @Test
    fun `the page about the app leads to the note, if there is one`() {
        var opened = 0
        screen.show { AboutScreen(onBack = {}, onOpenCrashReport = { opened++ }) }
        screen.until("that there is none") { says(R.string.crash_about_none) }
        assertThat(screen.hasButton(word(R.string.crash_notice_show))).isFalse()

        CrashNotes.of(app).add("IllegalStateException", seen = false)
        screen.show { }
        screen.show { AboutScreen(onBack = {}, onOpenCrashReport = { opened++ }) }
        screen.until("that there is one") { screen.hasButton(word(R.string.crash_notice_show)) }
        screen.press(word(R.string.crash_notice_show))
        assertThat(opened).isEqualTo(1)
    }
}
