/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.testing.ComposeScreen
import app.opentv.ui.channels.SearchScreen
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "Include hidden" on the Search page (#145) has room on every width, and is one thing to press. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w360dp-h740dp")
class SearchHeaderTest {

    @get:Rule
    val screen = ComposeScreen()

    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())

    @Before
    fun setUp() = settings.setSearchIncludeHidden(false)

    // The settings object outlives the test.
    @After
    fun tearDown() = settings.setSearchIncludeHidden(false)

    private fun open() = screen.show {
        SearchScreen(onPlayChannel = {}, onOpenMovie = {}, onOpenSeries = {}, onBack = {})
    }

    @Test
    fun `on a phone it has a line of its own`() {
        open()
        assertThat(screen.bounds(BOX).top).isAtLeast(screen.bounds("Done").bottom)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `on a phone on its side it is above what is found`() {
        open()
        assertThat(screen.bounds(BOX).top).isAtLeast(screen.bounds("Done").bottom)
        assertThat(screen.bounds(BOX).bottom).isAtMost(screen.bounds("Start typing to search channels, movies and shows.").top)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun `on a television it is beside Done, above the keyboard`() {
        open()
        assertThat(screen.bounds(BOX).right).isAtMost(screen.bounds("Done").left)
        assertThat(screen.bounds(BOX).center.y).isWithin(8f).of(screen.bounds("Done").center.y)
    }

    @Test
    fun `it is ticked and unticked by pressing it, and is still so the next time`() {
        open()
        assertThat(screen.ticked(BOX)).isFalse()
        screen.press(BOX)
        assertThat(screen.ticked(BOX)).isTrue()
        assertThat(settings.searchIncludeHidden.value).isTrue()
        open()
        assertThat(screen.ticked(BOX)).isTrue()
        screen.press(BOX)
        assertThat(settings.searchIncludeHidden.value).isFalse()
    }

    private companion object {
        const val BOX = "Include hidden"
    }
}
