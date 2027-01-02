/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.content.Context
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_CHANNEL_UP
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.radio.FakeStation
import app.opentv.testing.AppDriver
import app.opentv.trakt.forgetOtherTests
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The guide stays on the category that a channel was chosen from, and opens there the next time. So it does when that
 * channel doesn't play and another copy of it has stepped in, out of another category (issue #306).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class CategoryKeptTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val settings get() = graph.settings
    private val controller get() = graph.livePlaybackSession.controller
    private val station = FakeStation()
    private val modeAsBefore = settings.appMode.value
    private var driver: AppDriver? = null
    private val app get() = driver!!

    private fun channel(id: Long, name: String, category: String, quality: Int = 0) = Channel(
        id = id, sourceId = 1, streamId = "$id", name = name, categoryId = category, logoUrl = null,
        // Says that the two in different categories are one station.
        epgChannelId = "${name.lowercase()}.uk",
        number = id.toInt(), streamUrl = "${station.url}/$id", sortIndex = id.toInt(),
        displayName = name, groupKey = name.lowercase(), qualityRank = quality,
    )
    private val morning = channel(1, "Morning", BULLETINS)
    private val quayElsewhere = channel(2, "Quay", BULLETINS)
    private val pier = channel(11, "Pier", COAST)
    private val quay = channel(12, "Quay", COAST, quality = 3)
    private val lighthouse = channel(13, "Lighthouse", COAST)

    @Before
    fun setUp() = runBlocking<Unit> {
        forgetOtherTests()
        ServiceLocator.resetForTests()
        FakeStation.addDecoder()
        settings.setAppMode(AppSettings.AppMode.TV)
        graph.database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = station.url))
        graph.database.categories().upsertAll(
            listOf(
                Category(BULLETINS, 1, "Bulletins", StreamKind.LIVE, sortIndex = 0),
                Category(COAST, 1, "Coast", StreamKind.LIVE, sortIndex = 1),
            ),
        )
        graph.database.channels().upsertAll(listOf(morning, quayElsewhere, pier, quay, lighthouse))
        settings.lastChannelId = pier.id
        station.refuses += mapOf("/${quay.id}" to 404)
    }

    @After
    fun tearDown() {
        driver?.close()
        controller.release()
        station.close()
        settings.setAppMode(modeAsBefore)
        settings.lastChannelId = 0
        ServiceLocator.resetForTests()
        forgetOtherTests()
    }

    private fun start() {
        driver?.close()
        driver = AppDriver(remote = true)
        app.waitFor("the guide") { controller.player.isPlaying && (shows(lighthouse.name) || shows(morning.name)) }
        app.settle()
    }

    private fun shows(what: String) = app.words.any { what in it }
    private fun plays(channel: Channel) = settings.lastChannelId == channel.id && controller.hasPlayed(channel.id) && controller.player.isPlaying

    private fun waitForFullScreen(channel: Channel) {
        app.waitFor("${channel.name} in full screen") { !shows(lighthouse.name) && !shows(morning.name) && plays(channel) }
        app.settle()
    }

    private fun backToTheGuide(highlighted: Channel) {
        // Until then Back only closes what is over the picture.
        app.waitFor("the picture alone") { app.words.isEmpty() }
        app.press(KEYCODE_BACK)
        waitForHighlight(highlighted)
    }

    /** It comes a moment after the list. A key before that doesn't get far: the highlight goes to the channel all the same. */
    private fun waitForHighlight(channel: Channel) {
        app.waitFor("the highlight on ${channel.name}") { channel.name in app.focused }
        app.settle()
    }

    /** The category the guide is on, by a channel that only this one has. */
    private val category get() = when {
        shows(lighthouse.name) && !shows(morning.name) -> COAST
        shows(morning.name) && !shows(lighthouse.name) -> BULLETINS
        else -> "neither: ${app.words}"
    }

    /** From a channel of this category on to the next, which doesn't play, until the copy out of the other one does. */
    private fun watchQuay() {
        start()
        assertThat(category).isEqualTo(COAST)
        waitForHighlight(pier)
        app.press(KEYCODE_DPAD_CENTER)
        waitForFullScreen(pier)
        app.press(KEYCODE_CHANNEL_UP)
        waitForFullScreen(quayElsewhere)
        assertThat("/${quay.id}" in station.paths).isTrue()
    }

    @Test
    fun `the guide is still on it after a copy out of another category has stepped in`() {
        watchQuay()
        backToTheGuide(highlighted = quay)
        assertThat(category).isEqualTo(COAST)
        // The copy plays on in the preview.
        assertThat(plays(quayElsewhere)).isTrue()
    }

    @Test
    fun `the guide opens on it the next time`() {
        watchQuay()
        start()
        assertThat(category).isEqualTo(COAST)
        waitForHighlight(quay)
        assertThat(plays(quayElsewhere)).isTrue()

        // Back puts the copy on once more, which is no new choice.
        app.press(KEYCODE_BACK)
        waitForFullScreen(quayElsewhere)
        backToTheGuide(highlighted = quay)
        assertThat(category).isEqualTo(COAST)
    }

    @Test
    fun `the same channel chosen in the other category leads there`() {
        watchQuay()
        backToTheGuide(highlighted = quay)
        app.press(KEYCODE_DPAD_LEFT)
        app.waitFor("the categories") { "Coast" in app.focused }
        app.press(KEYCODE_DPAD_UP)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the other category") { shows(morning.name) }
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach(quay.name, KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        waitForFullScreen(quayElsewhere)
        start()
        assertThat(category).isEqualTo(BULLETINS)
    }

    @Test
    fun `when the provider has dropped the channel it was chosen by, it goes by the one that is on`() {
        watchQuay()
        graph.database.openHelper.writableDatabase.execSQL("DELETE FROM channels WHERE id = ${quay.id}")
        start()
        assertThat(category).isEqualTo(BULLETINS)
    }

    private companion object {
        const val BULLETINS = "b"
        const val COAST = "c"
    }
}
