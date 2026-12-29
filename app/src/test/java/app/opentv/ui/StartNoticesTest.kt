/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import androidx.compose.material3.Text
import androidx.test.core.app.ApplicationProvider
import app.opentv.R
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.diagnostics.CrashNotes
import app.opentv.testing.AppDriver
import app.opentv.testing.ComposeScreen
import app.opentv.trakt.forgetOtherTests
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the app has to tell when it opens: one thing at a time, and each of them once. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class StartNoticesTest {
    @get:Rule val screen = ComposeScreen()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val graph get() = ServiceLocator.get(app)
    private val settings get() = graph.settings
    private val notes = CrashNotes.of(app)
    private var opened = 0

    @Before
    fun setUp() = forgetOtherTests()

    /** The settings as well: on GitHub every test after this one runs in the same process. */
    @After
    fun tearDown() {
        ServiceLocator.resetForTests()
        forgetOtherTests()
        CrashNotes.page = null
    }

    private fun word(id: Int, vararg with: Any) = app.getString(id, *with)
    private fun shown() = screen.texts().joinToString("\n")

    private fun start() = screen.show {
        Text("The app")
        StartNotices(settings, onShowNote = { opened++ })
    }

    /** Until whatever would come has come. */
    private fun letItAsk() = repeat(20) {
        screen.settle()
        Thread.sleep(5)
    }

    @Test
    fun `after a crash there is a window that leads to the note`() {
        notes.add("IllegalStateException", seen = true)
        start()
        screen.until("the window") { word(R.string.crash_notice_title) in shown() }
        screen.press(word(R.string.crash_notice_show))
        assertThat(opened).isEqualTo(1)
        assertThat(shown()).isEqualTo("The app")
    }

    @Test
    fun `it can be sent away, and doesn't come again`() {
        notes.add("IllegalStateException", seen = true)
        start()
        screen.until("the window") { word(R.string.crash_notice_title) in shown() }
        screen.press(word(R.string.epg_suggestion_dismiss))
        assertThat(opened).isEqualTo(0)
        assertThat(shown()).isEqualTo("The app")
        assertThat(notes.shouldTell(System.currentTimeMillis())).isFalse()
        assertThat(notes.latest()).isNotNull()
    }

    @Test
    fun `the note about Lite mode waits its turn, and can switch it off`() {
        settings.setLiteMode(true)
        settings.liteModeUntold = true
        notes.add("IllegalStateException", seen = true)
        start()
        screen.until("the window") { word(R.string.crash_notice_title) in shown() }
        screen.press(word(R.string.epg_suggestion_dismiss))
        letItAsk()
        assertThat(shown()).isEqualTo("The app")
        assertThat(settings.liteModeUntold).isTrue()

        // The next start.
        screen.show { }
        start()
        screen.until("the other window") { word(R.string.lite_mode_notice_title) in shown() }
        assertThat(shown()).contains(word(R.string.lite_mode_notice_body, word(R.string.settings_display_title)))
        assertThat(settings.liteModeUntold).isFalse()
        screen.press(word(R.string.lite_mode_notice_off))
        assertThat(settings.liteMode.value).isFalse()
        assertThat(shown()).isEqualTo("The app")
    }

    @Test
    fun `Lite mode stays on for whoever takes note of it`() {
        settings.setLiteMode(true)
        settings.liteModeUntold = true
        start()
        screen.until("the window") { word(R.string.lite_mode_notice_title) in shown() }
        screen.press(word(R.string.mv_phone_notice_ok))
        assertThat(settings.liteMode.value).isTrue()
        assertThat(shown()).isEqualTo("The app")
    }

    @Test
    fun `another window waits until this one is closed`() {
        fun startWithAnother() = screen.show { StartNotices(settings, onShowNote = { opened++ }) { Text("There is an update") } }
        notes.add("IllegalStateException", seen = true)
        startWithAnother()
        screen.until("the window") { word(R.string.crash_notice_title) in shown() }
        letItAsk()
        assertThat(shown()).doesNotContain("There is an update")
        screen.press(word(R.string.epg_suggestion_dismiss))
        assertThat(shown()).isEqualTo("There is an update")

        // The next start, with nothing to tell.
        screen.show { }
        startWithAnother()
        screen.until("what waited") { shown() == "There is an update" }
    }

    @Test
    fun `most of the time there is nothing to tell`() {
        settings.setLiteMode(true)
        start()
        letItAsk()
        assertThat(shown()).isEqualTo("The app")
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun `on a television, from the window to the note and back with OK and Back`() {
        runBlocking {
            val database = graph.database
            database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = "http://127.0.0.1:9/none"))
            database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
            database.channels().upsertAll(
                listOf(
                    Channel(
                        id = 1, sourceId = 1, streamId = "1", name = "News One", categoryId = "b", logoUrl = null,
                        epgChannelId = null, number = 1, streamUrl = "http://127.0.0.1:9/1", sortIndex = 1,
                    ),
                ),
            )
        }
        settings.setAppMode(AppMode.TV)
        notes.add("IllegalStateException at Guide.show\nOpenTV\nAndroid\n\njava.lang.IllegalStateException", seen = true)
        AppDriver(remote = true).use { driver ->
            driver.waitFor("the window") { driver.words.any { word(R.string.crash_notice_title) in it } }
            driver.waitFor("the remote on its first button") { driver.focused == word(R.string.crash_notice_show) }
            assertThat(CrashNotes.page).isEqualTo("home")
            driver.press(KEYCODE_DPAD_CENTER)
            driver.waitFor("the note") { driver.words.any { "IllegalStateException at Guide.show" in it } }
            assertThat(CrashNotes.page).isEqualTo("crash-report")
            driver.press(KEYCODE_BACK)
            driver.waitFor("the channel") { driver.words.any { "News One" in it } }
            assertThat(CrashNotes.page).isEqualTo("home")
            assertThat(driver.closed).isFalse()
        }
    }
}
