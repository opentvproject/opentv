/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.app.Application
import android.view.KeyEvent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The rows of Settings → TV tuner (issue #223): what each says, and what it doesn't say twice. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-mdpi")
class TunerMenuTest {
    @get:Rule val screen = ComposeScreen()

    @Before
    fun setUp() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    @After
    fun tearDown() = InstrumentationRegistry.getInstrumentation().setInTouchMode(true)

    @Test
    fun `a row says each thing once`() {
        val rows = listOf(
            TunerSetting("scan", "Scan for channels", "Connect your aerial first.", okLabel = "Scan for channels") {},
            TunerSetting("check", "Check for channels", "They are in Live TV.", value = "Channels · 6", okLabel = "Refresh") {},
        )
        screen.show { TunerMenu("TV tuner", rows, onBack = {}) }
        assertThat(screen.texts().filter { it == "Scan for channels" }).hasSize(1)
        assertThat(screen.texts()).contains("Channels · 6 · Refresh")
        // The help belongs to the row with the highlight, and stands on the right.
        assertThat(screen.texts().filter { it == "Connect your aerial first." }).hasSize(1)
        assertThat(screen.texts()).doesNotContain("They are in Live TV.")
        screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertThat(screen.texts()).contains("They are in Live TV.")
        assertThat(screen.texts()).doesNotContain("Connect your aerial first.")
    }

    @Test
    fun `a switch says whether it is on`() {
        var on by mutableStateOf(false)
        screen.show {
            TunerMenu("TV tuner", listOf(
                TunerSetting("idle", "Refresh when idle", "Collects the programmes.", checked = on, openOnRight = false) { on = !on },
            ), onBack = {})
        }
        assertThat(screen.ticked("Refresh when idle")).isFalse()
        screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(on).isTrue()
        assertThat(screen.ticked("Refresh when idle")).isTrue()
        // Right opens what a row leads to. A switch leads nowhere.
        screen.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertThat(on).isTrue()
    }

    // A channel with +1 takes over the guide of the other: the row that asked for a guide goes, and comes back.
    private fun channels(on: Boolean, press: (String) -> Unit) = listOfNotNull(
        if (on) null else TunerSetting("match", "Choose a guide", "") { press("match") },
        TunerSetting("delay", "Harbour TV +1", "", checked = on, openOnRight = false) { press("delay") },
        TunerSetting("refresh", "Check for channels", "") { press("refresh") },
    )

    @Test
    fun `the highlight stays on a switch that adds a row above it`() {
        var on by mutableStateOf(true)
        val pressed = mutableListOf<String>()
        screen.show { TunerPage("TV tuner", channels(on) { pressed += it; if (it == "delay") on = !on }, ready = true) {} }
        screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(on).isFalse()
        assertThat(screen.texts()).contains("Choose a guide")
        screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(pressed).containsExactly("delay", "delay").inOrder()
        assertThat(on).isTrue()
        screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
        screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(pressed.last()).isEqualTo("refresh")
    }

    private fun stations(count: Int, press: (Int) -> Unit = {}) =
        List(count) { TunerSetting("s$it", "Station $it", "", openOnRight = it == 0) { press(it) } }

    private fun highlighted() = screen.highlighted().single { it.startsWith("Station") }

    @Test
    fun `a list of a thousand starts far down, goes on both ways and builds no more than it shows`() {
        var pressed = -1
        screen.show { TunerMenu("Guides", stations(1_000) { pressed = it }, onBack = {}, initial = "s700") }
        screen.until("the highlight") { screen.hasHighlight() }
        assertThat(highlighted()).isEqualTo("Station 700")
        repeat(20) { screen.key(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertThat(highlighted()).isEqualTo("Station 720")
        repeat(30) { screen.key(KeyEvent.KEYCODE_DPAD_UP) }
        assertThat(highlighted()).isEqualTo("Station 690")
        assertThat(screen.texts().count { it.startsWith("Station") }).isLessThan(30)
        screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(pressed).isEqualTo(690)
    }

    @Test
    fun `in a language that runs from right to left, Left opens and Right goes back`() {
        for ((direction, opens, goesBack) in listOf(
            Triple(LayoutDirection.Ltr, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT),
            Triple(LayoutDirection.Rtl, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT),
        )) {
            val done = mutableListOf<String>()
            screen.show {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    TunerMenu("TV tuner", stations(2) { done += "open $it" }, onBack = { done += "back" })
                }
            }
            screen.until("the highlight") { screen.hasHighlight() }
            screen.key(opens)
            assertThat(done).containsExactly("open 0")
            screen.key(goesBack)
            assertThat(done).containsExactly("open 0", "back").inOrder()
        }
    }

    @Test
    fun `when the row with the highlight goes, another one has it`() {
        var rows by mutableStateOf(stations(5))
        screen.show { TunerPage("TV tuner", rows, ready = true) {} }
        repeat(3) { screen.key(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertThat(highlighted()).isEqualTo("Station 3")
        rows = rows.filterNot { it.id == "s3" }
        screen.settle()
        screen.until("the highlight on another") { screen.hasHighlight() }
        assertThat(highlighted()).isNotEqualTo("Station 3")
    }

    @Test
    fun `a new step of the setup starts on its first row`() {
        var step by mutableStateOf(1)
        val pressed = mutableListOf<String>()
        screen.show {
            TunerPage("TV tuner", listOf(
                TunerSetting("next$step", "Step $step", "") { pressed += "next$step" },
                TunerSetting("cancel", "Cancel", "") { pressed += "cancel"; step = 2 },
            ), ready = false) {}
        }
        screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
        screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(step).isEqualTo(2)
        screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(pressed).containsExactly("cancel", "next2").inOrder()
    }
}
