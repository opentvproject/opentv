/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.servers
import app.opentv.testing.ComposeScreen
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.trakt.forgetOtherTests
import app.opentv.ui.onboarding.AddSourceScreen
import app.opentv.ui.settings.ProvidersScreen
import com.google.common.truth.Truth.assertThat
import java.net.ServerSocket
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Several servers for one login are typed into the one field there is for it (#303). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w411dp-h1600dp")
class SeveralServersFormTest {

    @get:Rule val screen = ComposeScreen()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(app)
    private val form by lazy { SourcesViewModel(app) }

    private val up = FakeHttpServer { request ->
        when (request.query["action"]) {
            null -> Response(200, """{"user_info":{"auth":1,"status":"Active"},"server_info":{}}""")
            "get_live_categories" -> Response(200, """[{"category_id":"1","category_name":"TV"}]""")
            "get_live_streams" -> Response(200, """[{"num":1,"name":"Harbour News","stream_id":5,"category_id":"1"}]""")
            else -> Response(200, "[]")
        }
    }

    /** An address that nobody listens at. */
    private val down = ServerSocket(0).use { "http://127.0.0.1:${it.localPort}" }

    @Before
    fun setUp() = otherDevice()

    @After
    fun tearDown() {
        form.viewModelScope.cancel()
        otherDevice()
        up.close()
    }

    private fun otherDevice() {
        ServiceLocator.resetForTests()
        forgetOtherTests()
        app.deleteDatabase("opentv.db")
        app.deleteSharedPreferences("opentv_settings")
    }

    private fun fill(box: Int, text: String) = screen.fill(app.getString(box), text)

    private fun provider(): Source = runBlocking { graph.database.sources().observeAll().first().single() }

    @Test
    fun `a provider whose first server is down is added all the same`() = runBlocking<Unit> {
        var closed = false
        screen.show { AddSourceScreen(form, onFinished = { closed = true }) }
        fill(R.string.onboarding_server_address, "$down,\n${up.url}")
        fill(R.string.recset_field_username, "ann")
        fill(R.string.recset_field_password, "x")
        assertThat(screen.written()).contains("$down, ${up.url}")
        screen.press(app.getString(R.string.onboarding_save_load))
        screen.until("the channels") { closed }

        assertThat(provider().servers).containsExactly(down, up.url).inOrder()
        // Whichever of them it came from, it is stored under the first.
        assertThat(graph.database.channels().forSource(provider().id).map { it.streamUrl }).containsExactly("$down/live/ann/x/5.m3u8")
    }

    @Test
    fun `they can be read and changed there, and the list says how many there are`() {
        val id = runBlocking {
            graph.sourceRepository.save(Source(name = "Quay", kind = SourceKind.XTREAM, url = "$down ${up.url}", username = "ann", password = "x"))
        }
        var editing = false
        screen.show {
            if (editing) AddSourceScreen(form, onFinished = {}, editingSourceId = id)
            else ProvidersScreen(onAddSource = {}, onEditSource = {}, onBack = {}, viewModel = form)
        }
        screen.until("the provider") { "Quay" in screen.texts() }
        assertThat(screen.texts().single { "127.0.0.1" in it }).endsWith("127.0.0.1 +1")

        editing = true
        screen.show { AddSourceScreen(form, onFinished = {}, editingSourceId = id) }
        screen.until("both servers") { "$down ${up.url}" in screen.written() }
        fill(R.string.onboarding_server_address, up.url)
        screen.press(app.getString(R.string.onboarding_save_load))
        screen.until("one server") { provider().servers == listOf(up.url) }
    }
}
