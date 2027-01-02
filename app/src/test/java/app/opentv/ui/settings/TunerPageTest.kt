/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.app.Application
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.R
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.ServiceLocator
import app.opentv.data.antenna.ANTENNA_AWAY_ID
import app.opentv.data.antenna.ANTENNA_ID
import app.opentv.testing.ComposeScreen
import app.opentv.testing.FakeTvTuner
import app.opentv.testing.FakeTvTuner.Station
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings' page about the TV tuner, with a remote, on a screen so tall that nothing is out of sight. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h2000dp-port-television-mdpi")
class TunerPageTest {
    @get:Rule val screen = ComposeScreen()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val graph get() = ServiceLocator.get(context)
    private lateinit var tuner: FakeTvTuner
    private val liveTv get() = context.getString(R.string.nav_live_tv)
    private val remove get() = context.getString(R.string.tuner_remove)
    private val guide get() = context.getString(R.string.settings_guide_title)

    @Before
    fun setUp() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        ServiceLocator.resetForTests()
        tuner = FakeTvTuner(context).apply { stations = listOf(Station(1, "1", "Harbour TV"), Station(2, "2", "Quay News")) }
        graph.settings.setAppMode(AppMode.TV)
    }

    @After
    fun tearDown() {
        screen.show {}
        runBlocking(Dispatchers.IO) { graph.database.clearAllTables() }
        ServiceLocator.resetForTests()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    }

    private fun names(source: Long) = runBlocking(Dispatchers.IO) { graph.database.channels().forSource(source).map { it.name } }

    private fun back() {
        screen.activity.onBackPressedDispatcher.onBackPressed()
        screen.settle()
    }

    private fun goTo(row: String) {
        screen.until("the highlight") { screen.hasHighlight() }
        repeat(20) { if (row !in screen.highlighted()) screen.key(KEYCODE_DPAD_DOWN) }
        assertThat(screen.highlighted()).contains(row)
    }

    @Test
    fun `whoever is done with a tuner takes its channels out of Live TV, and with the tuner they are back`() {
        var left = false
        screen.show { AntennaScreen(onLiveTv = { left = true }, onBack = {}) }
        screen.until("the channels") { liveTv in screen.texts() }
        // With the tuner there, they would only come back at once.
        assertThat(screen.texts()).doesNotContain(remove)
        val favourite = runBlocking(Dispatchers.IO) {
            graph.database.channels().run { forSource(ANTENNA_ID).single { it.name == "Quay News" }.id.also { setFavourite(it, true) } }
        }

        tuner.plug(false)
        screen.until("the row") { remove in screen.texts() }
        assertThat(names(ANTENNA_ID)).containsExactly("Harbour TV", "Quay News")
        assertThat(screen.texts()).doesNotContain(liveTv)
        goTo(remove)
        screen.key(KEYCODE_DPAD_CENTER)
        screen.until("the row goes") { remove !in screen.texts() }
        assertThat(names(ANTENNA_ID)).isEmpty()
        assertThat(names(ANTENNA_AWAY_ID)).containsExactly("Harbour TV", "Quay News")
        // What had the highlight is gone, and the remote still is somewhere.
        screen.until("the highlight") { screen.hasHighlight() }

        tuner.plug(true)
        screen.until("the channels") { liveTv in screen.texts() }
        assertThat(names(ANTENNA_ID)).containsExactly("Harbour TV", "Quay News")
        assertThat(runBlocking(Dispatchers.IO) { graph.database.channels().byId(favourite)?.favourite }).isTrue()
        assertThat(left).isFalse()
    }

    @Test
    fun `Back from the guide's page leads to the row that opened it`() {
        screen.show { AntennaScreen(onLiveTv = {}, onBack = {}) }
        // No programmes came with the stations.
        screen.until("the row") { guide in screen.texts() }
        goTo(guide)
        screen.key(KEYCODE_DPAD_CENTER)
        screen.until("the guide's page") { liveTv !in screen.texts() }
        back()
        screen.until("the tuner's page") { liveTv in screen.texts() }
        screen.until("the highlight") { screen.hasHighlight() }
        assertThat(screen.highlighted()).contains(guide)
    }
}
