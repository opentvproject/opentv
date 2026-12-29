/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.trakt.forgetOtherTests
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class OwnSecretsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val graph get() = ServiceLocator.get(app)

    @Before
    fun setUp() = forgetOtherTests()

    /** The settings as well: on GitHub every test after this one runs in the same process. */
    @After
    fun tearDown() {
        ServiceLocator.resetForTests()
        forgetOtherTests()
    }

    @Test
    fun `whatever the viewer has typed in is known, and what comes with the app isn't theirs`() = runBlocking<Unit> {
        graph.database.sources().insert(
            Source(
                name = "Ada's Telly", kind = SourceKind.XTREAM, url = "http://tvserver:8080", username = "ada", password = "s3cret",
                epgUrl = "https://guide.example.com/xmltv.php?username=lovelace&password=byron",
            ),
        )
        graph.database.sources().insert(
            Source(name = "Portal", kind = SourceKind.STALKER, url = "http://portal.example.com/c", macAddress = "00:1A:79:12:34:56", enabled = false),
        )
        graph.database.epgFeeds().insert(EpgFeed(name = "Mine", url = "https://me:mine@feeds.example.org/guide.xml.gz"))
        graph.database.epgFeeds().insert(EpgFeed(name = "Built in", url = "https://epg.example.net/uk.xml", builtIn = true))
        graph.settings.setSmbConfig(host = "nas", share = "films", folder = "", user = "charles", password = "engine")
        graph.settings.setNfs(graph.settings.nfs.value.copy(host = "192.168.1.9", export = "/volume1/ada"))

        val secrets = graph.ownSecrets()
        assertThat(secrets).containsAtLeast(
            "Ada's Telly", "tvserver", "ada", "s3cret", "guide.example.com", "lovelace", "byron",
            "Portal", "portal.example.com", "00:1A:79:12:34:56",
            "feeds.example.org", "me", "mine", "nas", "charles", "engine", "192.168.1.9", "/volume1/ada",
        )
        assertThat(secrets).doesNotContain("epg.example.net")
        assertThat(secrets).doesNotContain("")
    }

    @Test
    fun `an address that isn't one does no harm`() = runBlocking<Unit> {
        graph.database.sources().insert(Source(name = "Odd", kind = SourceKind.M3U, url = "mailto:ada", epgUrl = "%%%"))
        graph.database.sources().insert(Source(name = "File", kind = SourceKind.M3U, url = "content://files/list.m3u"))
        assertThat(graph.ownSecrets()).containsAtLeast("Odd", "File")
        assertThat(AppSettings.get(app).smbPassword.value).isEmpty()
    }
}
