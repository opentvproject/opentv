/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.app.Application
import android.content.ClipboardManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.opentv.R
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.diagnostics.CrashNotes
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The page on which a viewer reads what was written down about a crash, and does with it as they like. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class CrashReportScreenTest {
    @get:Rule val screen = ComposeScreen()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val graph get() = ServiceLocator.get(app)
    private val notes = CrashNotes.of(app)
    private var isBack = false

    @Before
    fun setUp() = forgetOtherTests()

    /** The settings as well: on GitHub every test after this one runs in the same process. */
    @After
    fun tearDown() {
        ServiceLocator.resetForTests()
        forgetOtherTests()
    }

    private fun open(mode: AppMode) {
        graph.settings.setAppMode(mode)
        runBlocking { graph.database.sources().insert(Source(name = "Mine", kind = SourceKind.XTREAM, url = "http://tvserver:80", username = "adalove")) }
        notes.add(NOTE, seen = true)
        screen.show { CrashReportScreen(onBack = { isBack = true }) }
        screen.until("the note") { "IllegalStateException at Guide.show" in shown() }
    }

    private fun shown() = screen.texts().joinToString("\n")
    private fun word(id: Int) = app.getString(id)
    private fun started(): Intent = shadowOf(app).nextStartedActivity ?: shadowOf(screen.activity).nextStartedActivity

    @Test
    fun `on a phone it can be read, passed on and deleted`() {
        open(AppMode.PHONE)
        assertThat(shown()).contains("[hidden] is not a number")
        assertThat(shown()).doesNotContain("adalove")

        screen.press(word(R.string.crash_report_github))
        started().run {
            assertThat(action).isEqualTo(Intent.ACTION_VIEW)
            assertThat(dataString).startsWith("https://github.com/opentvproject/opentv/issues/new?template=bug_report.yml&title=Crash%3A+IllegalStateException")
            assertThat(dataString).doesNotContain("adalove")
        }
        screen.press(word(R.string.backup_share))
        started().run {
            assertThat(action).isEqualTo(Intent.ACTION_CHOOSER)
            @Suppress("DEPRECATION") val send = getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertThat(send.getStringExtra(Intent.EXTRA_SUBJECT)).isEqualTo("IllegalStateException at Guide.show")
            assertThat(send.getStringExtra(Intent.EXTRA_TEXT)).isEqualTo(NOTE.replace("adalove", "[hidden]"))
        }
        screen.press(word(R.string.copy_confirm_button))
        val copied = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertThat(copied).isEqualTo(NOTE.replace("adalove", "[hidden]"))

        assertThat(isBack).isFalse()
        screen.press(word(R.string.common_delete))
        assertThat(isBack).isTrue()
        assertThat(notes.latest()).isNull()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun `on a television there is a code for the phone, and no buttons that lead nowhere`() {
        open(AppMode.TV)
        assertThat(shown()).contains(word(R.string.crash_report_scan))
        screen.until("the code") { runCatching { screen.boundsOf(word(R.string.crash_report_github)) }.isSuccess }
        val code = screen.boundsOf(word(R.string.crash_report_github))
        assertThat(code.width).isEqualTo(640f)
        assertThat(code.height).isEqualTo(640f)
        // All of it has to be on the screen at once, or no phone can read it.
        assertThat(code.bottom).isAtMost(1_080f)
        for (id in listOf(R.string.crash_report_github, R.string.backup_share, R.string.copy_confirm_button)) {
            assertThat(screen.hasButton(word(id))).isFalse()
        }
        screen.press(word(R.string.common_delete))
        assertThat(isBack).isTrue()
        assertThat(notes.latest()).isNull()
    }

    @Test
    fun `with nothing written down it says so`() {
        screen.show { CrashReportScreen(onBack = { isBack = true }) }
        screen.until("the answer") { word(R.string.crash_about_none) in shown() }
        assertThat(screen.hasButton(word(R.string.common_delete))).isFalse()
        screen.press(word(R.string.common_done))
        assertThat(isBack).isTrue()
    }

    private companion object {
        val NOTE = """
            |IllegalStateException at Guide.show
            |OpenTV 0.18.0 (55, github)
            |Android 13 (33), Box, 980 MB
            |TV layout, in en-GB
            |2026-12-29 10:00, 3 s after the start, on the page guide, thread main
            |
            |java.lang.IllegalStateException: adalove is not a number
            |    at app.opentv.ui.Guide.show(Guide.kt:12)
        """.trimMargin()
    }
}
