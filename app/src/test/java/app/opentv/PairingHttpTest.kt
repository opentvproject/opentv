/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.pairing.PairingHttp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The pairing server accepts IPTV credentials over the network. Its parsing and its access
 * checks are the parts worth testing hardest — everything else is sockets.
 */
class PairingHttpTest {

    @Test
    fun `parses a request line with a query string`() {
        val parsed = PairingHttp.parseRequestLine("GET /?t=abc123 HTTP/1.1")

        assertThat(parsed).isNotNull()
        val (method, path, query) = parsed!!
        assertThat(method).isEqualTo("GET")
        assertThat(path).isEqualTo("/")
        assertThat(query["t"]).isEqualTo("abc123")
    }

    @Test
    fun `parses a request line without a query string`() {
        val (method, path, query) = PairingHttp.parseRequestLine("POST /submit HTTP/1.1")!!

        assertThat(method).isEqualTo("POST")
        assertThat(path).isEqualTo("/submit")
        assertThat(query).isEmpty()
    }

    @Test
    fun `rubbish request lines are rejected rather than throwing`() {
        assertThat(PairingHttp.parseRequestLine("")).isNull()
        assertThat(PairingHttp.parseRequestLine("GET")).isNull()
    }

    @Test
    fun `decodes form bodies including the awkward characters in passwords`() {
        // Real provider passwords contain +, &, = and spaces, and every one of them means
        // something else in a form body.
        val body = "username=lee%40example.com&password=p%40ss%2Bw%26rd%3D1&name=Living+Room"

        val form = PairingHttp.parseFormEncoded(body)

        assertThat(form["username"]).isEqualTo("lee@example.com")
        assertThat(form["password"]).isEqualTo("p@ss+w&rd=1")
        assertThat(form["name"]).isEqualTo("Living Room")
    }

    @Test
    fun `a malformed pair does not discard the rest of the form`() {
        val form = PairingHttp.parseFormEncoded("a=1&&=nokey&b=2")

        assertThat(form["a"]).isEqualTo("1")
        assertThat(form["b"]).isEqualTo("2")
    }

    @Test
    fun `empty values are preserved rather than dropped`() {
        val form = PairingHttp.parseFormEncoded("epg=&url=http%3A%2F%2Fx.com")

        assertThat(form["epg"]).isEmpty()
        assertThat(form["url"]).isEqualTo("http://x.com")
    }

    @Test
    fun `header names are lowercased`() {
        assertThat(PairingHttp.parseHeader("Content-Length: 42"))
            .isEqualTo("content-length" to "42")
        assertThat(PairingHttp.parseHeader("not a header")).isNull()
    }

    @Test
    fun `secret comparison rejects mismatches and length differences`() {
        assertThat(PairingHttp.secretsMatch("abc123", "abc123")).isTrue()
        assertThat(PairingHttp.secretsMatch("abc123", "abc124")).isFalse()
        assertThat(PairingHttp.secretsMatch("abc", "abc123")).isFalse()
        assertThat(PairingHttp.secretsMatch("", "")).isTrue()
    }

    @Test
    fun `private addresses are recognised`() {
        assertThat(PairingHttp.isPrivateAddress("192.168.0.14")).isTrue()
        assertThat(PairingHttp.isPrivateAddress("10.0.0.5")).isTrue()
        assertThat(PairingHttp.isPrivateAddress("172.16.4.1")).isTrue()
        assertThat(PairingHttp.isPrivateAddress("172.31.255.254")).isTrue()
        assertThat(PairingHttp.isPrivateAddress("169.254.10.1")).isTrue()
        assertThat(PairingHttp.isPrivateAddress("127.0.0.1")).isTrue()
        assertThat(PairingHttp.isPrivateAddress("fd00::1")).isTrue()
    }

    @Test
    fun `public addresses are refused`() {
        // The pairing form takes IPTV credentials. If a router ever exposes it, the request
        // must be turned away rather than served.
        assertThat(PairingHttp.isPrivateAddress("8.8.8.8")).isFalse()
        assertThat(PairingHttp.isPrivateAddress("172.32.0.1")).isFalse()
        assertThat(PairingHttp.isPrivateAddress("172.15.0.1")).isFalse()
        assertThat(PairingHttp.isPrivateAddress("193.168.0.1")).isFalse()
        assertThat(PairingHttp.isPrivateAddress("2606:4700::1")).isFalse()
        assertThat(PairingHttp.isPrivateAddress(null)).isFalse()
        assertThat(PairingHttp.isPrivateAddress("")).isFalse()
    }

    @Test
    fun `responses carry a correct byte length for multibyte content`() {
        val response = PairingHttp.httpResponse("200 OK", "text/html", "café ☕")
        val text = String(response, Charsets.UTF_8)

        // Content-Length is bytes, not characters. Getting this wrong truncates the page in
        // exactly the sort of way that only shows up for people whose provider name has an
        // accent in it.
        assertThat(text).contains("Content-Length: ${"café ☕".toByteArray(Charsets.UTF_8).size}")
        assertThat(text).contains("no-store")
    }

    /** Hands over [step] characters at a time, as a network does, and says so if asked for more than there is. */
    private class InPieces(text: String, private val step: Int) : java.io.Reader() {
        private val text = java.io.StringReader(text)
        override fun read(into: CharArray, at: Int, count: Int): Int {
            val read = text.read(into, at, minOf(count, step))
            check(read >= 0) { "waited for more than was sent" }
            return read
        }
        override fun close() = Unit
    }

    @Test
    fun `a body that arrives in pieces is read whole, and no further`() {
        for (body in listOf("a=b", "é", "{\"name\":\"Télé – 日本 😀 TV\"}", "1,".repeat(9_000))) {
            for (step in listOf(2, 1_400, 100_000)) {
                assertThat(PairingHttp.readBody(InPieces(body, step), body.toByteArray().size)).isEqualTo(body)
            }
        }
        assertThat(PairingHttp.readBody(InPieces("unasked for", 5), 0)).isEmpty()
    }

    @Test
    fun `a sender that hangs up early is no reason to wait`() {
        assertThat(PairingHttp.readBody(java.io.StringReader("half"), 100)).isEqualTo("half")
    }
}
