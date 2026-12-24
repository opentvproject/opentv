/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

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
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.testing.AppDriver
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings → TV guide in the real app, on a television with nothing but its remote. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-hdpi-keyshidden-dpad")
class GuideUpdatesWithRemoteTest {
    private val graph get() = ServiceLocator.get(ApplicationProvider.getApplicationContext<Context>())
    private val modeAsBefore = graph.settings.appMode.value
    private val release = CountDownLatch(1)
    private val server = FakeHttpServer {
        // It begins to answer, and leaves it at that.
        FakeHttpServer.Response(body = "<tv>".toByteArray(), stream = { release.await(60, TimeUnit.SECONDS) })
    }
    private var driver: AppDriver? = null
    private val app get() = driver!!

    @Before
    fun setUp() = runBlocking<Unit> {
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
        val recently = System.currentTimeMillis()
        // First in the list, before the guides that come with the app.
        database.epgFeeds().insert(
            EpgFeed(name = "Harbour guide", url = server.url, builtIn = true, lastSyncMillis = recently, programmeCount = 12_400, channelCount = 270),
        )
        graph.settings.setAppMode(AppSettings.AppMode.TV)
        driver = AppDriver(remote = true)
    }

    @After
    fun tearDown() = runBlocking<Unit> {
        release.countDown()
        driver?.close()
        graph.settings.setAppMode(modeAsBefore)
        server.close()
        withContext(Dispatchers.IO) { graph.database.clearAllTables() }
        ServiceLocator.resetForTests()
    }

    // The words on the buttons, and what a screen reader says.
    private val update = "Update | Update, Harbour guide"
    private val cancel = "Cancel | Cancel, Harbour guide"

    private fun shows(what: String) = app.words.any { what in it }

    @Test
    fun `the remote stays on the button while it turns into Cancel and back`() {
        app.waitFor("the menu") { "Settings" in app.words }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Settings", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.reach("TV guide", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the guide") { shows("12,400 programmes, 270 channels") }

        app.reach("12 h", KEYCODE_DPAD_RIGHT)
        app.press(KEYCODE_DPAD_DOWN)
        if (app.focused != update) app.press(KEYCODE_DPAD_LEFT)
        assertThat(app.focused).isEqualTo(update)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the way to stop it") { app.focused == cancel }
        app.waitFor("the line at the top") { "Updating Harbour guide" in app.words }
        app.waitFor("the row, as nothing has come yet") { shows("Connecting…") }

        // It carries on without the page, and the page knows when it is back.
        app.press(KEYCODE_BACK)
        app.waitFor("the page to go") { !shows("Harbour guide") }
        app.reach("TV guide", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the page, still busy") { "Updating Harbour guide" in app.words && cancel in app.words }

        app.reach("12 h", KEYCODE_DPAD_RIGHT)
        app.press(KEYCODE_DPAD_DOWN)
        if (app.focused != cancel) app.press(KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the button as it was") { app.focused == update }
        app.waitFor("the last update that was finished") { shows("12,400 programmes, 270 channels") }
    }
}
