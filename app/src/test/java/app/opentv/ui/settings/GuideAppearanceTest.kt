/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.app.Application
import android.view.KeyEvent
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.R
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.AppSettings.ChannelLayout
import app.opentv.core.GuideAppearance
import app.opentv.core.ServiceLocator
import app.opentv.testing.ComposeScreen
import app.opentv.trakt.forgetOtherTests
import app.opentv.ui.ComesBack
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Settings → Display → Guide appearance (issues #194 and #203), and the way there and back. On a screen so tall that
 * nothing is out of sight, unless a test says otherwise.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h9000dp-port-television-mdpi")
class GuideAppearanceTest {
    @get:Rule val screen = ComposeScreen()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val settings get() = ServiceLocator.get(app).settings
    private val look get() = settings.guideAppearance.value

    @Before
    fun setUp() {
        forgetOtherTests()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        settings.setAppMode(AppMode.TV)
    }

    @After
    fun tearDown() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        ServiceLocator.resetForTests()
        forgetOtherTests()
    }

    private fun word(id: Int) = app.getString(id)

    @Test
    fun `every choice is kept, and Reset takes all of them back`() {
        screen.show { GuideAppearanceScreen(onBack = {}) }
        assertThat(look).isEqualTo(GuideAppearance())
        screen.press("3 h")
        listOf(
            R.string.settings_guide_highlight, R.string.grid_time_line, R.string.settings_guide_two_lines,
            R.string.grid_wrap_names, R.string.settings_guide_logos, R.string.grid_outline,
        ).forEach { screen.press(word(it)) }
        assertThat(look).isEqualTo(
            GuideAppearance(hours = 3, logos = false, twoLines = false, highlight = false, timeLine = true, wrapNames = true, outline = true),
        )
        screen.press(word(R.string.settings_size_reset))
        assertThat(look).isEqualTo(GuideAppearance())
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun `a remote gets to every choice and past the small guide`() {
        screen.show { GuideAppearanceScreen(onBack = {}) }
        screen.activity.window.decorView.requestFocus(View.FOCUS_DOWN)
        screen.settle()
        assertThat(screen.highlighted()).isNotEmpty()
        val seen = mutableSetOf<String>()
        repeat(16) {
            screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
            seen += screen.highlighted()
        }
        assertThat(seen).containsAtLeast(
            word(R.string.settings_guide_highlight), word(R.string.grid_time_line), word(R.string.settings_guide_two_lines),
            word(R.string.grid_wrap_names), word(R.string.settings_guide_logos), word(R.string.grid_outline), word(R.string.settings_size_reset),
        )
        assertThat(screen.highlighted()).contains(word(R.string.settings_size_reset))
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-mdpi")
    fun `by touch there is no highlight to choose a frame for`() {
        settings.setAppMode(AppMode.PHONE)
        screen.show { GuideAppearanceScreen(onBack = {}) }
        assertThat(screen.texts()).contains(word(R.string.grid_time_line))
        assertThat(screen.texts()).doesNotContain(word(R.string.grid_outline))
    }

    @Test
    fun `after Back the highlight is on what was opened`() {
        var open by mutableStateOf(false)
        screen.show {
            val pages = rememberSaveableStateHolder()
            if (open) GuideAppearanceScreen(onBack = { open = false })
            else pages.SaveableStateProvider("display") {
                ComesBack { AppSettingsScreen(onBack = {}, onOpenGuideAppearance = { open = true }) }
            }
        }
        screen.press(word(R.string.guide_look_title))
        assertThat(screen.texts()).contains(word(R.string.grid_time_line))
        screen.press(word(R.string.common_done))
        assertThat(screen.texts()).contains(word(R.string.settings_section_guide))
        assertThat(screen.highlighted()).contains(word(R.string.guide_look_title))
    }

    @Test
    fun `a simple list has logos and nothing else to choose`() {
        settings.setChannelLayout(ChannelLayout.LIST)
        screen.show { AppSettingsScreen(onBack = {}) }
        assertThat(screen.texts()).doesNotContain(word(R.string.guide_look_title))
        screen.press(word(R.string.settings_guide_logos))
        assertThat(look).isEqualTo(GuideAppearance(logos = false))
    }
}
