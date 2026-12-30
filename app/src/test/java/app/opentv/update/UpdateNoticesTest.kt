/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.update

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.opentv.BuildConfig
import app.opentv.R
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.ServiceLocator
import app.opentv.testing.ComposeScreen
import app.opentv.trakt.forgetOtherTests
import app.opentv.ui.settings.AboutScreen
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Who is told of a new version, and who only of the important ones (#232). On a screen so tall that nothing is out of sight. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h9000dp-port-television-mdpi")
class UpdateNoticesTest {
    @get:Rule val screen = ComposeScreen()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val settings get() = ServiceLocator.get(app).settings
    private val prefs = app.getSharedPreferences("opentv", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        forgetOtherTests()
        settings.setAppMode(AppMode.TV)
        nothingYet()
    }

    /** The settings as well: on GitHub every test after this one runs in the same process. */
    @After
    fun tearDown() {
        nothingYet()
        ServiceLocator.resetForTests()
        forgetOtherTests()
    }

    private fun nothingYet() {
        prefs.edit().remove(LAST_CHECK).commit()
        UpdateHub.state.value = UpdateUiState.Idle
    }

    private fun word(id: Int) = app.getString(id)

    /** Looks for updates in a copy of version [have], where version [newest] is the latest, with [marker] in its notes. */
    private fun checker(have: String, newest: String, marker: String = "") = UpdateChecker(
        OkHttpClient.Builder().addInterceptor { chain ->
            val notes = JsonPrimitive("### New\n\n- Something new\n\n---\nBuilt by GitHub Actions from the tagged commit\n\n$marker\n")
            val file = """{"name":"opentv.apk","browser_download_url":"https://example.invalid/opentv.apk","size":1}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"tag_name":"v$newest","name":"$newest","body":$notes,"assets":[$file]}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build(),
        have,
    )

    private fun found(have: String, newest: String, marker: String = "") = runBlocking { checker(have, newest, marker).check()!! }

    @Test
    fun `a version is important to everybody who hasn't come that far yet`() {
        val mark = "<!-- important since 0.19.2 -->"
        assertThat(found("0.19.0", "0.19.2", mark).important).isTrue()
        assertWithMessage("several versions behind").that(found("0.18.0", "0.21.0", mark).important).isTrue()
        assertWithMessage("has it already").that(found("0.19.2", "0.21.0", mark).important).isFalse()
        assertWithMessage("came after it").that(found("0.20.0", "0.21.0", mark).important).isFalse()
        assertWithMessage("nothing said").that(found("0.19.0", "0.19.2").important).isFalse()
        // Nobody sees the mark, neither in the app nor on GitHub.
        assertThat(found("0.19.0", "0.19.2", mark).notes).isEqualTo("New\n• Something new")
    }

    @Test
    fun `whoever has switched the news off only hears of important versions`() {
        fun announced(tells: Boolean, marker: String): UpdateUiState {
            nothingYet()
            settings.setTellsOfUpdates(tells)
            UpdateViewModel(app, checker("0.19.0", "0.19.2", marker))
            screen.until("the look for updates") { prefs.contains(LAST_CHECK) }
            screen.settle()
            return UpdateHub.state.value
        }
        val mark = "<!-- important since 0.19.2 -->"
        assertThat(settings.tellsOfUpdates.value).isTrue()
        assertThat((announced(true, "") as UpdateUiState.Available).anyway).isFalse()
        assertThat((announced(true, mark) as UpdateUiState.Available).anyway).isFalse()
        assertThat(announced(false, "")).isEqualTo(UpdateUiState.Idle)
        assertThat((announced(false, mark) as UpdateUiState.Available).anyway).isTrue()
    }

    @Test
    fun `an important version says why it is announced all the same`() {
        val update = found("0.19.0", "0.19.2", "<!-- important since 0.19.2 -->")
        prefs.edit().putLong(LAST_CHECK, System.currentTimeMillis()).commit()
        val model = UpdateViewModel(app, checker("0.19.0", "0.19.0"))
        screen.show { UpdateGate(model) }
        for (anyway in listOf(false, true)) {
            UpdateHub.state.value = UpdateUiState.Available(update, anyway)
            screen.until("the window") { "Update available" in screen.texts() }
            screen.settle()
            assertThat(word(R.string.update_important_note) in screen.texts()).isEqualTo(anyway)
        }
        screen.press("Later")
        assertThat(UpdateHub.state.value).isEqualTo(UpdateUiState.Idle)
    }

    @Test
    fun `the switch stands beside the button, which stays`() {
        screen.show { AboutScreen(onBack = {}) }
        // Google Play updates its copy itself.
        assertThat(word(R.string.about_tell_updates_title) in screen.texts()).isEqualTo(!BuildConfig.PLAY_STORE)
        assertThat(screen.hasButton(word(R.string.about_check_updates))).isEqualTo(!BuildConfig.PLAY_STORE)
        if (BuildConfig.PLAY_STORE) return

        for (on in listOf(false, true)) {
            screen.press(word(R.string.about_tell_updates_title))
            assertThat(settings.tellsOfUpdates.value).isEqualTo(on)
            assertThat(screen.enabled(word(R.string.about_check_updates))).isTrue()
            // It is kept for the next start.
            ServiceLocator.resetForTests()
            assertThat(settings.tellsOfUpdates.value).isEqualTo(on)
            screen.show { }
            screen.show { AboutScreen(onBack = {}) }
        }
    }

    private companion object {
        const val LAST_CHECK = "last_update_check"
    }
}
