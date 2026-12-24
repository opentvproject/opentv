/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import java.security.SecureRandom
import okhttp3.Challenge
import okhttp3.Credentials
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

/** The name and password in an address like `http://name:password@host/list.m3u`. */
data class Login(val name: String, val password: String) {
    /** Never the login itself: this may end up in a log. */
    override fun toString() = "Login"
}

/**
 * A server asking for a login, and the answer to it: Digest (RFC 7616, and RFC 2617 from before it)
 * or Basic (RFC 7617).
 */
internal class LoginQuestion private constructor(private val asked: Challenge) {

    /** Tells one question from the next. Null for Basic, which always asks the same. */
    val nonce: String? = if (asked.isDigest()) asked["nonce"] else null

    /** The login given before was right, but the question it answered had run out. */
    val stale: Boolean = asked["stale"].equals("true", ignoreCase = true)

    /** The `Authorization` header with which [login] gets [path], the part of an address after the port. */
    fun answer(login: Login, method: String, path: String, ownNonce: String = newNonce()): String =
        if (nonce == null) Credentials.basic(login.name, login.password, Charsets.UTF_8)
        else digest(nonce, login, "$method:$path", path, ownNonce)

    private fun digest(nonce: String, login: Login, request: String, path: String, ownNonce: String): String {
        val realm = asked["realm"].orEmpty()
        val secret = hash("${login.name}:$realm:${login.password}")
        // A server that knows only the first version of Digest doesn't mention "qop".
        val since2617 = asked["qop"] != null
        val between = if (since2617) "$nonce:$FIRST_USE:$ownNonce:auth" else nonce
        return buildString {
            append("Digest username=").append(quoted(login.name))
            append(", realm=").append(quoted(realm))
            append(", nonce=").append(quoted(nonce))
            append(", uri=").append(quoted(path))
            asked["algorithm"]?.let { append(", algorithm=").append(it) }
            append(", response=").append(quoted(hash("$secret:$between:${hash(request)}")))
            if (since2617) append(", qop=auth, nc=$FIRST_USE, cnonce=").append(quoted(ownNonce))
            asked["opaque"]?.let { append(", opaque=").append(quoted(it)) }
        }
    }

    private fun hash(text: String): String =
        text.encodeUtf8().let { if (asked["algorithm"].equals(SHA_256, ignoreCase = true)) it.sha256() else it.md5() }.hex()

    companion object {
        private const val SHA_256 = "SHA-256"

        /** Every question is answered once only. */
        private const val FIRST_USE = "00000001"

        /**
         * The question to answer out of everything a server offers, or null if this app knows none of
         * it. Digest if there is a choice, which doesn't send the password itself, and of those the
         * first: servers put what they like best there.
         */
        fun from(offered: List<Challenge>): LoginQuestion? =
            (offered.firstOrNull { it.isDigest() && it.isUnderstood() } ?: offered.firstOrNull { it.scheme.equals("Basic", ignoreCase = true) })
                ?.let(::LoginQuestion)

        private fun Challenge.isDigest() = scheme.equals("Digest", ignoreCase = true)

        private fun Challenge.isUnderstood(): Boolean =
            get("nonce") != null &&
                get("algorithm").let { it == null || it.equals("MD5", ignoreCase = true) || it.equals(SHA_256, ignoreCase = true) } &&
                get("qop").let { it == null || it.split(',').any { way -> way.trim().equals("auth", ignoreCase = true) } }

        private operator fun Challenge.get(name: String): String? = authParams[name]

        private fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        private fun newNonce(): String = ByteArray(16).also(SecureRandom()::nextBytes).toByteString().hex()
    }
}
