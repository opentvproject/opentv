/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.testing

import app.opentv.testing.FakeHttpServer.Request
import app.opentv.testing.FakeHttpServer.Response
import java.io.Closeable
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import okio.ByteString.Companion.decodeBase64

/**
 * A web server that wants a login for every one of its [pages], and asks for it as Tvheadend does: the
 * question belongs to the connection, and is the same there for good, whether it has run out or not.
 */
class GuardedServer(
    private val asks: Asks = Asks.DIGEST,
    private val users: Map<String, String> = mapOf("demo" to "demo"),
    /** What it says to a wrong login. Up to version 4.2 Tvheadend said 401, and from then on 403. */
    private val toAWrongLogin: Int = 403,
    /** Whether it says so when a login was right, and only the question had run out. Not up to version 4.2. */
    private val saysStale: Boolean = true,
    private val pages: (Request) -> Response = { Response(200, "here") },
) : Closeable {
    enum class Asks { BASIC, DIGEST, DIGEST_WITH_NEW_QUESTIONS }

    private val questions = ConcurrentHashMap<Int, String>()
    private val good = ConcurrentHashMap.newKeySet<String>()
    private val asked = AtomicInteger()

    private val server = FakeHttpServer(::answer).apply { keepsConnections = true }
    val requests: List<Request> get() = server.requests
    val port: Int get() = server.port
    val url: String get() = server.url

    /** The address of [path] with this [login] in it. */
    fun url(path: String, login: String) = "http://$login@127.0.0.1:$port$path"

    /** What happens to every question after a while. */
    fun letQuestionsRunOut() = good.clear()

    private fun answer(request: Request): Response {
        val sent = request.headers["authorization"] ?: return ask(request)
        if (asks == Asks.BASIC) {
            if (!sent.startsWith("Basic ")) return ask(request)
            val (name, password) = sent.removePrefix("Basic ").decodeBase64()!!.utf8().split(':', limit = 2)
            return if (users[name] == password) pages(request) else refuse(request)
        }
        if (!sent.startsWith("Digest ")) return ask(request)
        val nonce = sent.value("nonce")!!
        if (nonce !in good) return ask(request, stale = saysStale)
        questions[request.connection] = nonce
        return if (sent.isRightFor(request)) pages(request) else refuse(request)
    }

    private fun refuse(request: Request): Response = if (toAWrongLogin == 401) ask(request) else Response(toAWrongLogin)

    private fun ask(request: Request, stale: Boolean = false): Response {
        if (asks == Asks.BASIC) return unauthorized("""Basic realm="tvheadend"""")
        if (asks == Asks.DIGEST_WITH_NEW_QUESTIONS) questions.remove(request.connection)
        val nonce = questions.getOrPut(request.connection) { "question-${asked.incrementAndGet()}=".also(good::add) }
        return unauthorized("""Digest realm="tvheadend", qop=auth, nonce="$nonce"${if (stale) ", stale=true" else ""}, opaque="b3BhcXVl"""")
    }

    private fun unauthorized(question: String) =
        Response(401, "<html>401 Unauthorized</html>".toByteArray(), mapOf("WWW-Authenticate" to question))

    /** Worked out apart from the app's own code. The [Request] has bytes for letters. */
    private fun String.isRightFor(request: Request): Boolean {
        val name = String(value("username")!!.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
        // A proxy is given the whole address, and passes on what comes after the server.
        val path = if (request.target.startsWith("/")) request.target else "/" + request.target.split('/', limit = 4)[3]
        // Tvheadend lets an answer for another address pass. Others don't, and the standard says they shouldn't.
        if (value("uri") != path) return false
        val secret = md5("$name:tvheadend:${users[name]}")
        val asked = md5("${request.method}:$path")
        return value("response") == md5("$secret:${value("nonce")}:${value("nc")}:${value("cnonce")}:${value("qop")}:$asked")
    }

    private fun String.value(name: String): String? = Regex("""[ ,]$name=(?:"([^"]*)"|([^",]*))""").find(this)?.let { it.groupValues[1] + it.groupValues[2] }

    private fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    override fun close() = server.close()
}
