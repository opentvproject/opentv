/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.multiview

import android.app.Application
import android.content.Context
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_MENU
import androidx.compose.ui.geometry.Rect
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.multiview.MultiviewLayout
import app.opentv.multiview.MultiviewState
import app.opentv.multiview.MultiviewStore
import app.opentv.radio.FakeStation
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
        store.saveLast(MultiviewState.EMPTY)
        screen.show { MultiviewScreen(onOpenChannel = {}, onBack = {}) }
        screen.key(KEYCODE_MENU)
        assertThat(screen.texts()).contains("Choose a channel")
    }

    @Test
    fun `the large picture is on the left and the small ones on the right`() = check()

    @Test
    @Config(qualifiers = "ar-ldrtl-w960dp-h540dp-land-television-xhdpi")
    fun `they are in the same place in Arabic, where the screen is a mirror image otherwise`() = check()
}
