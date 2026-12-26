/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.trakt.forgetOtherTests
import app.opentv.ui.ChannelsViewModel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The lock on a channel (#126), when providers have that channel more than once. Up to 0.17.2 it went on the
 * copies in the category it was locked from, and the one next door played without the PIN.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class LockEveryCopyTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(app)
    private val settings get() = graph.settings

    private val playlists = mutableMapOf(
        "/one.m3u" to playlist(
            "Kids" to "Lantern Tales HD", "Everything" to "Lantern Tales HD", "Everything" to "Lantern Tales FHD", "Everything" to "Quay News HD",
        ),
        "/two.m3u" to playlist("Children" to "UK| LANTERN TALES HD", "Children" to "Lantern Songs HD"),
    )
    private val server = FakeHttpServer { Response(200, playlists.getValue(it.path), "audio/x-mpegurl") }

    /** Every entry has an address of its own. */
    private fun playlist(vararg channels: Pair<String, String>) = channels.withIndex().joinToString("\n", "#EXTM3U\n") { (at, entry) ->
        "#EXTINF:-1 group-title=\"${entry.first}\",${entry.second}\nhttp://streams.invalid/$at.ts"
    }

    @Before
    fun setUp() = runBlocking<Unit> {
        newDevice()
        listOf("one", "two").forEach { graph.database.sources().insert(Source(name = it, kind = SourceKind.M3U, url = "${server.url}/$it.m3u")) }
        refresh(1_000)
        settings.setPin("2468")
    }

    @After
    fun tearDown() {
        newDevice()
        server.close()
    }

    private fun newDevice() {
        ServiceLocator.resetForTests()
        forgetOtherTests()
        app.deleteDatabase("opentv.db")
        app.deleteSharedPreferences("opentv_settings")
    }

    private suspend fun refresh(now: Long) = graph.database.sources().enabled().forEach { graph.catalogRepository.sync(it, now) }

    private suspend fun channels(): List<Channel> = graph.database.channels().allForMatching()

    private suspend fun names() = graph.database.sources().enabled().associate { it.id to it.name }

    /** The copies that ask for the PIN, as `provider/category number/name`. */
    private suspend fun locked(): List<String> {
        val providers = names()
        val categories = graph.catalogRepository.everyLiveCategory().associate { (it.sourceId to it.id) to it.name }
        return channels().filter(settings::needsPin).map { "${providers[it.sourceId]}/${categories[it.sourceId to it.categoryId]}/${it.name}" }
    }

    /** What the lock beside the row in [category] of provider [source] does in the channel manager. */
    private suspend fun lock(source: String, category: String, name: String, locked: Boolean) {
        val manager = ChannelsViewModel(app)
        val onScreen = CoroutineScope(Dispatchers.Default)
        onScreen.launch { manager.managerCategoryGroups.collect {} }
        onScreen.launch { manager.managerRows.collect {} }
        try {
            manager.selectManagerSource(names().entries.single { it.value == source }.key)
            val group = waitFor("$category of $source") { manager.managerCategoryGroups.value.singleOrNull { it.label == category } }
            manager.selectManagerCategory(group.key)
            val row = waitFor(name) { manager.managerRows.value.firstOrNull { name in it.shownName } }
            manager.setRowLocked(row, locked)
        } finally {
            onScreen.cancel()
            manager.viewModelScope.cancel()
        }
        // The other copies are looked up first.
        runCatching { waitFor("the others") { settings.lockedChannels.value.takeIf { it.size == if (locked) EVERY_COPY.size else 0 } } }
    }

    /** What [found] finds sooner or later. The view model works on the main thread, which is this one. */
    private fun <T : Any> waitFor(what: String, found: () -> T?): T {
        val deadline = System.nanoTime() + PATIENCE_NANOS
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            found()?.let { return it }
            check(System.nanoTime() < deadline) { "Waited in vain for $what" }
            Thread.sleep(5)
        }
    }

    @Test
    fun `a lock goes on every copy, and off every copy`() = runBlocking<Unit> {
        lock("one", "Kids", "Lantern Tales", locked = true)
        assertThat(locked()).containsExactlyElementsIn(EVERY_COPY)
        lock("two", "Children", "LANTERN TALES", locked = false)
        assertThat(locked()).isEmpty()
        assertThat(settings.lockedChannels.value).isEmpty()
    }

    @Test
    fun `also in the provider's own list, where each has a row of its own`() = runBlocking<Unit> {
        settings.setPlaylistMode(AppSettings.PlaylistMode.ORIGINAL)
        lock("one", "Kids", "Lantern Tales", locked = true)
        assertThat(locked()).containsExactlyElementsIn(EVERY_COPY)
    }

    @Test
    fun `a lock from before gets the copies that it left out`() = runBlocking<Unit> {
        settings.setChannelsLocked(channels().filter { it.name == "Lantern Tales HD" }.take(1), locked = true)
        assertThat(locked()).hasSize(1)
        refresh(2_000)
        assertThat(locked()).containsExactlyElementsIn(EVERY_COPY)
    }

    @Test
    fun `and so does a copy that the provider adds one day`() = runBlocking<Unit> {
        lock("one", "Kids", "Lantern Tales", locked = true)
        playlists["/two.m3u"] = playlist("Children" to "UK| LANTERN TALES HD", "Children" to "Lantern Songs HD", "New" to "Lantern Tales 4K")
        refresh(2_000)
        assertThat(locked()).containsExactlyElementsIn(EVERY_COPY + "two/New/Lantern Tales 4K")
    }

    private companion object {
        const val PATIENCE_NANOS = 3_000_000_000

        val EVERY_COPY = listOf(
            "one/Kids/Lantern Tales HD", "one/Everything/Lantern Tales HD", "one/Everything/Lantern Tales FHD", "two/Children/UK| LANTERN TALES HD",
        )
    }
}
