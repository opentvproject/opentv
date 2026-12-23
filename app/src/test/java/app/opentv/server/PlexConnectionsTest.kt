/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.remote.server.PlexConnection
import app.opentv.data.remote.server.PlexConnections
import app.opentv.data.remote.server.PlexServer
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Test

/** Which addresses of a Plex server get tried, in what order, and which may see a token. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlexConnectionsTest {

    // ---- What counts as the user's own network ----

    @Test
    fun `addresses that stay on the local network are private`() {
        listOf(
            "10.0.0.1", "10.255.255.255",
            "172.16.0.1", "172.31.255.254",
            "192.168.0.1", "192.168.255.254",
            "169.254.10.20",
            "127.0.0.1", "127.8.8.8", "localhost", "::1",
            "fc00::1", "fd12:3456:789a::1", "fdff:ffff::1",
            "fe80::1", "febf::1",
        ).forEach { assertWithMessage(it).that(PlexConnections.isPrivate(it)).isTrue() }
    }

    @Test
    fun `everything else is public`() {
        listOf(
            "203.0.113.9", "8.8.8.8", "0.0.0.0", "255.255.255.255",
            // Just outside each range.
            "9.255.255.255", "11.0.0.0", "172.15.255.255", "172.32.0.0", "192.167.1.1", "192.169.1.1", "169.253.1.1",
            "126.1.1.1", "128.0.0.1",
            // Shared by a provider's customers, so not the user's own network.
            "100.64.0.1",
            "2001:db8::1", "::", "::2", "fb00::1", "fe00::1", "fec0::1", "ff02::1",
            // Names, however much they look like an address.
            "192.168.1.50.example.com", "10.example.com", "localhost.example.com", "nas", "nas.local",
            "192-168-1-50.0123456789abcdef.plex.direct",
            // Forms that different resolvers read differently.
            "192.168.1", "010.0.0.1", "10.0.0.256", "0x0a.0.0.1", "167772161", "10.0.0.1.", "10.0.0.+1", "",
        ).forEach { assertWithMessage(it).that(PlexConnections.isPrivate(it)).isFalse() }
    }

    @Test
    fun `a token goes over https anywhere, and over plain http only at home`() {
        fun mayCarry(url: String) = PlexConnections.mayCarryToken(url.toHttpUrl())

        assertThat(mayCarry("https://203-0-113-9.0123456789abcdef.plex.direct:32400/")).isTrue()
        assertThat(mayCarry("https://203.0.113.9:32400/")).isTrue()
        assertThat(mayCarry("http://192.168.1.50:32400/")).isTrue()
        assertThat(mayCarry("http://[fd12:3456::1]:32400/")).isTrue()
        // OkHttp writes an IPv4 address inside an IPv6 one the ordinary way before it gets here.
        assertThat(mayCarry("http://[::ffff:192.168.1.50]:32400/")).isTrue()

        assertThat(mayCarry("http://203.0.113.9:32400/")).isFalse()
        assertThat(mayCarry("http://[::ffff:203.0.113.9]:32400/")).isFalse()
        assertThat(mayCarry("http://[2001:db8::1]:32400/")).isFalse()
        assertThat(mayCarry("http://plex.example.com/")).isFalse()
        // The host is what comes after the @, not before it.
        assertThat(mayCarry("http://192.168.1.50@203.0.113.9:32400/")).isFalse()
    }

    // ---- The order ----

    private fun named(address: String, port: Int = 32400, local: Boolean = false, relay: Boolean = false) = PlexConnection(
        uri = "https://${address.replace('.', '-').replace(':', '-')}.0123456789abcdef.plex.direct:$port",
        protocol = "https", address = address, port = port, local = local, relay = relay,
    )

    private fun server(vararg connections: PlexConnection, httpsRequired: Boolean = false) =
        PlexServer("Home", "machine-1", "server-token", true, connections.toList(), httpsRequired)

    @Test
    fun `local comes first, then direct, and the relay last`() {
        val server = server(
            named("198.51.100.4", port = 8443, relay = true),
            named("203.0.113.9"),
            named("192.168.1.50", local = true),
            named("172.17.0.1", local = true),
        )
        assertThat(PlexConnections.inOrder(server)).containsExactly(
            "https://192-168-1-50.0123456789abcdef.plex.direct:32400",
            "https://172-17-0-1.0123456789abcdef.plex.direct:32400",
            "http://192.168.1.50:32400",
            "http://172.17.0.1:32400",
            "https://203-0-113-9.0123456789abcdef.plex.direct:32400",
            "https://198-51-100-4.0123456789abcdef.plex.direct:8443",
        ).inOrder()
    }

    @Test
    fun `plain http is offered only on the home network`() {
        val server = server(
            // Local, but on a public address, as on some company and university networks.
            named("203.0.113.20", local = true),
            named("203.0.113.9"),
            PlexConnection("http://203.0.113.9:32400", "http", "203.0.113.9", 32400, local = false, relay = false),
            PlexConnection("http://plex.example.com:32400", "http", "plex.example.com", 32400, local = false, relay = false),
        )
        assertThat(PlexConnections.inOrder(server)).containsExactly(
            "https://203-0-113-20.0123456789abcdef.plex.direct:32400",
            "https://203-0-113-9.0123456789abcdef.plex.direct:32400",
        ).inOrder()
    }

    @Test
    fun `a server that wants https is not tried without`() {
        val server = server(named("192.168.1.50", local = true), httpsRequired = true)
        assertThat(PlexConnections.inOrder(server))
            .containsExactly("https://192-168-1-50.0123456789abcdef.plex.direct:32400")
    }

    @Test
    fun `an IPv6 address gets its brackets, and nonsense is dropped`() {
        val server = server(
            named("fd12:3456::50", local = true),
            PlexConnection("not an address", "https", "also not one", 32400, local = true, relay = false),
            PlexConnection("http://192.168.1.50:32400/", "http", "192.168.1.50", 32400, local = true, relay = false),
            PlexConnection("http://192.168.1.50:32400/", "http", "192.168.1.50", 99999, local = true, relay = false),
        )
        assertThat(PlexConnections.inOrder(server)).containsExactly(
            "https://fd12-3456--50.0123456789abcdef.plex.direct:32400",
            "http://192.168.1.50:32400",
            "http://[fd12:3456::50]:32400",
        ).inOrder()
    }

    // ---- Choosing between the ones that answer. The time here is virtual. ----

    @Test
    fun `the best address wins even when a lesser one is quicker`() = runTest {
        val found = PlexConnections.choose(listOf("local", "remote", "relay")) { address ->
            delay(if (address == "local") 900 else 50)
            true
        }
        assertThat(found).isEqualTo("local")
        assertThat(currentTime).isEqualTo(900)
    }

    @Test
    fun `an address that never answers holds things up for a moment at most`() = runTest {
        val found = PlexConnections.choose(listOf("docker", "vpn", "remote", "relay")) { address ->
            if (address == "docker" || address == "vpn") awaitCancellation()
            delay(if (address == "remote") 400 else 100)
            true
        }
        assertThat(found).isEqualTo("remote")
        assertThat(currentTime).isEqualTo(100 + PlexConnections.GRACE_MILLIS)
    }

    @Test
    fun `nobody waits for addresses that are worse than the one that answered`() = runTest {
        val found = PlexConnections.choose(listOf("wrong", "local", "remote")) { address ->
            when (address) {
                "wrong" -> false
                "local" -> { delay(20); true }
                else -> awaitCancellation()
            }
        }
        assertThat(found).isEqualTo("local")
        assertThat(currentTime).isEqualTo(20)
    }

    @Test
    fun `when nothing answers it is over in seconds`() = runTest {
        assertThat(PlexConnections.choose(listOf("a", "b", "c")) { awaitCancellation() }).isNull()
        assertThat(currentTime).isEqualTo(PlexConnections.LIMIT_MILLIS)
        assertThat(PlexConnections.choose(listOf("a", "b")) { false }).isNull()
        assertThat(PlexConnections.choose(emptyList()) { true }).isNull()
        assertThat(currentTime).isEqualTo(PlexConnections.LIMIT_MILLIS)
    }
}
