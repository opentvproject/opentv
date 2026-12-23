/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.app.Application
import android.app.UiModeManager
import android.content.res.Configuration
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.data.model.Profile
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.ui.settings.SettingsHubScreen
import app.opentv.ui.settings.TraktScreen
import app.opentv.ui.theme.OpenTvTheme
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** The settings page on a television, worked with a remote control alone. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TraktScreenTest {
    private val app = RuntimeEnvironment.getApplication()
    private val wired = WiredApp(app) { System.currentTimeMillis() }
    private val trakt get() = wired.trakt
    private var activity: ActivityController<ComponentActivity>? = null

    @Before
    fun setUp() {
        shadowOf(app.getSystemService(UiModeManager::class.java)).currentModeType = Configuration.UI_MODE_TYPE_TELEVISION
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    @After
    fun tearDown() {
        activity?.pause()?.stop()?.destroy()
        // Compose waits for ever for a frame that it had asked for when the next test began.
        shadowOf(Looper.getMainLooper()).idle()
        wired.close()
    }

    private fun show(page: @Composable () -> Unit = { TraktScreen(onBack = {}) }) {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().also {
            it.get().setContent { OpenTvTheme(darkTheme = true, content = page) }
        }
    }

    private fun roots(view: View = activity!!.get().window.decorView): List<RootForTest> = listOfNotNull(view as? RootForTest) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) } else emptyList()

    private fun parts(): List<SemanticsNode> {
        fun all(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::all)
        return roots().flatMap { all(it.semanticsOwner.rootSemanticsNode) }
    }

    private val SemanticsNode.words get() = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private val screen get() = parts().joinToString("\n") { it.words }
    private val focused get() = parts().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.joinToString { it.words }

    private fun eventually(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (done()) return
            assertWithMessage("$what, but the focus is on <$focused> and the screen says:\n$screen").that(System.nanoTime()).isLessThan(end)
            Thread.sleep(10)
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun press(key: Int) {
        // Nothing is drawn here, which is when things are given their places. Up and down go by those.
        roots().forEach { it.measureAndLayoutForTest() }
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) activity!!.get().dispatchKeyEvent(KeyEvent(action, key))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun ok() = press(KeyEvent.KEYCODE_DPAD_CENTER)
    private fun down() = press(KeyEvent.KEYCODE_DPAD_DOWN)
    private fun up() = press(KeyEvent.KEYCODE_DPAD_UP)
    private fun account() = TraktAccounts(app)[1]!!

    @Test
    fun `from signing in to signing out with nothing but OK, up and down`() {
        show()
        eventually("a button to sign in") { focused == "Sign in" }
        assertThat(screen).contains("OpenTV uses Trakt but is not endorsed or certified by Trakt.")
        ok()
        eventually("a code") { "ABCD1234" in screen && focused == "Cancel" }
        assertThat(screen).contains("trakt.tv/activate")
        assertThat(screen).contains("left. After that there will be a new code.")
        // There is no browser to open it with.
        assertThat(screen).doesNotContain("Open the page here")
        trakt.codeTyped = true
        eventually("who it is, and the first sync") { "Signed in as ada" in screen && "Last synced just now." in screen }

        assertThat(focused).startsWith("Send what I watch")
        ok()
        eventually("sending off") { !account().send }
        down()
        assertThat(focused).startsWith("Bring in what I've watched elsewhere")
        ok()
        eventually("nothing coming in") { !account().bringIn }
        down()
        // There is nothing to sync now, so that button is passed over.
        assertThat(focused).isEqualTo("Sign out")
        up()
        ok()
        eventually("things coming in again") { account().bringIn }
        down()
        assertThat(focused).isEqualTo("Sync now")
        val before = trakt.asked("/sync/watched/movies").size
        ok()
        eventually("another sync") { trakt.asked("/sync/watched/movies").size == before + 1 }
        down()
        ok()
        eventually("the start again") { focused == "Sign in" && trakt.asked("/oauth/revoke").isNotEmpty() }
        assertThat(TraktAccounts(app)[1]).isNull()
    }

    @Test
    fun `a no at Trakt is said to be one, and there is a way on and a way out`() {
        show()
        eventually("a button to sign in") { focused == "Sign in" }
        trakt.instead = { if (it.path == "/oauth/device/token") Response(418) else null }
        ok()
        eventually("the no") { "You told Trakt not to let OpenTV in" in screen && focused == "Try again" }
        trakt.instead = { Response(503) }
        ok()
        eventually("the trouble at Trakt") { "Trakt is having problems (error 503)" in screen && focused == "Try again" }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertThat(focused).isEqualTo("Cancel")
        ok()
        eventually("the start again") { focused == "Sign in" }
    }

    @Test
    fun `leaving in the middle of signing in stops it`() {
        show()
        eventually("a button to sign in") { focused == "Sign in" }
        ok()
        eventually("a code") { focused == "Cancel" && "ABCD1234" in screen }
        ok()
        eventually("the start again") { focused == "Sign in" }
        val before = trakt.requests.size
        Thread.sleep(1_500)
        assertThat(trakt.requests).hasSize(before)
    }

    @Test
    fun `whoever has to sign in again is told so, and can`() {
        wired.signIn(1) { it.copy(tokens = null, bringIn = false) }
        trakt.codeTyped = true
        show()
        eventually("a button to sign in again") { focused == "Sign in again" }
        assertThat(screen).contains("Trakt doesn't accept this sign-in any more.")
        assertThat(screen).doesNotContain("Signed in as")
        ok()
        eventually("who it is") { "Signed in as ada" in screen && focused.startsWith("Send what I watch") }
        assertThat(account().bringIn).isFalse()
    }

    @Test
    fun `the last sync is told in words, and whose account it is if there are several profiles`() = runBlocking<Unit> {
        wired.graph.profiles.insert(Profile(id = 1, name = "Grace"))
        wired.graph.profiles.insert(Profile(name = "Kids"))
        wired.signIn(1) { it.copy(last = TraktResult(System.currentTimeMillis() - 7_200_000, problem = TraktProblem.UNREACHABLE)) }
        show()
        eventually("the page") { "Signed in as ada" in screen }
        assertThat(screen).contains("Last tried 2 hours ago. Trakt couldn't be reached. Check that this device is online.")
        assertThat(screen).contains("This is for the profile Grace.")
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-420dpi")
    fun `on a phone there is a button that opens the page`() {
        shadowOf(app.getSystemService(UiModeManager::class.java)).currentModeType = Configuration.UI_MODE_TYPE_NORMAL
        show()
        eventually("a button to sign in") { focused == "Sign in" }
        ok()
        eventually("a code") { "ABCD1234" in screen }
        assertThat(screen).doesNotContain("point your phone's camera")
        up()
        assertThat(focused).isEqualTo("Open the page here")
        ok()
        assertThat(shadowOf(app).nextStartedActivity.dataString).isEqualTo("https://trakt.tv/activate/ABCD1234")
    }

    @Test
    @Config(qualifiers = "w960dp-h2000dp-port-television-mdpi")
    fun `Settings has no Trakt in a build that can't use it`() {
        fun hub(onOpenTrakt: (() -> Unit)?) = show {
            SettingsHubScreen(
                onOpenProviders = {}, onOpenAddons = {}, onOpenGuide = {}, onOpenChannels = {}, onOpenCategories = {},
                onOpenWebManager = {}, onOpenDisplay = {}, onOpenParental = {}, onOpenSync = {}, onOpenTrakt = onOpenTrakt,
                onOpenRecordings = {}, onOpenLiveTv = {}, onOpenBackup = {}, onOpenDiagnostics = {}, onOpenAbout = {}, onBack = {},
            )
        }
        hub(onOpenTrakt = {})
        eventually("the list down to its end") { "About" in screen }
        assertThat(screen).contains("Trakt")
        activity!!.pause().stop().destroy()
        hub(onOpenTrakt = null)
        eventually("the list down to its end") { "About" in screen }
        assertThat(screen).doesNotContain("Trakt")
    }
}
