/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.remote.Login
import app.opentv.data.remote.LoginQuestion
import com.google.common.truth.Truth.assertThat
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Test

/** The answers to a server that wants a login, against the examples in the standards. */
class LoginQuestionTest {

    /** What a server asks with these `WWW-Authenticate` lines. */
    private fun question(vararg lines: String): LoginQuestion? = LoginQuestion.from(
        Response.Builder().request(Request.Builder().url("http://host.test/").build())
            .protocol(Protocol.HTTP_1_1).code(401).message("Unauthorized")
            .apply { lines.forEach { addHeader("WWW-Authenticate", it) } }
            .build().challenges(),
    )

    /** One value of a Digest answer, without its quotes. */
    private fun String.value(name: String): String? =
        Regex("""[ ,]$name=(?:"((?:[^"\\]|\\.)*)"|([^",]*))""").find(this)?.let { it.groupValues[1] + it.groupValues[2] }

    @Test
    fun `the example of RFC 2617`() {
        val answer = question(
            """Digest realm="testrealm@host.com", qop="auth,auth-int", nonce="dcd98b7102dd2f0e8b11d0f600bfb0c093", """ +
                """opaque="5ccc069c403ebaf9f0171e9517f40e41"""",
        )!!.answer(Login("Mufasa", "Circle Of Life"), "GET", "/dir/index.html", ownNonce = "0a4f113b")
        assertThat(answer).isEqualTo(
            """Digest username="Mufasa", realm="testrealm@host.com", nonce="dcd98b7102dd2f0e8b11d0f600bfb0c093", """ +
                """uri="/dir/index.html", response="6629fae49393a05397450978507c4ef1", qop=auth, nc=00000001, """ +
                """cnonce="0a4f113b", opaque="5ccc069c403ebaf9f0171e9517f40e41"""",
        )
    }

    @Test
    fun `the example of RFC 7616, with SHA-256 and with MD5`() {
        fun asked(algorithm: String) = """Digest realm="http-auth@example.org", qop="auth, auth-int", algorithm=$algorithm, """ +
            """nonce="7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v", opaque="FQhe/qaU925kfnzjCev0ciny7QMkPqMAFRtzCUYo5tdS""""

        fun answer(vararg algorithms: String) = question(*algorithms.map(::asked).toTypedArray())!!
            .answer(Login("Mufasa", "Circle of Life"), "GET", "/dir/index.html", ownNonce = "f2/wE4q74E6zIJEtWaHKaf5wv/H5QzzpXusqGemxURZJ")

        assertThat(answer("MD5")).isEqualTo(
            """Digest username="Mufasa", realm="http-auth@example.org", nonce="7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v", """ +
                """uri="/dir/index.html", algorithm=MD5, response="8ca523f5e9506fed4657c9700eebdbec", qop=auth, nc=00000001, """ +
                """cnonce="f2/wE4q74E6zIJEtWaHKaf5wv/H5QzzpXusqGemxURZJ", opaque="FQhe/qaU925kfnzjCev0ciny7QMkPqMAFRtzCUYo5tdS"""",
        )
        // A server that offers both puts the better one first.
        val better = answer("SHA-256", "MD5")
        assertThat(better.value("algorithm")).isEqualTo("SHA-256")
        assertThat(better.value("response")).isEqualTo("753927fa0e85d155564e2e272a28d1802ca10daf4496794697cf8db5856cb6c1")
    }

    /** The example of RFC 2069, with the correction it got later (erratum 749). */
    @Test
    fun `a server from before RFC 2617 gets the answer of its time`() {
        val answer = question("""Digest realm="testrealm@host.com", nonce="dcd98b7102dd2f0e8b11d0f600bfb0c093"""")!!
            .answer(Login("Mufasa", "CircleOfLife"), "GET", "/dir/index.html")
        assertThat(answer).isEqualTo(
            """Digest username="Mufasa", realm="testrealm@host.com", nonce="dcd98b7102dd2f0e8b11d0f600bfb0c093", """ +
                """uri="/dir/index.html", response="1949323746fe6a43ef61f9606e7febea"""",
        )
    }

    @Test
    fun `the examples of RFC 7617`() {
        assertThat(question("""Basic realm="WallyWorld"""")!!.answer(Login("Aladdin", "open sesame"), "GET", "/"))
            .isEqualTo("Basic QWxhZGRpbjpvcGVuIHNlc2FtZQ==")
        assertThat(question("""Basic realm="foo", charset="UTF-8"""")!!.answer(Login("test", "123£"), "GET", "/"))
            .isEqualTo("Basic dGVzdDoxMjPCow==")
    }

    /** Word for word what version 4.3 sends, and 4.2. */
    @Test
    fun `Tvheadend's questions are understood`() {
        val nonce = "QzzFSD38A37FMukF1L+4P00N6q9u6isIhIWvAnhoQhw="
        val opaque = "QtMbOSVNwwTLAr82hRwD+MRY5r/BEW/GEnLiCuQKoJo="
        val plain = question("""Digest realm="tvheadend", qop=auth, nonce="$nonce", opaque="$opaque"""")!!
        assertThat(plain.nonce).isEqualTo(nonce)
        assertThat(plain.stale).isFalse()
        val answer = plain.answer(Login("demo", "demo"), "GET", "/playlist/channels?profile=pass")
        assertThat(answer.value("uri")).isEqualTo("/playlist/channels?profile=pass")
        assertThat(answer.value("opaque")).isEqualTo(opaque)
        assertThat(answer).doesNotContain("algorithm")
        // Random, so that nobody can prepare for it.
        assertThat(answer.value("cnonce")).hasLength(32)
        assertThat(answer.value("cnonce")).isNotEqualTo(plain.answer(Login("demo", "demo"), "GET", "/").value("cnonce"))

        val both = question(
            """Digest realm="tvheadend", qop=auth, algorithm=SHA-256, nonce="$nonce", stale=true, opaque="$opaque"""",
            """Digest realm="tvheadend", qop=auth, nonce="$nonce", stale=true, opaque="$opaque"""",
        )!!
        assertThat(both.stale).isTrue()
        assertThat(both.answer(Login("demo", "demo"), "GET", "/").value("response")).hasLength(64)

        assertThat(question("""Digest realm="tvheadend", qop="auth", nonce="0123456789abcdef", opaque="fedcba"""")!!.nonce)
            .isEqualTo("0123456789abcdef")
    }

    @Test
    fun `a question it doesn't know is left for the next one`() {
        fun answer(vararg lines: String) = question(*lines)?.answer(Login("me", "secret"), "GET", "/")
        // Tvheadend set to SHA-512/256 offers MD5 after it.
        assertThat(answer("""Digest realm="r", qop=auth, algorithm=SHA-512-256, nonce="1"""", """Digest realm="r", qop=auth, nonce="1"""")!!.value("response"))
            .hasLength(32)
        // Digest doesn't send the password itself, so it goes first wherever it stands.
        assertThat(answer("""Basic realm="r"""", """Digest realm="r", qop=auth, nonce="1"""")).startsWith("Digest ")
        // This one wants a checksum of the request's body as well.
        assertThat(answer("""Digest realm="r", qop="auth-int", nonce="1"""", """Basic realm="r"""")).startsWith("Basic ")
        assertThat(answer("""Bearer realm="r"""")).isNull()
        assertThat(answer()).isNull()
    }

    @Test
    fun `quotes and other letters in a name arrive`() {
        val answer = question("""Digest realm="a \"b\"", qop=auth, nonce="1"""")!!.answer(Login("""jö "j" \""", "x"), "GET", "/")
        assertThat(answer).startsWith("""Digest username="jö \"j\" \\", realm="a \"b\"", nonce="1"""")
    }

    @Test
    fun `a login doesn't show what it is`() {
        assertThat(Login("demo", "secret").toString()).isEqualTo("Login")
    }
}
