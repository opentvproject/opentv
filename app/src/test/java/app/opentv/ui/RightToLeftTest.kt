/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import androidx.test.core.app.ApplicationProvider
import app.opentv.R
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.AppSettings.ChannelLayout
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.testing.AppDriver
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Arabic and Persian, where the screen is the mirror image of what it is in the other languages, and languages
 * with many letters for "Live TV". In the real app on a television, with a remote.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class RightToLeftTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val settings get() = graph.settings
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
                    programme(channel, now - 30 * MINUTE, now + 40 * MINUTE, "Tides $channel"),
                    programme(channel, now + 40 * MINUTE, now + 90 * MINUTE, "Nets $channel"),
                )
            },
        )
    }

    @After
    fun tearDown() {
        driver?.close()
        settings.setAppMode(modeAsBefore)
        settings.setChannelLayout(layoutAsBefore)
        settings.lastChannelId = 0
        runBlocking(Dispatchers.IO) { graph.database.clearAllTables() }
        ServiceLocator.resetForTests()
    }

    private fun programme(channel: Int, from: Long, until: Long, title: String) = Programme(
        feedId = 1, epgChannelId = "g$channel", startUtcMillis = from, endUtcMillis = until, title = title,
    )

    private fun launch(language: String, layout: ChannelLayout) {
        driver?.close()
        driver = null
        RuntimeEnvironment.setQualifiers("$language-w960dp-h540dp-land-television-xhdpi")
        settings.setAppMode(AppMode.TV)
        settings.setChannelLayout(layout)
        driver = AppDriver(remote = true)
        app.waitFor("the guide") { app.words.any { "Tides 0" in it } && "Harbour" in app.focused }
        assertThat(app.words).contains(words(language).first())
        // As it opens, the guide makes sure for a moment that the remote stays on its first channel.
        app.settle(1_000)
    }

    private fun texts(language: String): Resources {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        return context.createConfigurationContext(configuration).resources
    }

    private fun words(language: String): List<String> = WORDS.map(texts(language)::getString)

    /** What the remote is on after each key of [ROUND], in English. */
    private fun walk(language: String, layout: ChannelLayout, turned: Boolean): List<String> {
        launch(language, layout)
        val english = words(language).zip(words("en")).toMap()
        return ROUND.map { key ->
            app.press(
                when {
                    turned && key == KEYCODE_DPAD_LEFT -> KEYCODE_DPAD_RIGHT
                    turned && key == KEYCODE_DPAD_RIGHT -> KEYCODE_DPAD_LEFT
                    else -> key
                },
            )
            // Of a channel its number and its name. A row of the simple list goes on to say what is on.
            app.focused.split(" | ").take(2).joinToString(" | ") { english[it] ?: it }
        }
    }

    /** With LEFT for RIGHT, and RIGHT for LEFT, the remote gets everywhere it gets to in English. */
    private fun sameWayMirrored(layout: ChannelLayout) {
        val asEverywhere = walk("en", layout, turned = false)
        // It does go somewhere: a programme, the categories, the side menu, the video.
        val places = listOf("Bulletins", "My Views", "Watch") + if (layout == ChannelLayout.GRID) listOf("Nets 1") else emptyList()
        for (place in places) assertThat(asEverywhere.any { place in it }).isTrue()
        assertThat(walk("ar", layout, turned = true)).isEqualTo(asEverywhere)
    }

    @Test
    fun `Right from the first Library filter returns to its side menu button in Arabic`() {
        launch("ar", ChannelLayout.GRID)
        val labels = texts("ar")
        val library = labels.getString(R.string.nav_library)
        val films = labels.getString(R.string.library_films)
        app.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT)
        app.reach(library, KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the Library filters") { app.words.any { films in it } }
        app.press(KEYCODE_DPAD_LEFT)
        assertThat(app.focused).contains(films)
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).contains(library)
    }

    /** The categories are on the right there, and the programmes, with the buttons above them, on the left. */
    @Test
    fun `texts that say where something is say it the way the screen is in Arabic and Persian`() {
        for (language in listOf("ar", "fa")) {
            val texts = texts(language)
            val left = texts.getString(R.string.buttons_left)
            val right = texts.getString(R.string.buttons_right)
            for ((text, side, other) in listOf(
                Triple(R.string.settings_guide_goes_round_subtitle, left, right),
                Triple(R.string.channels_manager_pick_category, right, left),
                Triple(R.string.settings_compact_guide_subtitle, right, left),
            )) {
                assertWithMessage(language).that(texts.getString(text)).contains(side)
                assertWithMessage(language).that(texts.getString(text)).doesNotContain(other)
            }
        }
    }

    @Test
    fun `in Arabic the way through the grid is the mirror image`() = sameWayMirrored(ChannelLayout.GRID)

    @Test
    fun `in Arabic the way through the simple list is the mirror image`() = sameWayMirrored(ChannelLayout.LIST)

    /**
     * Up to 0.17.3 the list of categories was laid out in no width at all while it was shut. With one letter to
     * a line, "Truyền hình trực tiếp" above it took all the height there is, and the app closed as the list opened.
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the categories open whatever Live TV is called`() {
        for ((language, key) in listOf("vi" to KEYCODE_DPAD_LEFT, "it" to KEYCODE_DPAD_LEFT, "ar" to KEYCODE_DPAD_RIGHT, "fa" to KEYCODE_DPAD_RIGHT)) {
            launch(language, ChannelLayout.GRID)
            val heading = words(language).first()
            val shut = app.size(heading)
            app.press(key)
            assertThat(app.focused).isEqualTo("Bulletins")
            app.settle(1_000)
            assertThat(shut).isEqualTo(app.size(heading))
        }
    }

    private companion object {
        const val MINUTE = 60_000L

        /** From a channel through its programmes and back, to the categories, the side menu, the buttons above the guide and the video. */
        val ROUND = listOf(
            KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT,
            KEYCODE_DPAD_LEFT, KEYCODE_DPAD_UP, KEYCODE_DPAD_RIGHT,
            KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT,
            KEYCODE_DPAD_UP, KEYCODE_DPAD_UP, KEYCODE_DPAD_UP, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT,
        )

        /** What the app itself has to say on the way. */
        val WORDS = listOf(
            R.string.nav_live_tv, R.string.nav_my_view, R.string.nav_movies, R.string.nav_shows, R.string.nav_library, R.string.nav_search,
            R.string.nav_settings, R.string.guide_all_channels, R.string.guide_watch_label, R.string.guide_next_day, R.string.guide_prev_day,
        )
    }
}
