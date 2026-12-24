/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.player.PlaybackErrors
import java.io.IOException
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

/**
 * Signs in where the login is written in the address, as in `http://name:password@host:9981/playlist`:
 * Tvheadend, and any other server that asks for it the way it would ask a web browser.
 *
 * The login goes only to a server that asks for it, and only to the scheme, host and port it was typed
 * in for: not to wherever a redirect leads, and not to a proxy. A playlist's streams and logos, and its
 * guide, often come without it. On the same server they get the one that was typed in with the list.
 */
class AddressLogin(
    /** Every address the user typed in. Only asked for when a server wants a login. */
    private val typedIn: suspend () -> List<String>,
) : Authenticator, Interceptor {

    private val connections = ConnectionPool()

    /** Puts it on a client. All those made from that one then have it too. */
    fun on(client: OkHttpClient.Builder) {
        client.connectionPool(connections).authenticator(this).addNetworkInterceptor(this)
    }

    /** What to send after the server has asked for a login. Null if there is none, or it didn't like it. */
    override fun authenticate(route: Route?, response: Response): Request? {
        val request = response.request
        // Whoever sends a login in a header of their own also knows what to do when it is refused.
        if (request.header(AUTHORIZATION) != null) return null
        val question = LoginQuestion.from(response.challenges())
        val given = request.answer
        if (question == null && given == null) return null
        val soFar = generateSequence(response) { it.priorResponse }.toList()
        val login = loginsFor(soFar).firstOrNull { !it.isRefusedIn(soFar) } ?: return null
        if (question != null && (question.nonce == null || question.nonce != given?.nonce)) {
            val header = question.answer(login, request.method, request.url.pathAndQuery)
            return request.newBuilder().tag(Answer::class.java, Answer(request.url, login, question.nonce, header)).build()
        }
        // There is no new question to answer. Tvheadend has one for each connection and stays with it, even when
        // it has run out. So ask again on a new connection; the one with the answer isn't used any more.
        connections.evictAll()
        return request.newBuilder().tag(Answer::class.java, null).build()
    }

    /** Adds the answer to what is sent, and leaves the login out of the address, which a proxy gets to see. */
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val address = request.url.newBuilder().username("").password("").build()
        val answer = request.answer
        if (answer == null) {
            if (address == request.url) return chain.proceed(request)
            return chain.proceed(request.newBuilder().url(address).build()).newBuilder().request(request).build()
        }
        val headers = request.headers.newBuilder().removeAll(AUTHORIZATION).addUnsafeNonAscii(AUTHORIZATION, answer.header)
        // The question may have run out by the time this connection is used again.
        if (answer.nonce != null) headers["Connection"] = "close"
        val response = chain.proceed(request.newBuilder().url(address).headers(headers.build()).build())
        return response.newBuilder().request(request).apply {
            // Tvheadend's way to say that the login is wrong. Without one, 403 means something else in this app.
            if (response.code == HTTP_FORBIDDEN) code(HTTP_UNAUTHORIZED).message("Unauthorized")
        }.build()
    }

    /**
     * A stream's address for another app to play, which signs in by itself: with the list's login in it,
     * if it is on the same server and has none of its own. [stream] may have headers after a `|`.
     */
    suspend fun withLogin(stream: String): String {
        val url = stream.substringBefore('|').toHttpUrlOrNull()?.takeIf { it.login == null } ?: return stream
        val login = typedInFor(url).firstOrNull() ?: return stream
        val whole = url.newBuilder().username(login.name).password(login.password).build()
        return whole.toString() + stream.drop(stream.substringBefore('|').length)
    }

    /** The logins to try: the one in this call's own address, or else those typed in for the same server. */
    private fun loginsFor(soFar: List<Response>): List<Login> {
        val url = soFar.first().request.url
        val own = soFar.map { it.request.url }.filter { it.isSameServerAs(url) }.firstNotNullOfOrNull { it.login }
        if (own != null) return listOf(own)
        return try {
            runBlocking { typedInFor(url) }
        } catch (e: Exception) {
            // Whoever fetches something is ready for trouble with the network, not with the database.
            throw IOException("The login couldn't be looked up.", e)
        }
    }

    private suspend fun typedInFor(url: HttpUrl): List<Login> =
        typedIn().mapNotNull { it.toHttpUrlOrNull() }.filter { it.isSameServerAs(url) }.mapNotNull { it.login }.distinct().take(MOST_LOGINS)

    /** Whether the server has said no to it. Once may only mean that the question had run out. */
    private fun Login.isRefusedIn(soFar: List<Response>): Boolean {
        val refusals = soFar.filter { it.code == HTTP_UNAUTHORIZED && it.request.answer?.login == this }
        return refusals.size > 1 || refusals.any { !it.questionHadRunOut() }
    }

    /** The server says so, or it asks the very same question again. */
    private fun Response.questionHadRunOut(): Boolean {
        val next = LoginQuestion.from(challenges()) ?: return false
        return next.stale || (next.nonce != null && next.nonce == request.answer?.nonce)
    }

    private fun HttpUrl.isSameServerAs(other: HttpUrl) = scheme == other.scheme && host == other.host && port == other.port

    /** None if the name has a line break or the like in it: it couldn't be put into a header. */
    private val HttpUrl.login: Login?
        get() = if ((username.isEmpty() && password.isEmpty()) || username.any(Char::isISOControl)) null else Login(username, password)

    private val HttpUrl.pathAndQuery: String get() = encodedPath + (encodedQuery?.let { "?$it" } ?: "")

    /** Goes along with a request, for the one address it was asked for: a redirect has to ask for itself. */
    private class Answer(val url: HttpUrl, val login: Login, val nonce: String?, val header: String)

    companion object {
        private const val AUTHORIZATION = "Authorization"

        /** Two lists from one server may well have a login each. More than a few would look like guessing. */
        private const val MOST_LOGINS = 3

        private val Request.answer: Answer? get() = tag(Answer::class.java)?.takeIf { it.url == url }

        /** What to tell the user when the server didn't give out a playlist or a guide ([what]). */
        fun describeRefusal(what: String, response: Response): String = when {
            response.code != HTTP_UNAUTHORIZED -> "$what download failed (HTTP ${response.code})."
            // It asked for a login, and there was none to give. There is no other place to type one in. Of the
            // address only the server is shown: some have another login further on.
            response.request.answer == null && LoginQuestion.from(response.challenges()) != null -> {
                val server = response.request.url.newBuilder().username("name").password("password").encodedPath("/").query(null).build()
                "This server wants a username and password. Put them in the address, like this: $server…"
            }
            else -> PlaybackErrors.describeHttpStatus(HTTP_UNAUTHORIZED)
        }

        /**
         * An address the user typed in, to fetch something from. When it can't be read OkHttp says why, and
         * quotes it: with a / in the password that is a piece of the login. So then this says it instead.
         */
        fun parse(address: String): HttpUrl = address.toHttpUrlOrNull() ?: throw IllegalArgumentException(
            if ('@' in address) {
                "That address can't be read. If there is a /, ? or # in its password, write %2F, %3F or %23 instead."
            } else {
                "That address can't be read. Check it for typing mistakes."
            },
        )

        /** [address] the way it can be shown. In one that can't be read, a login may be before the last @ or after a ?. */
        fun withoutLogin(address: String): String {
            val url = address.toHttpUrlOrNull() ?: return address.substringAfterLast('@').substringBefore('?')
            if (url.username.isEmpty() && url.password.isEmpty()) return address
            return url.newBuilder().username("").password("").build().toString()
        }
    }
}
