/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.testing.ComposeScreen
import app.opentv.testing.FakeHttpServer
import app.opentv.ui.settings.EpgSettingsScreen
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings → TV guide on a small phone, in a language with long words. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "de-w360dp-h2000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EpgSettingsOnPhoneTest {
    @get:Rule val screen = ComposeScreen()
    private val graph get() = ServiceLocator.get(RuntimeEnvironment.getApplication())

    @After
    fun tearDown() = ServiceLocator.resetForTests()

    @Test
    fun `the buttons and the switch of a guide all fit, and are called by its name`() {
        runBlocking {
            graph.database.epgFeeds().insert(EpgFeed(name = "Hafen", url = "http://127.0.0.1:1/g", lastSyncMillis = System.currentTimeMillis()))
        }
        screen.show { EpgSettingsScreen(onBack = {}) }
        screen.until("the guide") { "Hafen" in screen.texts() }

        val places = listOf("Entfernen, Hafen", "Aktualisieren, Hafen", "Hafen").map(screen::boundsOf)
        for (place in places) {
            assertThat(place.width).isAtLeast(48f)
            assertThat(place.right).isAtMost(360f - 32 - 16)
        }
        for ((one, other) in listOf(0 to 1, 0 to 2, 1 to 2)) {
            assertWithMessage("$places").that(places[one].overlaps(places[other])).isFalse()
        }
    }

    @Test
    fun `an address that is in the list already can't be added, and the form says which guide has it`() {
        runBlocking { graph.database.epgFeeds().insert(EpgFeed(name = "Hafen", url = "http://127.0.0.1:1/g")) }
        screen.show { EpgSettingsScreen(onBack = {}) }
        screen.until("the guide") { "Hafen" in screen.texts() }
        screen.press("Eigenen Guide hinzufügen (XMLTV-URL)")
        screen.type("http://127.0.0.1:1/g", box = 1)
        assertThat(screen.texts()).contains("Bereits in der Liste: Hafen")
        assertThat(screen.enabled("Guide hinzufügen")).isFalse()

        screen.type("2", box = 1)
        assertThat(screen.texts()).doesNotContain("Bereits in der Liste: Hafen")
        assertThat(screen.enabled("Guide hinzufügen")).isTrue()
    }

    @Test
    fun `a guide that failed is counted at the top as long as its row says so`() {
        val server = FakeHttpServer {
            FakeHttpServer.Response(200, """<tv><channel id="b"><display-name>Bucht</display-name></channel>
                <programme channel="b" start="20990101000000 +0000" stop="20990101010000 +0000"><title>Ebbe</title></programme></tv>""")
        }
        val fine = runBlocking {
            val db = graph.database
            val source = db.sources().insert(Source(name = "P", kind = SourceKind.M3U, url = "http://127.0.0.1:1/list"))
            db.channels().upsertAll(
                listOf(
                    Channel(
                        sourceId = source, streamId = "1", name = "Bucht", streamUrl = "http://127.0.0.1:1/1", logoUrl = null,
                        categoryId = null, number = null, epgChannelId = null,
                    ),
                ),
            )
            db.epgFeeds().insert(EpgFeed(name = "Hafen", url = "http://127.0.0.1:1/g", lastFailed = true, lastResult = "HTTP 503"))
            db.epgFeeds().insert(EpgFeed(name = "Bucht", url = server.url))
        }
        screen.show { EpgSettingsScreen(onBack = {}) }
        graph.guideUpdates.start(fine)
        screen.until("the count") { "Guide für 1 von 1 Sendern gefunden · 1 Guide fehlgeschlagen" in screen.texts() }
        server.close()
    }
}
