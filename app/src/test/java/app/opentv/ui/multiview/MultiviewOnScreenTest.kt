/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.multiview

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_CHANNEL_DOWN
import android.view.KeyEvent.KEYCODE_CHANNEL_UP
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_MENU
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.ServiceLocator
import app.opentv.data.antenna.ANTENNA_ID
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.multiview.InsetCorner
import app.opentv.multiview.MultiviewLayout
import app.opentv.multiview.MultiviewState
import app.opentv.multiview.MultiviewStore
import app.opentv.player.PlaybackQueue
import app.opentv.radio.FakeStation
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Where the pictures of Multiview are, and that the remote goes from one to the other the way they lie. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class MultiviewOnScreenTest {
    @get:Rule val screen = ComposeScreen()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val store get() = MultiviewStore.get(context)
    private val server = FakeStation()
    private val names = listOf("Harbour", "Quay", "Pier")

    @Before
    fun setUp() = runBlocking<Unit> {
        ServiceLocator.resetForTests()
        FakeStation.addDecoder()
        graph.settings.markMultiviewPhoneNoticeSeen()
        graph.database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = server.url))
        graph.database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
        graph.database.channels().upsertAll(
            names.mapIndexed { at, name ->
                Channel(
                    id = at + 1L, sourceId = 1, streamId = "$at", name = name, categoryId = "b", logoUrl = null,
                    epgChannelId = null, number = at + 1, streamUrl = "${server.url}/$at", sortIndex = at,
                )
            },
        )
    }

    @After
    fun tearDown() {
        screen.show {}
        server.close()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        store.saveLast(MultiviewState.EMPTY)
        ServiceLocator.resetForTests()
    }

    private fun open(layout: MultiviewLayout): List<Rect> {
        val shown = names.take(layout.capacity)
        store.saveLast(MultiviewState(List(shown.size) { it + 1L }, layout, focused = 0))
        screen.show { MultiviewScreen(onOpenChannel = {}, onBack = {}) }
        screen.until("a picture for each of $shown") { screen.texts().containsAll(shown) }
        return shown.map(screen::bounds)
    }

    private fun check() {
        val (big, upper, lower) = open(MultiviewLayout.ONE_PLUS_TWO)
        for (small in listOf(upper, lower)) assertWithMessage("the large one is on the left").that(big.right).isLessThan(small.left)
        assertThat(upper.bottom).isLessThan(lower.top)

        // The highlighted one has the sound, and a loudspeaker in front of its name, which moves the name.
        screen.key(KEYCODE_DPAD_RIGHT)
        assertThat(screen.bounds("Quay")).isNotEqualTo(upper)
        screen.key(KEYCODE_DPAD_LEFT)
        assertThat(screen.bounds("Quay")).isEqualTo(upper)
        assertThat(screen.bounds("Harbour")).isEqualTo(big)
    }

    @Test
    fun `Menu on an empty screen opens the channel picker`() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        store.saveLast(MultiviewState.EMPTY)
        screen.show { MultiviewScreen(onOpenChannel = {}, onBack = {}) }
        screen.key(KEYCODE_MENU)
        assertThat(screen.texts()).contains("Choose a channel")
        // The list comes later than the window, and a remote starts on its first channel all the same.
        screen.until("the highlight on the first channel") { screen.highlighted() == listOf("1  Harbour") }
    }

    @Test
    fun `the channel keys pass over the channels of a TV tuner, which can't be a picture here`() = runBlocking<Unit> {
        graph.database.sources().insert(Source(id = ANTENNA_ID, name = "TV tuner", kind = SourceKind.M3U, url = ""))
        graph.database.channels().upsertAll(
            listOf("Aerial One", "Aerial Two").mapIndexed { at, name ->
                Channel(
                    id = 90L + at, sourceId = ANTENNA_ID, streamId = "$at", name = name, categoryId = null, logoUrl = null,
                    epgChannelId = null, number = 90 + at, streamUrl = "", sortIndex = at,
                )
            },
        )
        assertThat(graph.catalogRepository.listedChannels().map { it.name }).containsAtLeast("Aerial One", "Aerial Two")
        open(MultiviewLayout.SIDE_BY_SIDE)
        for (key in listOf(KEYCODE_CHANNEL_UP, KEYCODE_CHANNEL_UP, KEYCODE_CHANNEL_DOWN, KEYCODE_CHANNEL_DOWN)) {
            val before = store.last().channelIds
            screen.key(key)
            screen.until("another channel") { store.last().channelIds != before }
            assertThat(store.last().channelIds).hasSize(2)
            assertWithMessage("the other picture stays").that(store.last().channelIds[1]).isEqualTo(before[1])
        }
    }

    /** The list has each channel once, by its best copy. What is on may be another one, as the viewer or the app has chosen it. */
    @Test
    fun `the channel keys go on from where the viewer is in the list, also with another copy of the channel`() = runBlocking<Unit> {
        val channels = graph.database.channels()
        val copies = (1L..5L).map { at ->
            val name = "Channel ${('A' + at.toInt() - 1)}"
            Channel(
                id = 20 + at, sourceId = 1, streamId = "c$at", name = name, categoryId = "b", logoUrl = null, epgChannelId = null,
                number = 20 + at.toInt(), streamUrl = "${server.url}/c$at", sortIndex = 20 + at.toInt(), groupKey = name, qualityRank = 3,
            )
        }
        channels.upsertAll(copies + copies[2].copy(id = 43, streamId = "c3sd", qualityRank = 1))
        fun after(key: Int, onScreen: Long): Long {
            store.saveLast(MultiviewState(listOf(onScreen, 1L), MultiviewLayout.SIDE_BY_SIDE))
            screen.show {}
            screen.show { MultiviewScreen(onOpenChannel = {}, onBack = {}) }
            screen.until("the pictures") { "Harbour" in screen.texts() && screen.texts().any { it.startsWith("Channel") || it == "Quay" } }
            screen.key(key)
            screen.until("another channel") { store.last().channelIds.first() != onScreen }
            return store.last().channelIds.first()
        }
        try {
            PlaybackQueue.items = copies.map { PlaybackQueue.Item(it.id, it.name, null) }
            assertThat(after(KEYCODE_CHANNEL_UP, onScreen = 43)).isEqualTo(24)
            assertThat(after(KEYCODE_CHANNEL_DOWN, onScreen = 43)).isEqualTo(22)
            // One that isn't in that list: from its place among all channels, and not from the start of the other list.
            assertThat(after(KEYCODE_CHANNEL_UP, onScreen = 2)).isEqualTo(3)
            assertThat(after(KEYCODE_CHANNEL_DOWN, onScreen = 21)).isEqualTo(25)
        } finally {
            PlaybackQueue.items = emptyList()
        }
    }

    @Test
    fun `a picture for which the PIN is missing says so`() = runBlocking<Unit> {
        graph.settings.setPin("1234")
        graph.settings.setChannelsLocked(listOf(graph.database.channels().byId(2)!!), locked = true)
        open(MultiviewLayout.SIDE_BY_SIDE)
        screen.until("the reason") { "Quay is locked" in screen.texts() }
        assertThat(screen.texts()).doesNotContain("Harbour is locked")
    }

    @Test
    fun `without a picture, the remote goes from one button to the other`() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        store.save("Sport", MultiviewState(listOf(1, 2), MultiviewLayout.STACKED))
        store.saveLast(MultiviewState.EMPTY)
        screen.show { MultiviewScreen(onOpenChannel = {}, onBack = {}) }
        screen.until("a highlight") { screen.highlighted() == listOf("Add channel") }
        screen.key(KEYCODE_DPAD_RIGHT)
        assertThat(screen.highlighted()).containsExactly("Saved multiviews")
        screen.key(KEYCODE_DPAD_CENTER)
        screen.until("the saved one") { screen.highlighted() == listOf("Sport") }
        screen.key(KEYCODE_DPAD_CENTER)
        screen.until("the pictures") { screen.texts().containsAll(listOf("Harbour", "Quay")) }
        assertThat(store.last().layout).isEqualTo(MultiviewLayout.STACKED)
        store.delete("Sport")
    }

    @Test
    fun `Arrange starts from the shape that is on, also from the smaller picture`() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        open(MultiviewLayout.LEFT_60)
        screen.key(KEYCODE_DPAD_RIGHT)
        screen.key(KEYCODE_MENU)
        screen.until("the shapes") { screen.highlighted().isNotEmpty() }
        assertThat(screen.highlighted()).containsExactly("60 / 40")
        screen.key(KEYCODE_DPAD_RIGHT)
        assertThat(screen.highlighted()).containsExactly("40 / 60")
        screen.key(KEYCODE_DPAD_CENTER)
        assertThat(store.last().layout).isEqualTo(MultiviewLayout.RIGHT_60)
    }

    @Test
    fun `the large picture is on the left and the small ones on the right`() = check()

    @Test
    fun `what the remote's buttons do is said as the screen opens, and not again with every step`() {
        fun help() = screen.texts().filter { "Hold OK" in it }
        graph.settings.setAppMode(AppMode.TV)
        store.saveLast(MultiviewState(listOf(1, 2), MultiviewLayout.PIP_SMALL))
        screen.show { MultiviewScreen(onOpenChannel = {}, onBack = {}) }
        assertThat(help()).hasSize(1)
        screen.until("the help goes by itself", seconds = 15) { help().isEmpty() }
        screen.key(KEYCODE_DPAD_RIGHT)
        assertThat(help()).isEmpty()

        // The small picture is the one it is on now. Menu moves it and says how; Back leaves it where it was.
        screen.key(KEYCODE_MENU)
        assertThat(screen.texts().filter { "Move PiP" in it }).hasSize(1)
        repeat(3) { screen.key(KEYCODE_DPAD_LEFT) }
        screen.key(KEYCODE_BACK)
        assertThat(store.last().position).isNull()
        screen.key(KEYCODE_MENU)
        repeat(3) { screen.key(KEYCODE_DPAD_LEFT) }
        screen.key(KEYCODE_DPAD_CENTER)
        assertThat(store.last().position).isNotNull()
        assertThat(screen.texts().filter { "Move PiP" in it }).isEmpty()
    }

    /** With real letters. Danish needs two lines for "same size", Vietnamese has no shorter words for it either. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the layouts' names fit under their drawings in every language`() {
        val folders = File("src/main/res").list().orEmpty().filter { it == "values" || File("src/main/res/$it/strings.xml").exists() }
        assertThat(folders.size).isAtLeast(32)
        for (folder in folders) {
            val language = folder.removePrefix("values").removePrefix("-").replace("-r", "-").ifEmpty { "en" }
            val there = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
            for ((shown, layout) in listOf(1L..2L to MultiviewLayout.STACKED, 1L..3L to MultiviewLayout.THREE_EQUAL, 1L..4L to MultiviewLayout.GRID_2X2)) {
                screen.show {
                    CompositionLocalProvider(LocalContext provides context.createConfigurationContext(there), LocalConfiguration provides there) {
                        LayoutChoices(MultiviewState(shown.toList(), layout, focused = 0), remote = true, onChoose = {}, onDismiss = {})
                    }
                }
                assertWithMessage("$language, $layout, of ${screen.texts()}").that(screen.cutOff()).isEmpty()
            }
        }
    }

    @Test
    fun `Down goes from the name to Save, and what was saved comes back as it was`() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        graph.settings.setAppMode(AppMode.TV)
        open(MultiviewLayout.PIP_SMALL)
        screen.key(KEYCODE_DPAD_RIGHT)
        screen.key(KEYCODE_MENU)
        repeat(3) { screen.key(KEYCODE_DPAD_LEFT) }
        screen.key(KEYCODE_DPAD_CENTER)
        val shown = store.last()
        assertThat(shown.position).isNotNull()

        screen.key(KEYCODE_DPAD_CENTER)
        screen.until("the menu") { screen.highlighted().isNotEmpty() }
        repeat(MOST_ENTRIES) { if (screen.highlighted() != listOf("Save this multiview")) screen.key(KEYCODE_DPAD_DOWN) }
        screen.key(KEYCODE_DPAD_CENTER)
        screen.until("the name") { screen.hasHighlight() }
        screen.key(KEYCODE_DPAD_DOWN)
        assertThat(screen.highlighted()).containsExactly("Save")
        screen.key(KEYCODE_DPAD_CENTER)
        val saved = store.saved.value.single()
        store.delete(saved.name)
        assertThat(saved.snapshot.toState()).isEqualTo(shown)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    fun `a finger drags the small picture out of the way, and a phone isn't told about a remote`() {
        graph.settings.setAppMode(AppMode.PHONE)
        val (_, small) = open(MultiviewLayout.PIP_SMALL)
        assertThat(screen.texts().filter { "OK" in it }).isEmpty()

        val window = screen.activity.window.decorView
        screen.touch(small.center, Offset(0f, window.height.toFloat()))
        assertThat(screen.bounds("Quay").left).isLessThan(window.width * 0.1f)
        assertThat(screen.bounds("Quay").top).isGreaterThan(window.height * 0.8f)
        assertThat(store.last().corner).isEqualTo(InsetCorner.BOTTOM_LEFT)
        assertWithMessage("the large picture keeps the highlight and the sound").that(store.last().focused).isEqualTo(0)

        // A touch on the picture that has the sound opens its menu. One beside the menu closes it, one on it doesn't.
        screen.touch(Offset(window.width * 0.4f, window.height * 0.3f))
        assertThat(screen.texts()).contains("Arrange")
        assertThat(screen.texts().filter { it.startsWith("Hold") || it == "Move PiP" }).isEmpty()
        screen.touch(screen.bounds("Arrange").run { Offset(right - 2f, bottom + 4f) })
        assertThat(screen.texts()).contains("Arrange")
        screen.touch(Offset(20f, 20f))
        assertThat(screen.texts()).doesNotContain("Arrange")
    }

    @Test
    @Config(qualifiers = "ar-ldrtl-w960dp-h540dp-land-television-xhdpi")
    fun `they are in the same place in Arabic, where the screen is a mirror image otherwise`() = check()

    private companion object {
        /** More than any of the menus has. */
        const val MOST_ENTRIES = 16
    }
}
