/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.content.Context
import android.view.KeyEvent.KEYCODE_3
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_SEARCH
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import android.view.KeyEvent.KEYCODE_INFO
import android.view.KeyEvent.KEYCODE_MENU
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.AppSettings.ChannelLayout
import app.opentv.core.AppSettings.GuidePreviewMode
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

/**
 * The channels of the guide, of the simple list and of the player's own list, in the real app: their menu
 * (issue #173), the way from the last one to the first (issue #174) and their numbers (issue #175).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ChannelRowsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val settings get() = graph.settings
    private val modeAsBefore = settings.appMode.value
    private val layoutAsBefore = settings.channelLayout.value
    private val previewModeAsBefore = settings.guidePreviewMode.value
    private val previewVideoAsBefore = settings.guidePreviewVideo.value
    private var driver: AppDriver? = null
    private val app get() = driver!!

    @Before
    fun setUp() = runBlocking<Unit> {
        settings.lastChannelId = 0
        val database = graph.database
        database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = "http://127.0.0.1:9"))
        database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
        val now = System.currentTimeMillis()
        // More than fit on screen. The last one has no programmes.
        database.programmes().upsertAll(
            (0 until NAMES.lastIndex).map { at ->
                Programme(
                    feedId = 1, epgChannelId = "g$at", startUtcMillis = now - 30 * MINUTE, endUtcMillis = now + 90 * MINUTE,
                    title = "Tides $at", description = null,
                )
            },
        )
        number { null }
    }

    @After
    fun tearDown() {
        driver?.close()
        settings.setAppMode(modeAsBefore)
        settings.setChannelLayout(layoutAsBefore)
        settings.setGuidePreviewMode(previewModeAsBefore)
        settings.setGuidePreviewVideo(previewVideoAsBefore)
        settings.setChannelNumbers(true)
        settings.setGuideGoesRound(false)
        settings.lastChannelId = 0
        runBlocking(Dispatchers.IO) { graph.database.clearAllTables() }
    }

    /** What the provider says about the channels' numbers. */
    private fun number(firstId: Long = 1L, number: (Int) -> Int?) = runBlocking {
        graph.database.channels().upsertAll(
            NAMES.mapIndexed { at, name ->
                Channel(
                    id = firstId + at, sourceId = 1, streamId = "$at", name = name, categoryId = "b", logoUrl = null,
                    epgChannelId = "g$at", number = number(at), streamUrl = "http://127.0.0.1:9/$at", sortIndex = at,
                )
            },
        )
    }

    private fun launch(layout: ChannelLayout, mode: AppMode = AppMode.TV) {
        driver?.close()
        driver = null
        settings.setAppMode(mode)
        settings.setChannelLayout(layout)
        val remote = mode == AppMode.TV
        driver = AppDriver(remote)
        app.waitFor("the channels") { shows("Tides 0") && (!remote || FIRST in app.focused) }
        // As it opens, the guide makes sure for a moment that the remote stays on its first channel.
        app.settle(1_000)
    }

    @Test
    fun `the first channels arriving leave Settings in focus`() {
        runBlocking { graph.database.channels().deleteForSource(1) }
        settings.setAppMode(AppMode.TV)
        settings.setChannelLayout(ChannelLayout.GRID)
        driver = AppDriver(remote = true)
        app.waitFor("an empty provider") { shows("Try again") }
        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Settings", KEYCODE_DPAD_DOWN)

        number { null }
        app.waitFor("the first channel") { shows("Tides 0") }
        app.settle(1_000)
        assertThat(app.focused).contains("Settings")
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("Settings to open") { shows("Providers") }
    }

    @Test
    fun `leaving the first Library filter returns to Library in the rail`() {
        launch(ChannelLayout.GRID)
        repeat(2) { app.press(KEYCODE_DPAD_LEFT) }
        app.reach("Library", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the library") { shows("Films") && shows("TV Shows") }
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).contains("Films")
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).contains("TV Shows")
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the shows filter") { shows("No shows downloaded") }
        app.press(KEYCODE_DPAD_LEFT)
        assertThat(app.focused).contains("Films")
        app.press(KEYCODE_DPAD_LEFT)
        assertThat(app.focused).contains("Library")
        // Leaving the chip row must not select the filter that the remote crossed.
        assertThat(shows("No shows downloaded")).isTrue()
    }

    @Test
    fun `OK on Live TV in the menu leads into the guide`() {
        launch(ChannelLayout.GRID)
        repeat(2) { app.press(KEYCODE_DPAD_LEFT) }
        app.reach("Library", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the library") { !shows("Tides 0") }
        app.settle(1_000)
        if ("Library" !in app.focused) app.press(KEYCODE_DPAD_LEFT)
        app.reach("Live TV", KEYCODE_DPAD_UP)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the first channel to have the remote") { FIRST in app.focused }
    }

    @Test
    fun `Back from the side menu search restores Search beside Library`() {
        launch(ChannelLayout.GRID)
        app.press(KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT)
        app.reach("Library", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("Library") { shows("Films") && shows("TV Shows") }
        backFromSearch()
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).contains("Library")
    }

    @Test
    fun `Back from the side menu search restores Search beside the guide`() {
        launch(ChannelLayout.GRID)
        app.press(KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT)
        backFromSearch()
    }

    @Test
    fun `the remote Search key returns to the guide even after using the side menu search`() {
        launch(ChannelLayout.GRID)
        app.press(KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT)
        backFromSearch()
        app.reach("Live TV", KEYCODE_DPAD_UP)
        app.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT)
        app.waitFor("the guide") { FIRST in app.focused }
        app.press(KEYCODE_SEARCH)
        app.waitFor("Search from the remote") { shows("Type a name") }
        app.press(KEYCODE_BACK)
        app.waitFor("the guide to have the remote") { FIRST in app.focused && !shows("Type a name") }
    }

    private fun backFromSearch() {
        app.reach("Search", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("Search") { shows("Type a name") }
        app.press(KEYCODE_BACK)
        app.waitFor("the side menu") { shows("Library") && !shows("Type a name") }
        app.settle(1_000)
        assertThat(app.focused).contains("Search")
    }

    @Test
    fun `Down follows a focused group when an entry appears above it`() {
        fun addGroup(id: Long, name: String, position: Int) = runBlocking {
            val db = graph.database
            db.categories().upsertAll(listOf(Category(id.toString(), 1, name, StreamKind.LIVE, sortIndex = position)))
            val channel = db.channels().byId(1)!!.copy(
                id = id, streamId = id.toString(), categoryId = id.toString(), name = "$name news",
                streamUrl = "http://127.0.0.1:9/$id", epgChannelId = null,
            )
            db.channels().upsertAll(listOf(channel))
        }

        addGroup(401, "Weather", 1)
        settings.lastChannelId = 1
        launch(ChannelLayout.GRID)
        app.press(KEYCODE_DPAD_LEFT)
        app.waitFor("Bulletins") { "Bulletins" in app.focused }

        // The same shift as when Sports appears after the programme guide has loaded.
        addGroup(402, "Arts", -1)
        app.waitFor("the new group") { shows("Arts") }
        assertThat(app.focused).contains("Bulletins")
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains("Weather")
    }

    private fun shows(what: String) = app.words.any { what in it }

    /** The channel called [name] as its row has it: the number if there is one, and what else is told. */
    private fun row(name: String) = app.words.first { name in it.split(" | ") && it != name || it == name && !shows("| $name") }

    private val favourites get() = runBlocking { graph.database.channels().favouriteUrls().map { NAMES[it.substringAfterLast('/').toInt()] } }

    @Test
    fun `cold launch focuses the last channel inside a later group`() {
        runBlocking {
            graph.database.categories().upsertAll(listOf(Category("z", 1, "World sport", StreamKind.LIVE)))
            graph.database.channels().upsertAll(
                listOf("First match", "Final match").mapIndexed { index, name ->
                    Channel(
                        id = 501L + index, sourceId = 1, streamId = "match$index", name = name,
                        categoryId = "z", logoUrl = null, epgChannelId = null, number = null,
                        streamUrl = "http://127.0.0.1:9/match$index", sortIndex = 501 + index,
                    )
                },
            )
        }
        settings.setAppMode(AppMode.TV)
        settings.setChannelLayout(ChannelLayout.GRID)
        settings.lastChannelId = 502L
        driver = AppDriver(true)
        app.waitFor("the last match in World sport") { "Final match" in app.focused }
        app.settle(1000)
        assertThat(app.focused).contains("Final match")
        assertThat(shows("First match")).isTrue()
        assertThat(shows("Tides 0")).isFalse()
    }

    // ---- The menu of a channel ----

    /** Up to 0.17.2 the menu that this key opened was shut to the remote. */
    private fun theMenuKeyWorks(layout: ChannelLayout) {
        launch(layout)
        for ((key, channel) in listOf(KEYCODE_MENU to "Quay", KEYCODE_INFO to "Lighthouse")) {
            app.press(KEYCODE_DPAD_DOWN, key)
            assertThat(app.focused).contains("Watch")
            // It is the first entry. There is nothing above it for the highlight to get lost in.
            app.press(KEYCODE_DPAD_UP)
            assertThat(app.focused).contains("Watch")
            app.press(KEYCODE_DPAD_DOWN)
            assertThat(app.focused).isEqualTo("Favourite")
            app.press(KEYCODE_DPAD_CENTER)
            app.waitFor("$channel as a favourite") { channel in favourites }
            assertThat(app.focused).contains(channel)
        }
        app.press(KEYCODE_MENU, KEYCODE_BACK)
        assertThat(app.focused).contains("Lighthouse")
    }

    @Test
    fun `the remote's menu key opens a menu that can be used, in the grid`() = theMenuKeyWorks(ChannelLayout.GRID)

    @Test
    fun `the remote's menu key opens a menu that can be used, in the list`() = theMenuKeyWorks(ChannelLayout.LIST)

    private fun aHeldOkWorks(layout: ChannelLayout) {
        launch(layout)
        // Let go of at once, or not before the first entry has the highlight: that chooses nothing.
        for ((channel, until) in listOf<Pair<String, () -> Boolean>>("Quay" to { true }, "Lighthouse" to { "Watch" in app.focused })) {
            app.press(KEYCODE_DPAD_DOWN)
            app.hold(KEYCODE_DPAD_CENTER, until)
            app.waitFor("the first entry") { "Watch" in app.focused }
            app.settle(1_000)
            assertThat(shows("Guide times are wrong")).isTrue()
            // The next press does.
            app.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER)
            app.waitFor("$channel as a favourite") { channel in favourites }
            assertThat(app.focused).contains(channel)
        }
    }

    @Test
    fun `a held OK opens the menu and starts nothing, in the grid`() = aHeldOkWorks(ChannelLayout.GRID)

    @Test
    fun `a held OK opens the menu and starts nothing, in the list`() = aHeldOkWorks(ChannelLayout.LIST)

    // ---- From the last channel to the first ----

    private fun separatePresses(layout: ChannelLayout) {
        launch(layout)
        // Both arrows have a key-up. The second can arrive inside the held-arrow interval.
        app.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, settleMillis = 40)
        app.waitFor("third channel") { NAMES[2] in app.focused }
        app.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_UP, settleMillis = 40)
        app.waitFor("first channel") { FIRST in app.focused }
    }

    @Test
    fun `two quick presses move two rows in the grid`() = separatePresses(ChannelLayout.GRID)

    @Test
    fun `two quick presses move two rows in the list`() = separatePresses(ChannelLayout.LIST)

    private fun theListHasTwoEnds(layout: ChannelLayout) {
        launch(layout)
        app.reach(LAST, KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains(LAST)
        app.reach(FIRST, KEYCODE_DPAD_UP)
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).isEqualTo(ABOVE)
    }

    @Test
    fun `the guide ends at its last channel, in the grid`() = theListHasTwoEnds(ChannelLayout.GRID)

    @Test
    fun `the guide ends at its last channel, in the list`() = theListHasTwoEnds(ChannelLayout.LIST)

    private fun theListGoesRound(layout: ChannelLayout) {
        settings.setGuideGoesRound(true)
        launch(layout)
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).contains(LAST)
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).contains(NAMES[NAMES.lastIndex - 1])

        // Held down, the key stops at the end. It takes a press of its own to go on.
        app.hold(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains(LAST)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains(FIRST)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains(NAMES[1])
    }

    @Test
    fun `switched on, the guide goes round, in the grid`() = theListGoesRound(ChannelLayout.GRID)

    @Test
    fun `switched on, the guide goes round, in the list`() = theListGoesRound(ChannelLayout.LIST)

    @Test
    fun `what is above the guide can still be reached, in the grid`() {
        settings.setGuideGoesRound(true)
        launch(ChannelLayout.GRID)
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).contains("Tides 0")
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).isEqualTo(ABOVE)

        // A channel without programmes has nothing beside it.
        app.press(KEYCODE_DPAD_DOWN)
        app.reach(FIRST, KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).isEqualTo(ABOVE)
    }

    @Test
    fun `what is above the guide can still be reached, in the list`() {
        settings.setGuideGoesRound(true)
        launch(ChannelLayout.LIST)
        app.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).isEqualTo(ABOVE)
        // Whoever does as the settings say, and presses Up as well, is not sent back.
        app.press(KEYCODE_DPAD_UP)
        assertThat(NAMES.none { it in app.focused }).isTrue()
    }

    // ---- The preview's Watch card ----

    private fun watchPreview(mode: GuidePreviewMode, video: Boolean, lastChannel: Long, expected: Long) {
        // Playback diagnostics outlive the catalogue, so these streams must not share other tests' channel ids.
        runBlocking { graph.database.channels().deleteForSource(1) }
        number(firstId = PREVIEW_FIRST_ID) { null }
        settings.setGuidePreviewMode(mode)
        settings.setGuidePreviewVideo(video)
        settings.lastChannelId = if (lastChannel == 0L) 0L else PREVIEW_FIRST_ID + lastChannel - 1
        launch(ChannelLayout.LIST)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains("Quay")
        app.tap("Watch")
        app.waitFor("the player") { !shows("Tides 1") }
        assertThat(settings.lastChannelId).isEqualTo(PREVIEW_FIRST_ID + expected - 1)
    }

    @Test
    fun `Watch opens the last watched preview rather than the highlighted list channel`() =
        watchPreview(GuidePreviewMode.CURRENT_CHANNEL, video = true, lastChannel = 1, expected = 1)

    @Test
    fun `Watch follows the highlighted channel when that is the preview mode`() =
        watchPreview(GuidePreviewMode.HIGHLIGHTED_CHANNEL, video = true, lastChannel = 1, expected = 2)

    @Test
    fun `Watch opens the highlighted channel when preview video is off`() =
        watchPreview(GuidePreviewMode.CURRENT_CHANNEL, video = false, lastChannel = 1, expected = 2)

    @Test
    fun `Watch follows the highlight before any channel has been watched`() =
        watchPreview(GuidePreviewMode.CURRENT_CHANNEL, video = true, lastChannel = 0, expected = 2)

    // ---- The numbers ----

    private fun numbersInFront(vararg expected: String?) = expected.forEachIndexed { at, number ->
        val name = NAMES[at]
        assertThat(row(name).substringBefore(name)).isEqualTo(number?.let { "$it | " }.orEmpty())
    }

    @Test
    fun `channels without numbers are counted`() {
        for (layout in listOf(ChannelLayout.GRID, ChannelLayout.LIST)) {
            launch(layout)
            numbersInFront("1", "2", "3")
            app.reach(LAST, KEYCODE_DPAD_DOWN)
            assertThat(app.focused).startsWith("${NAMES.size} | $LAST")
        }
    }

    @Test
    fun `a provider's own numbers are the ones to be seen`() {
        number { 100 + it }
        for (layout in listOf(ChannelLayout.GRID, ChannelLayout.LIST)) {
            launch(layout)
            numbersInFront("100", "101", "102")
        }
    }

    /** With a few numbers of its own a list isn't counted: 2 could mean two channels then. */
    @Test
    fun `a list with some numbers has just those`() {
        number { at -> 7.takeIf { at == 1 } }
        launch(ChannelLayout.GRID)
        numbersInFront(null, "7", null)
    }

    @Test
    fun `switched off, there are no numbers`() {
        settings.setChannelNumbers(false)
        for (own in listOf(false, true)) {
            number { at -> at.takeIf { own } }
            for (layout in listOf(ChannelLayout.GRID, ChannelLayout.LIST)) {
                launch(layout)
                numbersInFront(null, null, null)
            }
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-xhdpi")
    fun `a phone has the same numbers`() {
        launch(ChannelLayout.LIST, AppMode.PHONE)
        numbersInFront("1", "2", "3")
        settings.setChannelNumbers(false)
        app.settle()
        numbersInFront(null, null, null)
    }

    @Test
    fun `the number to be seen is the one to be typed`() {
        launch(ChannelLayout.LIST)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the player") { !shows("Tides 1") }
        app.press(KEYCODE_3)
        app.waitFor("the third channel") { shows(NAMES[2]) }
        assertThat(app.words).contains("3")
    }

    // ---- The list that Left opens while a channel is on ----

    /** Watches the first channel and opens the player's own list of channels. */
    private fun openThePlayersList() {
        launch(ChannelLayout.LIST)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the player") { !shows("Tides 1") }
        app.press(KEYCODE_DPAD_LEFT)
        app.waitFor("the player's list") { FIRST in app.focused }
        assertThat(shows("Channels")).isTrue()
    }

    @Test
    fun `the player's list has two ends`() {
        openThePlayersList()
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).contains(FIRST)
        app.reach(LAST, KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains(LAST)
    }

    @Test
    fun `switched on, the player's list goes round like the guide`() {
        settings.setGuideGoesRound(true)
        openThePlayersList()
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).contains(LAST)
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).contains(NAMES[NAMES.lastIndex - 1])

        // Held down, the key stops at the end. It takes a press of its own to go on.
        app.hold(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains(LAST)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains(FIRST)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains(NAMES[1])
    }

    @Test
    fun `the channel watched before keeps its place on top of the player's list`() {
        settings.setGuideGoesRound(true)
        openThePlayersList()
        app.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER)
        app.waitFor("the third channel") { !shows("Channels") }
        app.press(KEYCODE_BACK, KEYCODE_DPAD_LEFT)
        app.waitFor("the player's list") { NAMES[2] in app.focused }

        app.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_UP)
        assertThat(app.focused).isEqualTo("1 | $FIRST")
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).isEqualTo("Last | $FIRST")
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).contains(LAST)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).isEqualTo("1 | $FIRST")
    }

    // ---- The switches ----

    @Test
    fun `both are in the settings`() {
        launch(ChannelLayout.GRID)
        app.press(KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT)
        app.reach("Settings", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.reach("Display & playback", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.reach("Channel numbers", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        assertThat(settings.channelNumbers.value).isFalse()
        app.reach("Jump from the last channel to the first", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        assertThat(settings.guideGoesRound.value).isTrue()

        // They take effect at once.
        app.press(KEYCODE_BACK, KEYCODE_BACK)
        app.waitFor("the guide") { FIRST in app.focused }
        numbersInFront(null, null, null)
        app.settle(1_000)
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).contains(LAST)
    }

    private companion object {
        val NAMES = listOf("Harbour", "Quay", "Lighthouse", "Pier", "Ferry", "Buoy", "Anchor", "Slipway", "Dune", "Cove", "Reef", "Jetty")
        val FIRST = NAMES.first()
        val LAST = NAMES.last()

        /** Where the remote gets to from the guide, to the buttons above it. */
        const val ABOVE = "Next day"
        const val MINUTE = 60_000L
        const val PREVIEW_FIRST_ID = 182_001L
    }
}
