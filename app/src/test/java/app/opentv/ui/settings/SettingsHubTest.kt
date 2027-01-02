/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.app.Application
import android.content.Context
import android.media.tv.TvInputManager
import androidx.test.core.app.ApplicationProvider
import app.opentv.R
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.ServiceLocator
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

/** Settings' first page, on a screen so tall that nothing is out of sight. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h2000dp-port-television-mdpi")
class SettingsHubTest {
    @get:Rule val screen = ComposeScreen()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val settings get() = ServiceLocator.get(context).settings

    @Before
    fun setUp() = ServiceLocator.resetForTests()

    @After
    fun tearDown() {
        screen.show {}
        ServiceLocator.resetForTests()
    }

    private fun word(id: Int) = context.getString(id)

    private fun show() = screen.show {
        SettingsHubScreen(
            onOpenProviders = {}, onOpenAddons = {}, onOpenGuide = {}, onOpenChannels = {}, onOpenCategories = {},
            onOpenWebManager = {}, onOpenDisplay = {}, onOpenParental = {}, onOpenSync = {}, onOpenTrakt = null,
            onOpenRecordings = {}, onOpenLiveTv = {}, onOpenBackup = {}, onOpenDiagnostics = {}, onOpenAbout = {}, onBack = {},
        )
    }

    /** As on every device that Android TV runs on. */
    private fun takeTuners() =
        shadowOf(context).setSystemService(Context.TV_INPUT_SERVICE, Shadow.newInstanceOf(TvInputManager::class.java))

    @Test
    fun `on a TV the tuner comes after the providers and before everything else`() {
        takeTuners()
        settings.setAppMode(AppMode.TV)
        show()
        val titles = listOf(R.string.settings_providers_title, R.string.antenna_title, R.string.settings_addons_title).map(::word)
        assertThat(screen.texts().filter { it in titles }).isEqualTo(titles)
        screen.press(word(R.string.antenna_title))
        assertThat(screen.texts()).doesNotContain(word(R.string.settings_providers_title))
    }

    @Test
    fun `a phone has no tuner, and neither has a box that takes none`() {
        settings.setAppMode(AppMode.TV)
        show()
        assertThat(screen.texts()).contains(word(R.string.settings_about_title))
        assertThat(screen.texts()).doesNotContain(word(R.string.antenna_title))

        takeTuners()
        settings.setAppMode(AppMode.PHONE)
        show()
        assertThat(screen.texts()).contains(word(R.string.settings_about_title))
        assertThat(screen.texts()).doesNotContain(word(R.string.antenna_title))
    }
}
