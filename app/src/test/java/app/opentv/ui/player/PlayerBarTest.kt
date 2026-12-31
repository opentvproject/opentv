/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.content.Context
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.testing.AppDriver
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The control bar of the live player on a television, in the real app (issue #179). Up to 0.17.3 it shrank
 * to half its size to get every button in with its name. (With real letters: how wide they are matters here.)
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class PlayerBarTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val settings get() = graph.settings
    private val modeAsBefore = settings.appMode.value
    private var driver: AppDriver? = null
    private val app get() = driver!!

    @Before
    fun setUp() = runBlocking<Unit> {
        settings.lastChannelId = 0
        settings.setAppMode(AppMode.TV)
        // With Rewind and Forward.
        settings.setLivePauseEnabled(true)
        val database = graph.database
        database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = "http://127.0.0.1:9"))
        database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
        database.channels().upsertAll(
            listOf("Harbour", "Quay", "Lighthouse").mapIndexed { at, name ->
                Channel(
                    id = at + 1L, sourceId = 1, streamId = "$at", name = name, categoryId = "b", logoUrl = null,
                    epgChannelId = null, number = at + 1, streamUrl = "http://127.0.0.1:9/$at", sortIndex = at,
                )
            },
        )
        driver = AppDriver(remote = true)
        app.waitFor("the channels") { "Harbour" in app.focused }
        app.settle(1_000)
        app.press(KEYCODE_DPAD_CENTER)
        // Nothing can be played here, which closes the bar that is there to begin with. OK brings it back.
        app.waitFor("the player") { "Try again" in app.words }
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the bar") { "Pause" in app.focused || "Play" in app.focused }
    }

    @After
    fun tearDown() {
        driver?.close()
        settings.setAppMode(modeAsBefore)
        settings.setLivePauseEnabled(false)
        settings.setRecordingEnabled(true)
        settings.lastChannelId = 0
        runBlocking(Dispatchers.IO) { graph.database.clearAllTables() }
        ServiceLocator.resetForTests()
    }

    /** Whether there is more to a button than its icon, which makes it a square. */
    private fun hasItsName(button: String) = app.size(button).let { it.width > it.height }

    @Test
    fun `the buttons have their full size, and the one with the remote on it says what it is`() {
        for (button in BAR) assertThat(app.size(button).height).isEqualTo(44 * XHDPI)
        val before = BAR.filter { it != "Pause" && hasItsName(it) }

        app.reach("Rewind", KEYCODE_DPAD_LEFT)
        for (button in BAR) {
            assertThat(app.focused).isEqualTo(button)
            assertThat(hasItsName(button)).isTrue()
            assertThat(app.inSight(button)).isTrue()
            assertThat(BAR.filter { it != button && hasItsName(it) }).isEqualTo(before - button)
            app.press(KEYCODE_DPAD_RIGHT)
        }
    }

    @Test
    fun `a button that comes or goes before the highlighted one leaves the highlight where it is`() {
        app.reach("Multiview", KEYCODE_DPAD_RIGHT)
        settings.setRecordingEnabled(false)
        app.waitFor("Record to go") { "Record" !in app.words }
        assertThat(app.focused).isEqualTo("Multiview")
        settings.setRecordingEnabled(true)
        app.waitFor("Record to come back") { "Record" in app.words }
        assertThat(app.focused).isEqualTo("Multiview")

        // And when it was on that button itself, it isn't nowhere afterwards.
        app.reach("Record", KEYCODE_DPAD_LEFT)
        settings.setRecordingEnabled(false)
        app.waitFor("Record to go again") { "Record" !in app.words }
        app.waitFor("the highlight on the first button to press") { app.focused == "Pause" || app.focused == "Play" }
    }

    private companion object {
        /** Pixels to a dp. */
        const val XHDPI = 2

        val BAR = listOf("Rewind", "Pause", "Forward", "Info", "Channels", "Number", "Favourite", "Subtitles", "Audio", "Aspect", "Stats", "Record", "Multiview")
    }
}
