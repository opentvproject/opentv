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
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.work.SyncWorker
import app.opentv.testing.ComposeScreen
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.trakt.forgetOtherTests
import app.opentv.ui.SourcesViewModel
import app.opentv.ui.VodViewModel
import app.opentv.ui.onboarding.AddSourceScreen
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A backup without logins brings its providers back switched off, "until you type their login". So typing it has
 * to be all there is to do: the provider goes on, and what the backup has for it comes along. A provider that
 * somebody switched off themselves stays off, whatever is changed about it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w411dp-h891dp")
class LoginAfterRestoreTest {

    @get:Rule val screen = ComposeScreen()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(app)
    private lateinit var form: SourcesViewModel
    private lateinit var films: VodViewModel
    private var closed = false

    /** The provider can't say at the moment what films it has. */
    private var filmsDown = false

    /** To whoever has a login the provider gives four channels and a film, or a playlist of the channels. */
    private val server = FakeHttpServer { request ->
        val known = request.query["username"] in listOf("ada", "ben") && request.query["password"] == "right"
        when (request.path) {
            "/player_api.php" -> when (request.query["action"].takeIf { known }) {
                "get_live_categories" -> Response(200, """[{"category_id":"1","category_name":"TV"}]""")
                "get_live_streams" -> Response(200, CHANNELS.withIndex().joinToString(",", "[", "]") { (i, name) ->
                    """{"num":$i,"name":"$name","stream_id":${100 + i},"category_id":"1"}"""
                })
                "get_vod_categories" -> Response(200, """[{"category_id":"7","category_name":"Films"}]""")
                "get_vod_streams" ->
                    if (filmsDown) Response(500, "")
                    else Response(200, """[{"stream_id":11,"name":"Harbour Lights","category_id":"7","container_extension":"mp4"}]""")
                "get_series_categories", "get_series" -> Response(200, "[]")
                else -> Response(200, """{"user_info":{"auth":${if (known) 1 else 0},"status":"Active"},"server_info":{}}""")
            }
            "/get.php" ->
                if (!known) Response(403, "")
                else Response(200, CHANNELS.joinToString("\n", "#EXTM3U\n") { "#EXTINF:-1 group-title=\"TV\",$it\nhttp://streams.invalid/$it.ts" }, "audio/x-mpegurl")
            else -> Response(404, "")
        }
    }

    private val panel get() = Source(name = NAME, kind = SourceKind.XTREAM, url = server.url, username = "ada", password = "right")
    private val playlist get() = Source(name = NAME, kind = SourceKind.M3U, url = "${server.url}/get.php?username=ada&password=right&type=m3u_plus")

    @Before
    fun setUp() = otherDevice()

    @After
    fun tearDown() {
        if (::form.isInitialized) form.viewModelScope.cancel()
        if (::films.isInitialized) films.viewModelScope.cancel()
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
        File(app.noBackupFilesDir, "backup_pending.json").delete()
    }

    private suspend fun provider(name: String = NAME): Source =
        graph.database.sources().observeAll().first().single { it.name == name }

    private suspend fun channels(): List<Channel> = graph.database.channels().forSource(provider().id)

    /** The favourites that have a place, from first to last. */
    private suspend fun favourites(): List<String> {
        val starred = channels().filter { it.favourite }.associate { it.id to it.name }
        return graph.settings.favouriteOrder.value.mapNotNull(starred::get)
    }

    private fun favouriteFilms(): Int = runBlocking { graph.catalogRepository.favouriteMovieUrls().size }

    private suspend fun load(source: Source) {
        graph.sourceRepository.save(source)
        graph.catalogRepository.sync(provider(source.name), 1_000)
    }

    /**
     * On one device [source] gets a favourite film and, unless it is all about [onlyFilms], favourite channels,
     * Weather before News, and a hidden one. Then another device gets a backup of that, without logins.
     */
    private suspend fun restored(source: Source, onlyFilms: Boolean = false) {
        load(source)
        if (!onlyFilms) {
            val ids = channels().associate { it.name to it.id }
            val order = listOf("Weather", "News").map(ids::getValue)
            order.forEach { graph.catalogRepository.setChannelFavourite(it, true) }
            graph.settings.setFavouriteOrder(order)
            graph.catalogRepository.setChannelHidden(ids.getValue("Kids"), true)
        }
        starFilms()
        toOtherDevice()
        assertThat(provider().enabled).isFalse()
        assertThat(channels()).isEmpty()
    }

    private suspend fun starFilms() =
        graph.database.movies().addresses().forEach { graph.catalogRepository.setMovieFavourite(it.id, true) }

    /** What is here goes into a backup without logins, and that to another device, where [there] was done before. */
    private suspend fun toOtherDevice(there: suspend () -> Unit = {}) {
        val backup = BackupCodec.encode(BackupManager.from(app).export(includeCredentials = false))
        otherDevice()
        // So that the provider has another number here.
        graph.database.sources().insert(Source(name = "Dummy", kind = SourceKind.M3U, url = "http://dummy.invalid/a.m3u", enabled = false))
        there()
        BackupManager.from(app).restore(BackupCodec.decode(backup))
        restart()
    }

    /** Settings, Providers, Edit. */
    private suspend fun edit() {
        val id = provider().id
        form = SourcesViewModel(app)
        screen.show { AddSourceScreen(form, onFinished = { closed = true }, editingSourceId = id) }
        screen.until("what is known of the provider") { app.getString(R.string.settings_edit_provider_title) in screen.texts() }
    }

    private fun type(box: Int, text: String) = screen.fill(app.getString(box), text)

    private fun save() = screen.press(app.getString(R.string.onboarding_save_load))

    private suspend fun typeLogin() {
        edit()
        type(R.string.recset_field_username, "ada")
        type(R.string.recset_field_password, "right")
        save()
        screen.until("the channels") { closed }
    }

    private fun openMovies() {
        films = VodViewModel(app)
        films.ensureVodLoaded()
    }

    private suspend fun assertAllIsBack() {
        assertThat(provider().enabled).isTrue()
        assertThat(channels().map { it.name }).containsExactlyElementsIn(CHANNELS)
        assertThat(favourites()).containsExactly("Weather", "News").inOrder()
        assertThat(channels().filter { it.hidden }.map { it.name }).containsExactly("Kids")
    }

    @Test
    fun `with its login typed in, the provider is back with all that the backup has for it`() = runBlocking<Unit> {
        restored(panel)
        typeLogin()
        assertAllIsBack()
        openMovies()
        screen.until("the favourite film") { favouriteFilms() == 1 }
    }

    @Test
    fun `also if that is only a favourite film`() = runBlocking<Unit> {
        restored(panel, onlyFilms = true)
        typeLogin()
        openMovies()
        screen.until("the favourite film") { favouriteFilms() == 1 }
    }

    @Test
    fun `also if the password was wrong at first`() = runBlocking<Unit> {
        restored(panel)
        edit()
        type(R.string.recset_field_username, "ada")
        type(R.string.recset_field_password, "wrong")
        save()
        screen.until("what is wrong") { screen.texts().any { "rejected" in it } }
        assertThat(closed).isFalse()
        type(R.string.recset_field_password, "right")
        save()
        screen.until("the channels") { closed }
        assertAllIsBack()
    }

    @Test
    fun `so is a playlist that had the login in its address`() = runBlocking<Unit> {
        restored(playlist)
        assertThat(provider().url).isEqualTo(server.url)
        edit()
        type(R.string.onboarding_playlist_url, playlist.url)
        save()
        screen.until("the channels") { closed }
        assertAllIsBack()
    }

    @Test
    fun `a favourite film waits until the films can be read`() = runBlocking<Unit> {
        restored(panel)
        typeLogin()
        filmsDown = true
        openMovies()
        films.viewModelScope.launch { films.movieLoadFailure.collect {} }
        screen.until("why there are no films") { films.movieLoadFailure.value != null }
        assertThat(favouriteFilms()).isEqualTo(0)
        filmsDown = false
        films.refreshVod()
        screen.until("the favourite film") { favouriteFilms() == 1 }
    }

    @Test
    fun `without a visit to Movies it comes with the next refresh`() = runBlocking<Unit> {
        restored(panel, onlyFilms = true)
        // One that is over before the login is there changes nothing about that.
        SyncWorker.refreshAll(app)
        typeLogin()
        SyncWorker.refreshAll(app)
        assertThat(favouriteFilms()).isEqualTo(1)
    }

    @Test
    fun `films of a provider that is there don't wait for another one's login`() = runBlocking<Unit> {
        val other = panel.copy(name = "Quay", username = "ben")
        load(panel)
        load(other)
        starFilms()
        toOtherDevice(there = { load(other) })
        assertThat(favouriteFilms()).isEqualTo(1)
        typeLogin()
        openMovies()
        screen.until("the other favourite film") { favouriteFilms() == 2 }
    }

    @Test
    fun `a portal and a media server go on with their login as well`() = runBlocking<Unit> {
        for (source in listOf(
            Source(name = NAME, kind = SourceKind.STALKER, url = "http://portal.invalid/c", macAddress = "00:1A:79:00:00:01"),
            Source(name = NAME, kind = SourceKind.PLEX, url = "http://plex.invalid:32400", authToken = "token", serverId = "harbour"),
        )) {
            otherDevice()
            graph.sourceRepository.save(source)
            toOtherDevice()
            graph.sourceRepository.save(provider().copy(userAgent = "Another"))
            assertThat(provider().enabled).isFalse()
            graph.sourceRepository.save(provider().copy(macAddress = source.macAddress, authToken = source.authToken))
            assertThat(provider().enabled).isTrue()
        }
    }

    @Test
    fun `half a login doesn't switch it on`() = runBlocking<Unit> {
        restored(panel)
        val provider = provider()
        for (half in listOf(
            provider, provider.copy(username = "ada"), provider.copy(password = "right"), provider.copy(username = "ada", password = " "),
        )) {
            graph.sourceRepository.save(half)
            assertThat(provider().enabled).isFalse()
        }
        graph.sourceRepository.save(provider.copy(username = "ada", password = "right"))
        assertThat(provider().enabled).isTrue()
    }

    @Test
    fun `nor does half of a playlist's address`() = runBlocking<Unit> {
        restored(playlist)
        val provider = provider()
        for (half in listOf("", "/", "/get.php?username=ada", "/get.php?username=ada&password=&type=m3u_plus", "/get.php?username=&password=")) {
            graph.sourceRepository.save(provider.copy(url = server.url + half))
            assertThat(provider().enabled).isFalse()
        }
        graph.sourceRepository.save(provider.copy(url = playlist.url))
        assertThat(provider().enabled).isTrue()
    }

    @Test
    fun `one that was off when the backup was made stays off`() = runBlocking<Unit> {
        restored(panel.copy(enabled = false))
        graph.sourceRepository.save(provider().copy(username = "ada", password = "right"))
        assertThat(provider().enabled).isFalse()
    }

    @Test
    fun `one that somebody switched off here stays off`() = runBlocking<Unit> {
        val id = graph.sourceRepository.save(panel.copy(password = "former"))
        graph.catalogRepository.setSourceEnabled(id, false)
        graph.sourceRepository.save(provider().copy(password = "right"))
        assertThat(provider().enabled).isFalse()
    }

    @Test
    fun `also if it had come out of a backup and was on again`() = runBlocking<Unit> {
        restored(panel)
        graph.sourceRepository.save(provider().copy(username = "ada", password = "former"))
        assertThat(provider().enabled).isTrue()
        graph.catalogRepository.setSourceEnabled(provider().id, false)
        graph.sourceRepository.save(provider().copy(password = "right"))
        assertThat(provider().enabled).isFalse()
    }

    private companion object {
        const val NAME = "Harbour"
        val CHANNELS = listOf("News", "Sport", "Weather", "Kids")
    }
}
