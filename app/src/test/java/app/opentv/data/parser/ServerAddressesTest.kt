/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.parser

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** One field holds all the servers of a login, and nobody is told in which way to write them (#303). */
class ServerAddressesTest {

    @Test
    fun `several servers can be written in any way`() {
        listOf(
            "http://one.example:8080 http://two.example",
            "http://one.example:8080/\r\n  http://two.example/\n",
            "http://one.example:8080,http://two.example",
            "http://one.example:8080, http://two.example;",
            "http://one.example:8080 | http://two.example",
            "one.example:8080 two.example",
            "http://one.example:8080، http://two.example",
            "http://one.example:8080，http://two.example",
            "http://one.example:8080\u00A0\u3000http://two.example",
            // What a browser makes of several lines when the box has only one.
            "http://one.example:8080http://two.example",
            "http://one.example:8080/get.php?username=ann&password=x&type=m3u_plus http://two.example/get.php?username=ann&password=x",
            "http://one.example:8080 http://two.example http://one.example:8080/",
            // A whole letter from a provider: the login may look like a server.
            "Server 1: http://one.example:8080\nServer 2: http://two.example\nUsername: ann.b\nPassword: se.cret",
        ).forEach { typed ->
            assertWithMessage(typed).that(ServerAddresses.split(typed))
                .containsExactly("http://one.example:8080", "http://two.example").inOrder()
        }
    }

    @Test
    fun `servers at home count as well`() {
        assertThat(ServerAddresses.split("192.168.1.5 nas:8080 192.168.1.6:80/iptv"))
            .containsExactly("http://192.168.1.5", "http://nas:8080", "http://192.168.1.6:80/iptv").inOrder()
    }

    @Test
    fun `a single address stays what it always was`() {
        mapOf(
            "http://one.example:8080" to "http://one.example:8080",
            " one.example:8080/ " to "http://one.example:8080",
            "https://one.example/iptv/" to "https://one.example/iptv",
            "http://one.example/get.php?username=a,b&password=c;d|e" to "http://one.example",
            "http://ann:x@one.example" to "http://ann:x@one.example",
            // Mistyped, which is for the connection test to say.
            "my server" to "http://my server",
            "one" to "http://one",
            "" to "",
        ).forEach { (typed, address) ->
            assertWithMessage(typed).that(ServerAddresses.split(typed)).containsExactly(address)
        }
    }

    @Test
    fun `what is pasted after a server is another one`() {
        assertThat(ServerAddresses.joined("http://one.example", "http://two.example")).isEqualTo("http://one.example http://two.example")
        assertThat(ServerAddresses.joined("one.example:8080 ", " two.example\n")).isEqualTo("one.example:8080 two.example")
        assertThat(ServerAddresses.joined("", "http://one.example\nhttp://two.example")).isEqualTo("http://one.example http://two.example")
    }

    @Test
    fun `or the rest of what was begun`() {
        assertThat(ServerAddresses.joined("http://", "one.example")).isEqualTo("http://one.example")
        assertThat(ServerAddresses.joined("http://one.example:", "8080")).isEqualTo("http://one.example:8080")
        assertThat(ServerAddresses.joined("http://one.example", "/iptv")).isEqualTo("http://one.example/iptv")
    }
}
