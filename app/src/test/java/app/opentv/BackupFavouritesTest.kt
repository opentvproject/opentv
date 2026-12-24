/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.opentv.backup.BackupCodec
import app.opentv.backup.BackupManager
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.sync.SyncEngine
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.trakt.forgetOtherTests
import app.opentv.ui.ChannelsViewModel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Favourites on their way to another device, when several playlists have the same channels. Live TV folds
 * those of one name into one row, but the same address can go by another name in the next playlist. Up to
 * 0.16.2 a favourite came back once for each of those, the extra ones below the rest (#155).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class BackupFavouritesTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(app)
    private val engine get() = SyncEngine(graph)

    private val playlists = mapOf(
        "/one.m3u" to playlist("TV" to "News", "TV" to "Sport", "TV" to "Music"),
        "/two.m3u" to playlist("TV" to "News DE", "TV" to "Sport", "TV" to "Weather", "Shops" to "Buy It"),
        "/three.m3u" to playlist("Mixed" to "Nachrichten", "Mixed" to "Sport HD", "Mixed" to "Kids"),
    )
    private val server = FakeHttpServer { Response(200, playlists.getValue(it.path), "audio/x-mpegurl") }

    /** The same address in every playlist for what is the same channel. */
    private fun playlist(vararg channels: Pair<String, String>) = channels.joinToString("\n", "#EXTM3U\n") { (group, name) ->
        val address = when (name) { "News", "News DE", "Nachrichten" -> "news" else -> name.substringBefore(' ').lowercase() }
        "#EXTINF:-1 group-title=\"$group\",$name\nhttp://streams.invalid/$address.ts"
    }

    @Before
    fun setUp() = otherDevice()

    @After
    fun tearDown() {
        otherDevice()
        server.close()
    }

    /** The app closed and opened again, which is how a restore ends. */
    private fun restart() {
        ServiceLocator.resetForTests()
        forgetOtherTests()
    }

    /** A device that the app was never on. */
    private fun otherDevice() {
        restart()
        app.deleteDatabase("opentv.db")
        app.deleteSharedPreferences("opentv_settings")
    }

    private suspend fun add(vararg names: String) = names.forEach { name ->
        val id = graph.database.sources().insert(Source(name = name, kind = SourceKind.M3U, url = "${server.url}/$name.m3u"))
        graph.catalogRepository.sync(graph.database.sources().byId(id)!!, 1_000)
    }

    private suspend fun provider(name: String): Long = graph.database.sources().observeAll().first().single { it.name == name }.id

    /** The rows of Live TV once something is chosen in it. */
    private suspend fun rows(choose: ChannelsViewModel.() -> Unit): List<ChannelsViewModel.Row> {
        val live = ChannelsViewModel(app).apply(choose)
        return try {
            withTimeout(10_000) { live.rows.first { it.isNotEmpty() } }
        } finally {
            live.viewModelScope.cancel()
        }
    }

    private suspend fun favourites(): List<String> = rows { selectFavourites() }.map { it.shownName }

    /** The stars on single channels, as `provider/name`. */
    private suspend fun starred(): List<String> {
        val names = graph.database.sources().observeAll().first().associate { it.id to it.name }
        return graph.database.channels().allForMatching().filter { it.favourite }.map { "${names[it.sourceId]}/${it.name}" }
    }

    /** Stars the first row called [name]. Returns its channels. */
    private suspend fun star(name: String): List<Channel> {
        val row = rows { selectCategory(null) }.first { it.shownName == name }
        row.variants.forEach { graph.catalogRepository.setChannelFavourite(it.id, true) }
        return row.variants
    }

    /** Three playlists, and three favourites in an order that isn't the playlists'. */
    private suspend fun firstDevice() {
        add("one", "two", "three")
        val order = listOf("Weather", "News", "Sport").flatMap { star(it) }
        graph.settings.setFavouriteOrder(order.map { it.id })
        assertThat(favourites()).containsExactly("Weather", "News", "Sport").inOrder()
    }

    private suspend fun backup(): String = BackupCodec.encode(BackupManager.from(app).export(includeCredentials = true))

    /** The backup as the app wrote it up to 0.16.2: what it exchanges with other devices was in there whole. */
    private suspend fun formerBackup(): String =
        BackupCodec.encode(BackupCodec.decode(backup()).copy(vodBundle = engine.encode(engine.gather())))

    /** What came of the favourites when a backup was put back with 0.16.2: all that has the address of one is one. */
    private suspend fun double() {
        val channels = graph.database.channels().allForMatching()
        val addresses = channels.filter { it.favourite }.map { it.streamUrl }.toSet()
        channels.filter { it.streamUrl in addresses }.forEach { graph.catalogRepository.setChannelFavourite(it.id, true) }
        assertThat(favourites()).containsExactly("Weather", "News", "Sport", "Nachrichten", "News DE").inOrder()
    }

    private suspend fun restore(text: String) {
        BackupManager.from(app).restore(BackupCodec.decode(text))
        restart()
    }

    /** A provider that is only there to get into the settings, so that every number is another one than before. */
    private suspend fun newDevice() {
        otherDevice()
        graph.database.sources().insert(Source(name = "Dummy", kind = SourceKind.M3U, url = "http://dummy.invalid/a.m3u", enabled = false))
    }

    @Test
    fun `a favourite comes back once, in its place`() = runBlocking<Unit> {
        firstDevice()
        val before = starred()
        val backup = backup()
        newDevice()
        restore(backup)
        assertThat(favourites()).containsExactly("Weather", "News", "Sport").inOrder()
        assertThat(starred()).containsExactlyElementsIn(before)
    }

    @Test
    fun `also out of a backup from before`() = runBlocking<Unit> {
        firstDevice()
        val before = starred()
        val backup = formerBackup()
        newDevice()
        restore(backup)
        assertThat(favourites()).containsExactly("Weather", "News", "Sport").inOrder()
        assertThat(starred()).containsExactlyElementsIn(before)
    }

    @Test
    fun `with the lists as the providers have them, too`() = runBlocking<Unit> {
        add("one", "two", "three")
        graph.settings.setPlaylistMode(AppSettings.PlaylistMode.ORIGINAL)
        graph.settings.setFavouriteOrder(listOf("Sport", "News").flatMap { star(it) }.map { it.id })
        val before = starred()
        assertThat(before).containsExactly("one/News", "one/Sport")
        val backup = backup()
        newDevice()
        restore(backup)
        assertThat(favourites()).containsExactly("Sport", "News").inOrder()
        assertThat(starred()).containsExactlyElementsIn(before)
    }

    @Test
    fun `the same backup once more changes nothing`() = runBlocking<Unit> {
        firstDevice()
        val backup = backup()
        newDevice()
        restore(backup)
        val before = starred()
        val order = graph.settings.favouriteOrder.value
        restore(backup)
        assertThat(favourites()).containsExactly("Weather", "News", "Sport").inOrder()
        assertThat(starred()).containsExactlyElementsIn(before)
        assertThat(graph.settings.favouriteOrder.value).isEqualTo(order)
        assertThat(graph.database.sources().observeAll().first().map { it.name }).containsExactly("Dummy", "one", "two", "three")
    }

    @Test
    fun `a copy hidden in one list doesn't take the favourite in another away`() = runBlocking<Unit> {
        firstDevice()
        val copy = graph.database.channels().forSource(provider("two")).single { it.name == "News DE" }
        graph.catalogRepository.setChannelHidden(copy.id, true)
        val backup = backup()
        newDevice()
        restore(backup)
        assertThat(favourites()).containsExactly("Weather", "News", "Sport").inOrder()
        val hidden = graph.database.channels().allForMatching().filter { it.hidden }
        assertThat(hidden.map { it.sourceId to it.name }).containsExactly(provider("two") to "News DE")
    }

    @Test
    fun `a category switched off at one provider alone stays off, with the favourites in it`() = runBlocking<Unit> {
        firstDevice()
        star("News DE")
        val two = provider("two")
        graph.settings.setCategoriesOff(listOf("$two|TV", "$two|Shops"), true)
        assertThat(favourites()).containsExactly("News", "Sport").inOrder()
        val backup = backup()
        newDevice()
        restore(backup)
        val now = provider("two")
        assertThat(now).isNotEqualTo(two)
        assertThat(graph.settings.offCategories.value).containsExactly("$now|TV", "$now|Shops")
        assertThat(favourites()).containsExactly("News", "Sport").inOrder()
    }

    @Test
    fun `what is switched off here already stays off as well`() = runBlocking<Unit> {
        firstDevice()
        graph.settings.setCategoriesOff(listOf("${provider("two")}|Shops"), true)
        val backup = backup()
        newDevice()
        add("three", "two")
        graph.settings.setCategoriesOff(listOf("${provider("three")}|Mixed"), true)
        restore(backup)
        assertThat(graph.settings.offCategories.value).containsExactly("${provider("three")}|Mixed", "${provider("two")}|Shops")
    }

    @Test
    fun `what was starred on another device is one favourite here, and there when it comes back`() = runBlocking<Unit> {
        firstDevice()
        val before = starred()
        engine.apply(engine.gather())
        assertThat(starred()).containsExactlyElementsIn(before)
        val theirs = engine.gather()

        otherDevice()
        add("three", "two", "one")
        assertThat(engine.apply(theirs).favourites).isEqualTo(3)
        assertThat(favourites()).containsExactly("Nachrichten", "Sport", "Weather")
        val here = starred()
        assertThat(engine.apply(theirs).favourites).isEqualTo(0)
        assertThat(starred()).containsExactlyElementsIn(here)
    }

    @Test
    fun `of several copies another device's favourite is one that can be seen here`() = runBlocking<Unit> {
        firstDevice()
        val theirs = engine.gather()
        otherDevice()
        add("one", "two", "three")
        graph.settings.setCategoriesOff(listOf("${provider("one")}|TV"), true)
        val copy = graph.database.channels().forSource(provider("two")).single { it.name == "News DE" }
        graph.catalogRepository.setChannelHidden(copy.id, true)
        engine.apply(theirs)
        assertThat(favourites()).containsExactly("Nachrichten", "Sport", "Weather")
    }

    @Test
    fun `favourites that an earlier version has doubled are put right`() = runBlocking<Unit> {
        firstDevice()
        val before = starred()
        val order = graph.settings.favouriteOrder.value
        double()
        graph.catalogRepository.removeDoubledFavourites()
        assertThat(favourites()).containsExactly("Weather", "News", "Sport").inOrder()
        assertThat(starred()).containsExactlyElementsIn(before)
        assertThat(graph.settings.favouriteOrder.value).isEqualTo(order)

        // Once. From now on it is the viewer who wants both.
        star("News DE")
        graph.catalogRepository.removeDoubledFavourites()
        assertThat(favourites()).containsExactly("Weather", "News", "Sport", "News DE").inOrder()
    }

    @Test
    fun `nor do they come back with a backup that has them`() = runBlocking<Unit> {
        firstDevice()
        val before = starred()
        double()
        val backup = backup()
        newDevice()
        // As it does at every start, with nothing to put right yet.
        graph.catalogRepository.removeDoubledFavourites()
        restore(backup)
        graph.catalogRepository.removeDoubledFavourites()
        assertThat(favourites()).containsExactly("Weather", "News", "Sport").inOrder()
        assertThat(starred()).containsExactlyElementsIn(before)
    }

    @Test
    fun `a copy stays where the one with a place can't be seen`() = runBlocking<Unit> {
        firstDevice()
        star("News DE")
        graph.settings.setCategoriesOff(listOf("${provider("one")}|TV"), true)
        assertThat(favourites()).containsExactly("Weather", "Sport", "News DE").inOrder()
        graph.catalogRepository.removeDoubledFavourites()
        assertThat(favourites()).containsExactly("Weather", "Sport", "News DE").inOrder()
    }
}
