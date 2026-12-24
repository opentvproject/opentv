/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.net.DatagramSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class DlnaDiscoveryTest {
    private val network = FakeDlnaNetwork()
    private val tv = FakeDlnaTv()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val discovery = DlnaDiscovery(OkHttpClient(), scope, network.address, network.address.port)

    @After
    fun tearDown() {
        discovery.stop()
        scope.cancel()
        tv.close()
        network.close()
    }

    private fun until(what: String, holds: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!holds()) {
            assertWithMessage("Never: $what (${discovery.devices.value})").that(System.currentTimeMillis()).isLessThan(deadline)
            Thread.sleep(10)
        }
    }

    @Test
    fun `a television that answers is found, with all there is to know about it`() {
        network.locations = listOf(tv.server.url + "/desc.xml")
        discovery.start()
        until("found") { discovery.devices.value.isNotEmpty() }
        val found = discovery.devices.value.single()
        assertThat(found.name).isEqualTo("Living Room TV")
        assertThat(found.host).isEqualTo("127.0.0.1")
        assertThat(found.dlna!!.transport.url).isEqualTo(tv.server.url + "/control/transport")
        assertThat(found.dlna!!.types).contains("video/x-mkv")
        val question = network.questions.first()
        assertThat(question).startsWith("M-SEARCH * HTTP/1.1\r\n")
        assertThat(question).contains("MAN: \"ssdp:discover\"\r\n")
        assertThat(question).contains("ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n")
        assertThat(question).endsWith("\r\n\r\n")
    }

    @Test
    fun `one that answers twice is there once, and is asked once`() {
        network.locations = List(3) { tv.server.url + "/desc.xml" }
        discovery.start()
        until("asked twice") { network.questions.size >= 4 && discovery.devices.value.isNotEmpty() }
        assertThat(discovery.devices.value).hasSize(1)
        assertThat(tv.server.requests.count { it.path == "/desc.xml" }).isEqualTo(1)
    }

    @Test
    fun `speakers are left out`() {
        FakeDlnaTv(sink = "http-get:*:audio/mpeg:*,http-get:*:audio/flac:*").use { speaker ->
            network.locations = listOf(speaker.server.url + "/desc.xml", tv.server.url + "/desc.xml")
            discovery.start()
            until("both asked") { speaker.orders.isNotEmpty() && discovery.devices.value.isNotEmpty() }
            Thread.sleep(100)
            assertThat(discovery.devices.value.map { it.port }).containsExactly(tv.server.port)
        }
    }

    @Test
    fun `nobody out on the internet is asked, and nobody that isn't there is waited for`() {
        val nowhere = "http://127.0.0.1:${DatagramSocket(0).use { it.localPort }}/desc.xml"
        network.locations = listOf("http://192.0.2.7/desc.xml", "http://example.com/desc.xml", "file:///etc/hosts", "nonsense", nowhere, tv.server.url + "/desc.xml")
        discovery.start()
        until("found") { discovery.devices.value.isNotEmpty() }
        assertThat(discovery.devices.value.single().port).isEqualTo(tv.server.port)
    }

    @Test
    fun `one that is new on the network turns up while the list is open`() {
        discovery.start()
        until("asked") { network.questions.isNotEmpty() }
        assertThat(discovery.devices.value).isEmpty()
        network.locations = listOf(tv.server.url + "/desc.xml")
        until("found") { discovery.devices.value.isNotEmpty() }
    }

    @Test
    fun `nobody is asked any more once the list is closed`() {
        discovery.start()
        until("asked") { network.questions.isNotEmpty() }
        discovery.stop()
        Thread.sleep(400)
        val asked = network.questions.size
        Thread.sleep(900)
        assertThat(network.questions.size).isEqualTo(asked)
    }

    @Test
    fun `an address that somebody typed is asked in person`() {
        network.locations = listOf(tv.server.url + "/desc.xml")
        assertThat(runBlocking { discovery.at("127.0.0.1") }!!.name).isEqualTo("Living Room TV")
        assertThat(runBlocking { discovery.at("8.8.8.8") }).isNull()
    }

    @Test
    fun `a television that has both is spoken to in Google's way`() {
        val google = CastDevice("Lounge", "192.168.1.5", 8009, "Chromecast")
        val both = tv.device.copy(name = "TV with both", host = "192.168.1.5")
        val other = tv.device.copy(name = "Bedroom", host = "192.168.1.6")
        assertThat(TvDiscovery.together(listOf(google), listOf(both, other))).containsExactly(other, google).inOrder()
    }
}
