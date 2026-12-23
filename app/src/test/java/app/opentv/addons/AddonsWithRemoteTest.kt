/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.addons

import android.app.Application
import android.content.Context
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.testing.AppDriver
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The shows of a Stremio add-on in the real app, on a television with nothing but its remote. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-hdpi-keyshidden-dpad")
class AddonsWithRemoteTest {
    private val graph get() = ServiceLocator.get(ApplicationProvider.getApplicationContext<Context>())
    private val modeAsBefore = graph.settings.appMode.value
    private val addon = FakeAddon(
        """{"id":"t","name":"Tides","types":["series"],"resources":["catalog","meta","stream"],"catalogs":[{"type":"series","id":"top","name":"Popular"}]}""",
    )
    private var driver: AppDriver? = null
    private val app get() = driver!!

    @Before
    fun setUp() = runBlocking<Unit> {
        addon.answers["/catalog/series/top.json"] = (1..6).joinToString(",", """{"metas":[""", "]}") { """{"id":"tt$it","type":"series","name":"Story $it"}""" }
        addon.answers["/meta/series/tt3.json"] = """{"meta":{"id":"tt3","type":"series","name":"Story 3","videos":[
            {"id":"tt3:1:1","season":1,"episode":1,"title":"Fog"},{"id":"tt3:1:2","season":1,"episode":2,"title":"Slack Water"}]}}"""
        addon.answers["/stream/series/tt3%3A1%3A2.json"] = """{"streams":[{"name":"Pier","url":"http://localhost:9/1.mkv"},{"name":"Quay","url":"http://localhost:9/2.mkv"}]}"""
        graph.addons.add(addon.address)
        val database = graph.database
        database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = "http://localhost:9"))
        database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
        database.channels().upsertAll(
            listOf(
                Channel(
                    id = 1, sourceId = 1, streamId = "1", name = "News One", categoryId = "b", logoUrl = null, epgChannelId = null,
                    number = 1, streamUrl = "http://localhost:9/1", sortIndex = 1,
                ),
            ),
        )
        graph.settings.setAppMode(AppSettings.AppMode.TV)
        driver = AppDriver(remote = true)
    }

    @After
    fun tearDown() = runBlocking<Unit> {
        driver?.close()
        graph.settings.setAppMode(modeAsBefore)
        graph.addons.remove(addon.address)
        graph.addons.forgetAllBut(emptySet())
        addon.close()
        withContext(Dispatchers.IO) { graph.database.clearAllTables() }
    }

    private fun shows(what: String) = app.words.any { what in it }

    @Test
    fun `from the list to an episode, its tick and its streams, and back to where one was`() {
        app.waitFor("the Shows tab") { "Shows" in app.words }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Shows", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the add-on's titles") { shows("Story 3") }

        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("Story 3", KEYCODE_DPAD_RIGHT)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the first episode") { "Watch now · S1E1" in app.focused }

        app.reach("Slack Water", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).isEqualTo("Mark as watched")
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the tick") { app.focused == "Mark as not watched" }
        app.press(KEYCODE_DPAD_LEFT)
        assertThat(app.focused).contains("Slack Water")

        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the streams") { shows("Pier") && shows("Quay") }
        assertThat(app.focused).contains("Pier")
        app.press(KEYCODE_BACK)
        app.press(KEYCODE_BACK)
        app.waitFor("the show that was opened") { "Story 3" in app.focused }
    }
}
