/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.content.Context
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.AppSettings.ChannelLayout
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.radio.FakeStation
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

/** "Show the description first" in the real app (issue #152), by touch and with a remote, in all three layouts. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class GuideDescriptionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val settings get() = graph.settings
    private val server = FakeStation()
    private val modeAsBefore = settings.appMode.value
    private val layoutAsBefore = settings.channelLayout.value
    private var driver: AppDriver? = null
    private val app get() = driver!!

    @Before
    fun setUp() = runBlocking<Unit> {
        FakeStation.addDecoder()
        settings.lastChannelId = 0
        val database = graph.database
        database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = server.url))
        database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
        database.channels().upsertAll(listOf("Harbour", "Quay", "Lighthouse", "Pier").mapIndexed { at, name -> channel(at + 1L, name) })
        val now = System.currentTimeMillis()
        database.programmes().upsertAll(
            listOf(
                programme(1, now - 30 * MINUTE, now + 40 * MINUTE, "Tides", SHORT),
                programme(1, now + 40 * MINUTE, now + 90 * MINUTE, "Nets", "How a net is mended."),
                programme(2, now - 10 * MINUTE, now + 60 * MINUTE, "Ropes", LONG),
                programme(3, now - 10 * MINUTE, now + 60 * MINUTE, "Lamps", null),
            ),
        )
    }

    @After
    fun tearDown() {
        driver?.close()
        server.close()
        settings.setAppMode(modeAsBefore)
        settings.setChannelLayout(layoutAsBefore)
        settings.setGuideDescriptionFirst(false)
        settings.lastChannelId = 0
        runBlocking(Dispatchers.IO) { graph.database.clearAllTables() }
    }

    private fun channel(id: Long, name: String) = Channel(
        id = id, sourceId = 1, streamId = "$id", name = name, categoryId = "b", logoUrl = null,
        epgChannelId = "g$id", number = id.toInt(), streamUrl = "${server.url}/$id", sortIndex = id.toInt(),
    )

    private fun programme(channel: Long, from: Long, until: Long, title: String, about: String?) = Programme(
        feedId = 1, epgChannelId = "g$channel", startUtcMillis = from, endUtcMillis = until, title = title, description = about,
    )

    private fun launch(mode: AppSettings.AppMode, layout: ChannelLayout = ChannelLayout.GRID, descriptionFirst: Boolean = true) {
        settings.setAppMode(mode)
        settings.setChannelLayout(layout)
        settings.setGuideDescriptionFirst(descriptionFirst)
        val remote = mode == AppSettings.AppMode.TV
        driver = AppDriver(remote)
        app.waitFor("the guide") { shows("Tides") && (!remote || "Harbour" in app.focused) }
        // As it opens, the guide makes sure for a moment that the remote stays on its first channel.
        app.settle(1_000)
    }

    private fun shows(what: String) = app.words.any { what in it }

    /** The last channel is the one that the player opened on, and 0 as long as none has been played. */
    private fun assertPlays(channel: Long) = app.waitFor("channel $channel to play") { settings.lastChannelId == channel }

    private fun assertNothingPlays() {
        app.settle(1_000)
        assertThat(settings.lastChannelId).isEqualTo(0)
    }

    // ---- A phone held upright: no pane, so the row opens ----

    @Test
    @Config(qualifiers = PHONE)
    fun `on a phone the first tap opens the row and the second plays`() {
        launch(AppSettings.AppMode.PHONE)
        assertThat(shows(SHORT)).isFalse()
        app.tap("Harbour")
        assertThat(app.words.single { SHORT in it }).containsMatch("Harbour.*\\d\\d:\\d\\d–\\d\\d:\\d\\d  Tides.*Nets.*Tap again to play")
        assertNothingPlays()
        app.tap("Harbour")
        assertPlays(1)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun `a tap on another row opens that one instead`() {
        launch(AppSettings.AppMode.PHONE)
        app.tap("Harbour")
        app.tap("Lighthouse")
        assertThat(app.words.single { "Tap again" in it }).contains("Lamps")
        assertThat(shows(SHORT)).isFalse()
        assertNothingPlays()
        app.tap("Harbour")
        assertThat(app.words.single { "Tap again" in it }).contains(SHORT)
        assertNothingPlays()
    }

    @Test
    @Config(qualifiers = PHONE)
    fun `an open row has all of a long description`() {
        launch(AppSettings.AppMode.PHONE)
        app.tap("Quay")
        assertThat(app.words.single { "Tap again" in it }).contains(LONG)
    }

    /** Or the tap would look as if it had done nothing. */
    @Test
    @Config(qualifiers = PHONE)
    fun `a row says so when nothing is known about its channel`() {
        launch(AppSettings.AppMode.PHONE)
        app.tap("Pier")
        assertThat(app.words.single { "Tap again" in it }).contains("No guide information for this channel")
        app.tap("Pier")
        assertPlays(4)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun `switched off, the first tap on a phone plays`() {
        launch(AppSettings.AppMode.PHONE, descriptionFirst = false)
        app.tap("Harbour")
        assertPlays(1)
    }

    // ---- A tablet: the pane describes the highlighted channel ----

    private fun tapsOnTablet(layout: ChannelLayout) {
        launch(AppSettings.AppMode.PHONE, layout)
        assertThat(shows(LONG)).isFalse()
        app.tap("Quay")
        assertThat(shows(LONG)).isTrue()
        assertNothingPlays()
        app.tap("Lighthouse")
        assertThat(shows(LONG)).isFalse()
        assertNothingPlays()
        app.tap("Lighthouse")
        assertPlays(3)
    }

    @Test
    @Config(qualifiers = TABLET)
    fun `on a tablet the first tap fills the pane and the second plays, in the grid`() = tapsOnTablet(ChannelLayout.GRID)

    @Test
    @Config(qualifiers = TABLET)
    fun `on a tablet the first tap fills the pane and the second plays, in the list`() = tapsOnTablet(ChannelLayout.LIST)

    /** The guide opens on the first channel, and the pane has described that all along. */
    @Test
    @Config(qualifiers = TABLET)
    fun `a channel that the pane describes already plays at the first tap`() {
        launch(AppSettings.AppMode.PHONE)
        assertThat(shows(SHORT)).isTrue()
        app.tap("Harbour")
        assertPlays(1)
    }

    @Test
    @Config(qualifiers = TABLET)
    fun `switched off, the first tap on a tablet plays`() {
        launch(AppSettings.AppMode.PHONE, descriptionFirst = false)
        app.tap("Quay")
        assertPlays(2)
    }

    // ---- A television: OK opens the box, with the whole description ----

    private fun okOnTelevision(layout: ChannelLayout) {
        launch(AppSettings.AppMode.TV, layout)
        app.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER)
        assertThat(app.focused).isEqualTo("Watch channel")
        assertThat(app.words).contains(LONG)
        assertNothingPlays()

        // Back is one step, to the channel.
        app.press(KEYCODE_BACK)
        assertThat(shows("Watch channel")).isFalse()
        assertThat(app.focused).contains("Quay")

        app.press(KEYCODE_DPAD_CENTER, KEYCODE_DPAD_CENTER)
        assertPlays(2)
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `on a television OK opens the box and OK again plays, in the grid`() = okOnTelevision(ChannelLayout.GRID)

    @Test
    @Config(qualifiers = TELEVISION)
    fun `on a television OK opens the box and OK again plays, in the list`() = okOnTelevision(ChannelLayout.LIST)

    @Test
    @Config(qualifiers = TELEVISION)
    fun `a channel without a programme plays at the first OK`() {
        launch(AppSettings.AppMode.TV)
        app.reach("Pier", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        assertPlays(4)
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `a held OK still opens the channel's menu`() {
        launch(AppSettings.AppMode.TV)
        app.hold(KEYCODE_DPAD_CENTER)
        app.waitFor("the menu") { shows("Open in external player") }
        assertNothingPlays()
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `switched off, the first OK plays`() {
        launch(AppSettings.AppMode.TV, descriptionFirst = false)
        app.press(KEYCODE_DPAD_CENTER)
        assertPlays(1)
    }

    // ---- The box itself, whatever the setting ----

    @Test
    @Config(qualifiers = TELEVISION)
    fun `a long description can be read to its end with a remote, and the actions stay in reach`() {
        launch(AppSettings.AppMode.TV, descriptionFirst = false)
        app.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).isEqualTo("Ropes")
        app.press(KEYCODE_DPAD_CENTER)
        // The remote starts on the first action, where it always has.
        assertThat(app.focused).contains("Record now")
        assertThat(app.words).contains(LONG)

        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).isEqualTo(LONG)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).isEqualTo(LONG)
        app.reach("Record now", KEYCODE_DPAD_DOWN)
        app.reach("Cancel", KEYCODE_DPAD_DOWN)
        assertNothingPlays()
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `a short description is no stop for the remote`() {
        launch(AppSettings.AppMode.TV, descriptionFirst = false)
        app.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER)
        assertThat(app.words).contains(SHORT)
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).contains("Record now")
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `with many providers for a channel, each has a whole button`() {
        val providers = listOf(1L) + (11L..22L)
        runBlocking {
            // Letters have next to no width here, so it takes many of them to fill a row.
            providers.drop(1).forEach { id ->
                graph.database.sources().insert(Source(id = id, name = "Provider $id".padEnd(200, '.'), kind = SourceKind.M3U, url = server.url))
                graph.database.categories().upsertAll(listOf(Category("b", id, "Bulletins", StreamKind.LIVE)))
            }
            graph.database.channels().upsertAll(
                providers.map { channel(if (it == 1L) 1 else 10 * it, "Harbour").copy(sourceId = it, epgChannelId = "g1", groupKey = "harbour") },
            )
        }
        launch(AppSettings.AppMode.TV)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the providers to record from") { shows("Record from") }
        // In a row there was no room for all of them, and the last ones were tall lines.
        assertThat(providers.drop(1).map { app.size("Provider $it") }.toSet()).hasSize(1)
    }

    private companion object {
        const val TELEVISION = "w960dp-h540dp-land-television-xhdpi"
        const val TABLET = "w1280dp-h800dp-land-xhdpi"
        const val PHONE = "w411dp-h891dp-port-xhdpi"
        const val MINUTE = 60_000L
        const val SHORT = "Why the sea comes and goes."

        /** Forty lines on any screen. */
        val LONG = (1..40).joinToString("\n") { "Strand $it." }
    }
}
