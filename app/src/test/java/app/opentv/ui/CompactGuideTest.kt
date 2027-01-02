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
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.AppSettings.ChannelLayout
import app.opentv.core.GuideAppearance
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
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

/** "Compact guide" in the real app (issue #162), with a remote and by touch. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class CompactGuideTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val settings get() = graph.settings
    private val appearanceAsBefore = settings.guideAppearance.value
    private val modeAsBefore = settings.appMode.value
    private val layoutAsBefore = settings.channelLayout.value
    private var driver: AppDriver? = null
    private val app get() = driver!!

    @Before
    fun setUp() = runBlocking<Unit> {
        settings.lastChannelId = 0
        val database = graph.database
        database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = "http://127.0.0.1:9"))
        database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
        database.channels().upsertAll(
            listOf("Harbour", "Quay", "Lighthouse", "Pier").mapIndexed { at, name ->
                Channel(
                    id = at + 1L, sourceId = 1, streamId = "$at", name = name, categoryId = "b", logoUrl = null,
                    epgChannelId = "g$at", number = at + 1, streamUrl = "http://127.0.0.1:9/$at", sortIndex = at,
                )
            },
        )
        val now = System.currentTimeMillis()
        database.programmes().upsertAll(
            (0..3).flatMap { channel ->
                listOf(
                    programme(channel, now - 30 * MINUTE, now + 40 * MINUTE, "Tides $channel", LONG),
                    programme(channel, now + 40 * MINUTE, now + 90 * MINUTE, "Nets $channel", "How a net is mended."),
                )
            },
        )
    }

    @After
    fun tearDown() {
        driver?.close()
        settings.setGuideAppearance(appearanceAsBefore)
        settings.setAppMode(modeAsBefore)
        settings.setChannelLayout(layoutAsBefore)
        settings.setCompactGuide(false)
        settings.lastChannelId = 0
        runBlocking(Dispatchers.IO) { graph.database.clearAllTables() }
    }

    private fun programme(channel: Int, from: Long, until: Long, title: String, about: String) = Programme(
        feedId = 1, epgChannelId = "g$channel", startUtcMillis = from, endUtcMillis = until, title = title, description = about,
    )

    private fun launch(mode: AppMode, compact: Boolean, layout: ChannelLayout = ChannelLayout.GRID) {
        driver?.close()
        driver = null
        settings.setAppMode(mode)
        settings.setChannelLayout(layout)
        settings.setCompactGuide(compact)
        val remote = mode == AppMode.TV
        driver = AppDriver(remote)
        app.waitFor("the guide") { shows("Tides 0") && (!remote || "Harbour" in app.focused) }
        // As it opens, the guide makes sure for a moment that the remote stays on its first channel.
        app.settle(1_000)
    }

    private fun shows(what: String) = app.words.any { what in it }

    /** Where the programme after this one is told, with its time. (There is a "Next day" button as well.) */
    private val nextLines get() = app.words.filter { Regex("""Next \d\d:\d\d""") in it }

    /** Settings is in the side menu and nowhere else. */
    private val menuInSight get() = app.inSight("Settings")

    /** Once the remote is in the guide the side menu slides away, which takes a moment. */
    private fun waitForTheMenuToGo() = app.waitFor("the side menu to go") { !menuInSight }

    // ---- A television ----

    @Test
    @Config(qualifiers = TELEVISION)
    fun `showing more hours narrows programmes without shrinking the rows or losing focus`() {
        settings.setGuideAppearance(GuideAppearance(hours = 2))
        launch(AppMode.TV, compact = true)
        val width = app.size("Nets 1").width
        val row = app.size("1 | Harbour")
        settings.setGuideAppearance(GuideAppearance(hours = 4, logos = false, twoLines = false, highlight = false))
        app.waitFor("the narrower programme") { app.size("Nets 1").width < width }
        assertThat(app.size("1 | Harbour")).isEqualTo(row)
        app.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).contains("Nets 0")
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `switched off, the guide is as it was`() {
        assertThat(settings.compactGuide.value).isFalse()
        launch(AppMode.TV, compact = false)
        assertThat(menuInSight).isTrue()
        // The pane has the channel's name, and what is next.
        assertThat(app.words).contains("Harbour")
        assertThat(nextLines.single()).contains("Nets 0")
        assertThat(app.size("1 | Harbour").height).isEqualTo(64 * XHDPI)
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `lower rows, and a pane that leaves its height to the description`() {
        launch(AppMode.TV, compact = false)
        val twoLines = app.size("Strand 1.").height

        launch(AppMode.TV, compact = true)
        assertThat(app.size("1 | Harbour").height).isEqualTo(37 * XHDPI)
        assertThat(app.words).doesNotContain("Harbour")
        assertThat(nextLines).isEmpty()
        assertThat(app.size("Strand 1.").height).isAtLeast(twoLines * 5 / 2)
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `the side menu is in sight for as long as the remote is at the left`() {
        launch(AppMode.TV, compact = true)
        assertThat(menuInSight).isFalse()

        // The categories, with the menu's icons beside them.
        app.press(KEYCODE_DPAD_LEFT)
        assertThat(app.focused).isEqualTo("Bulletins")
        assertThat(menuInSight).isTrue()
        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Settings", KEYCODE_DPAD_DOWN)
        assertThat(menuInSight).isTrue()
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(menuInSight).isTrue()
        app.reach("Harbour", KEYCODE_DPAD_RIGHT)
        assertThat(menuInSight).isFalse()

        // Past the video, straight into the menu.
        app.press(KEYCODE_DPAD_UP)
        app.reach("Watch", KEYCODE_DPAD_LEFT)
        assertThat(menuInSight).isFalse()
        app.press(KEYCODE_DPAD_LEFT)
        assertThat(app.focused).isEqualTo("Live TV")
        assertThat(menuInSight).isTrue()
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).contains("Harbour")
        assertThat(menuInSight).isFalse()
    }

    /** Where every key leads, Back included, with the switch off and on. */
    private fun sameWayWithARemote(layout: ChannelLayout) {
        fun walk(compact: Boolean): List<String> {
            launch(AppMode.TV, compact, layout)
            return ROUND.map { key ->
                app.press(key)
                "$key: ${app.focused}, ${app.closed}"
            }
        }
        val asBefore = walk(compact = false)
        // It does go somewhere: the categories, the menu, the video, the channels.
        for (place in listOf("Bulletins", "Movies", "Watch", "Quay")) assertThat(asBefore.any { place in it }).isTrue()
        assertThat(walk(compact = true)).isEqualTo(asBefore)
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `the remote goes the way it always has, in the grid`() = sameWayWithARemote(ChannelLayout.GRID)

    @Test
    @Config(qualifiers = TELEVISION)
    fun `the remote goes the way it always has, in the list`() = sameWayWithARemote(ChannelLayout.LIST)

    @Test
    @Config(qualifiers = TELEVISION)
    fun `a row of the list has what is on and what is next beside the name`() {
        launch(AppMode.TV, compact = true, ChannelLayout.LIST)
        val row = app.words.single { "Quay" in it }
        assertThat(row).containsMatch("2 \\| Quay \\| \\d\\d:\\d\\d  Tides 1 \\| Next \\d\\d:\\d\\d Nets 1")
        assertThat(app.size("Quay").height).isEqualTo(37 * XHDPI)
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `the other pages keep the side menu in sight`() {
        launch(AppMode.TV, compact = true)
        app.press(KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT)
        app.reach("Movies", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the page of movies") { !shows("Tides 0") }
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(menuInSight).isTrue()

        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Live TV", KEYCODE_DPAD_UP)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the guide") { shows("Tides 0") }
        app.reach("Harbour", KEYCODE_DPAD_RIGHT)
        waitForTheMenuToGo()
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `the switch is in the settings, which know how many channels fit`() {
        launch(AppMode.TV, compact = false)
        app.press(KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT)
        app.reach("Settings", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.reach("Display & playback", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the page") { shows("Channels that fit on screen: 4") }

        app.reach("Compact guide", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        assertThat(settings.compactGuide.value).isTrue()
        assertThat(shows("Channels that fit on screen: 8")).isTrue()

        app.press(KEYCODE_BACK, KEYCODE_BACK)
        app.waitFor("the guide") { "Harbour" in app.focused }
        assertThat(app.size("1 | Harbour").height).isEqualTo(37 * XHDPI)
        waitForTheMenuToGo()
    }

    // ---- By touch ----

    @Test
    @Config(qualifiers = TABLET)
    fun `on a tablet a button beside the title brings the side menu and takes it away`() {
        launch(AppMode.PHONE, compact = true)
        assertThat(app.size("1 | Harbour").height).isEqualTo(37 * XHDPI)
        assertThat(menuInSight).isFalse()
        app.tap("Side menu")
        assertThat(menuInSight).isTrue()
        app.tap("Side menu")
        assertThat(menuInSight).isFalse()

        app.tap("Side menu")
        app.tap("Movies")
        app.waitFor("the page of movies") { !shows("Tides 0") }
        assertThat(menuInSight).isTrue()
    }

    @Test
    @Config(qualifiers = TABLET)
    fun `switched off, a tablet has its side menu and no button for it`() {
        launch(AppMode.PHONE, compact = false)
        assertThat(menuInSight).isTrue()
        assertThat(shows("Side menu")).isFalse()
        assertThat(app.size("1 | Harbour").height).isEqualTo(64 * XHDPI)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun `a phone held upright stays as it is`() {
        launch(AppMode.PHONE, compact = false)
        val words = app.words
        val row = app.size("Quay")
        launch(AppMode.PHONE, compact = true)
        assertThat(app.words).isEqualTo(words)
        assertThat(app.size("Quay")).isEqualTo(row)
    }

    private companion object {
        const val TELEVISION = "w960dp-h540dp-land-television-xhdpi"
        const val TABLET = "w1280dp-h800dp-land-xhdpi"
        const val PHONE = "w411dp-h891dp-port-xhdpi"

        /** Pixels to a dp on all three. */
        const val XHDPI = 2
        const val MINUTE = 60_000L

        /** Forty lines on any screen. */
        val LONG = (1..40).joinToString("\n") { "Strand $it." }

        /** Through the categories, the menu, the buttons above the guide and the video, and out with Back. */
        val ROUND = listOf(
            KEYCODE_DPAD_DOWN, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_LEFT,
            KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_UP, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT,
            KEYCODE_DPAD_UP, KEYCODE_DPAD_UP, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT,
            KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_LEFT, KEYCODE_BACK, KEYCODE_BACK, KEYCODE_BACK,
        )
    }
}
