/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Something went wrong with a Jellyfin or Emby server, in words fit to show. */
class JellyfinException(
    message: String,
    cause: Throwable? = null,
    /** The HTTP status, if the server answered at all. */
    val code: Int? = null,
) : Exception(message, cause)

/** One server and who is asking it: enough to build any address on it. */
internal class JellyfinServer(
    val kind: SourceKind,
    val base: HttpUrl,
    /** What to call it when something goes wrong. */
    val name: String = base.host,
    val token: String? = null,
    val userId: String? = null,
    val userAgent: String = Source.DEFAULT_USER_AGENT,
) {
    val isEmby: Boolean get() = kind == SourceKind.EMBY

    /**
     * An address on this server. A parameter that is null is left out.
     *
     * Parameters are named the way Jellyfin documents them (`parentId`). Emby documents the same
     * ones with a capital letter, apart from `static`, so that is how it gets them.
     */
    fun url(vararg path: String, query: Map<String, Any?> = emptyMap()): HttpUrl =
        with(base.newBuilder().apply { path.forEach { addPathSegment(it) } }.build(), query)

    /** [at] with parameters, named as above. */
    fun with(at: HttpUrl, query: Map<String, Any?>): HttpUrl =
        at.newBuilder().apply {
            query.forEach { (name, value) ->
                val written = if (isEmby && name != "static") name.replaceFirstChar(Char::uppercase) else name
                if (value != null) addQueryParameter(written, value.toString())
            }
        }.build()

    /**
     * An address the server handed out, made complete and with the login taken out of it.
     *
     * Both servers write the token into the stream addresses they give. It must not stay there (see
     * [MediaServerApi]): [ServerAuth] sends it as a header instead. The addresses are also usually
     * missing the server's own path, and always its host. Null if there is no address in [given],
     * or none that is free of the token.
     */
    fun plain(given: String?): String? {
        if (given.isNullOrBlank()) return null
        val prefix = base.encodedPath.trimEnd('/')
        val path = "/" + given.trimStart('/')
        val whole = given.toHttpUrlOrNull()
            ?: base.resolve(if (path.startsWith("$prefix/")) path else prefix + path)
            ?: return null
        val secrets = whole.queryParameterNames.filter { name ->
            name.lowercase() in TOKEN_NAMES || (token != null && token in whole.queryParameterValues(name))
        }
        val clean = whole.newBuilder().apply { secrets.forEach { removeAllQueryParameters(it) } }.build().toString()
        return clean.takeUnless { token != null && token in it }
    }

    private companion object {
        /** Every name the two servers have used for the token in an address, in lower case. */
        val TOKEN_NAMES = setOf("api_key", "apikey", "token", "accesstoken", "x-emby-token", "x-mediabrowser-token")
    }
}

/** Sends the requests, and puts what goes wrong into words. */
internal class JellyfinHttp(http: OkHttpClient, private val device: ServerDevice) {

    /**
     * Redirects are refused rather than followed. OkHttp would carry Emby's token header along to
     * whatever host the server pointed at, and would turn a sign-in into a plain page request.
     */
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    suspend fun get(server: JellyfinServer, url: HttpUrl): JsonElement =
        send(server, Request.Builder().url(url)) { json(server, it) }

    suspend fun post(server: JellyfinServer, url: HttpUrl, body: JsonObject? = null): JsonElement =
        send(server, Request.Builder().url(url).post(content(body))) { json(server, it) }

    /** For a request that only has to arrive. Whatever comes back with a success is ignored. */
    suspend fun tell(server: JellyfinServer, method: String, url: HttpUrl, body: JsonObject? = null) =
        send(server, Request.Builder().url(url).method(method, content(body))) { }

    private suspend fun <T> send(server: JellyfinServer, request: Request.Builder, read: (Response) -> T): T {
        request.header("Accept", "application/json").header("User-Agent", server.userAgent)
        ServerAuth.headers(server.kind, server.token, device).forEach { (name, value) -> request.header(name, value) }
        return try {
            run(http, request.build()) { response ->
                if (!response.isSuccessful) throw refused(server, response.code)
                read(response)
            }
        } catch (e: IOException) {
            throw JellyfinException(unreachable(server, e), e)
        }
    }

    private fun content(body: JsonObject?): RequestBody =
        body?.toString()?.toRequestBody("application/json".toMediaType()) ?: ByteArray(0).toRequestBody()

    private fun json(server: JellyfinServer, response: Response): JsonElement = try {
        Json.parseToJsonElement(response.body?.string().orEmpty())
    } catch (e: SerializationException) {
        // A proxy's own sign-in page, or a router that has taken over the address, answers in HTML.
        throw JellyfinException("Something other than ${server.name} answered at its address. Check the address.", e)
    }

    private fun refused(server: JellyfinServer, code: Int): Exception {
        val words = when (code) {
            401 -> return ServerSignInException("${server.name} doesn't accept this login any more. To sign in again, go to Settings, then Providers.")
            403 -> "This account isn't allowed to do that on ${server.name}."
            404 -> "${server.name} doesn't have that any more."
            503 -> "${server.name} is still starting up. Try again in a minute."
            in 300..399 -> "${server.name} has moved to another address. Add it again to find it."
            in 500..599 -> "${server.name} is having problems (HTTP $code)."
            else -> "${server.name} returned HTTP $code."
        }
        return JellyfinException(words, code = code)
    }

    private fun unreachable(server: JellyfinServer, why: IOException): String = when {
        isDistrust(why) -> "This device doesn't trust the security certificate of ${server.name}."
        why is SSLException -> "A secure connection to ${server.name} couldn't be made."
        why is InterruptedIOException -> "${server.name} took too long to answer."
        why is UnknownHostException -> "There is no server called ${server.base.host} on this network."
        else -> "Couldn't connect to ${server.name}. Check that it is on, and that this device is on the same network."
    }

    companion object {
        /**
         * Whether a connection failed over the server's certificate: one it made itself, or one for
         * another name. Speaking https to a server that doesn't is an [SSLException] too, but no
         * fault of any certificate.
         */
        fun isDistrust(why: IOException): Boolean =
            why is SSLPeerUnverifiedException || generateSequence<Throwable>(why) { it.cause }.any { it is CertificateException }

        /**
         * Runs one request off the main thread. Cancelling the coroutine drops the connection, so
         * leaving a screen doesn't leave half a library downloading behind it.
         */
        suspend fun <T> run(http: OkHttpClient, request: Request, read: (Response) -> T): T =
            withContext(Dispatchers.IO) {
                val call = http.newCall(request)
                suspendCancellableCoroutine { waiting ->
                    waiting.invokeOnCancellation { call.cancel() }
                    waiting.resumeWith(runCatching { call.execute().use(read) })
                }
            }
    }
}
