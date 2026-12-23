/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.LanBroadcast
import app.opentv.data.remote.Nearby
import app.opentv.data.remote.server.JellyfinJson.fields
import app.opentv.data.remote.server.JellyfinJson.text
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** Jellyfin and Emby servers answer when they are called by name on the home network. */
internal object JellyfinNearby {
    private const val PORT = 7359
    private const val WEB_PORT = 8096

    fun ask(kind: SourceKind, broadcast: (ByteArray) -> Flow<LanBroadcast.Answer> = { LanBroadcast.ask(it, PORT) }): Flow<Nearby> {
        val question = if (kind == SourceKind.EMBY) "who is EmbyServer?" else "who is JellyfinServer?"
        val seen = HashSet<String>()
        return broadcast(question.toByteArray()).mapNotNull(::read).filter { seen.add(it.id) }
    }

    private fun read(answer: LanBroadcast.Answer): Nearby? {
        val about = try {
            Json.parseToJsonElement(answer.data.decodeToString()) as? JsonObject
        } catch (e: SerializationException) {
            null
        }
        val id = about.text("Id") ?: return null
        val stated = about.text("Address")?.toHttpUrlOrNull()
        val sender = "http://${answer.from}:${stated?.port ?: WEB_PORT}"
        return Nearby(
            id = id,
            name = about.text("Name") ?: answer.from,
            address = stated?.toString()?.trimEnd('/') ?: sender,
            answeredFrom = sender.takeIf { stated != null && stated.host != answer.from },
        )
    }
}

/** Works out where a server really is from what someone typed on a remote control. */
internal class JellyfinAddress(http: OkHttpClient, private val device: ServerDevice) {

    /**
     * Impatient, because most of the addresses tried have nothing at them. Follows redirects,
     * because a server that has moved to https says so with one. Nothing secret is sent.
     */
    private val http = http.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private sealed interface Answer {
        class Found(val base: HttpUrl) : Answer

        /** The server is there, but it won't do. [why] is fit to show. */
        class Unsuitable(val why: String) : Answer

        /** Something answered, but nothing like a media server: a router, a web site, another path. */
        data object Stranger : Answer
    }

    /** The base address of the server [typed] stands for, with no trailing slash. */
    suspend fun find(kind: SourceKind, typed: String): String = coroutineScope {
        val name = if (kind == SourceKind.EMBY) "Emby" else "Jellyfin"
        val candidates = candidates(typed)
        val first = candidates.firstOrNull()
            ?: throw JellyfinException("That isn't an address. It should look like 192.168.1.5 or https://media.example.com")
        // All asked at once, so an address that never answers doesn't hold up the ones after it,
        // but taken in order, so the one closest to what was typed wins.
        val asked = candidates.map { base ->
            // A certificate this device won't take is worth a mention only where the user pointed.
            // On a port that was a guess it may belong to anything at all.
            val meant = first.isHttps || base.port == first.port
            async { ask(kind, base, meant) }
        }
        var why: String? = null
        for (answer in asked) {
            when (val it = answer.await()) {
                is Answer.Found -> {
                    asked.forEach { other -> other.cancel() }
                    return@coroutineScope it.base.toString().trimEnd('/')
                }
                is Answer.Unsuitable -> {
                    why = why ?: it.why
                    // With a port typed, all that is left is that same port in https. It has just
                    // shown what is on it, and may take its time over a question it can't read.
                    if (candidates.all { other -> other.port == first.port }) break
                }
                Answer.Stranger, null -> Unit
            }
        }
        throw JellyfinException(
            why ?: "No $name server answered at ${first.host}. Check the address, and that this device is on the same network.",
        )
    }

    /** What is at [base]: null if nothing answered. */
    private suspend fun ask(kind: SourceKind, base: HttpUrl, meant: Boolean): Answer? {
        if (kind != SourceKind.EMBY || base.pathSegments.last().equals("emby", ignoreCase = true)) {
            return look(kind, base, meant)
        }
        // Emby documents its API under /emby, old versions and new. The bare address is for one
        // behind a proxy that adds the /emby itself, and is where a Jellyfin server shows itself.
        val documented = look(kind, base.newBuilder().addPathSegment("emby").build(), meant)
        return if (documented == Answer.Stranger) look(kind, base, meant) else documented
    }

    private suspend fun look(kind: SourceKind, base: HttpUrl, meant: Boolean, redirected: Boolean = false): Answer? {
        val request = Request.Builder()
            .url(base.newBuilder().addPathSegments(PUBLIC_INFO).build())
            .header("Accept", "application/json")
            .header("User-Agent", Source.DEFAULT_USER_AGENT)
            .apply { ServerAuth.headers(kind, null, device).forEach { (name, value) -> header(name, value) } }
            .build()
        val (url, code, body) = try {
            // No more than a taste of it: whatever is at this address may go on for ever.
            JellyfinHttp.run(http, request) { Triple(it.request.url, it.code, it.peekBody(MAX_ANSWER).string()) }
        } catch (e: IOException) {
            if (!meant || !JellyfinHttp.isDistrust(e)) return null
            return Answer.Unsuitable("This device doesn't trust the security certificate of ${base.host}.")
        }
        // Asked for securely and sent somewhere that isn't: not where a password should go.
        if (base.isHttps && !url.isHttps) return Answer.Stranger
        val info = if (code == 200) parse(body) else null
        if (info.text("Id") != null && info.text("Version") != null) return judge(kind, base, url, info)

        // A Jellyfin server that has been given a path of its own (/jellyfin) sends everything
        // outside that path to its web pages inside it.
        val web = url.pathSegments.indexOf("web")
        if (web >= 0 && !redirected) return look(kind, url.keeping(web), meant, redirected = true)
        if (code == 503) return Answer.Unsuitable("The server at ${base.host} isn't ready yet. Try again in a minute.")
        return Answer.Stranger
    }

    private fun judge(kind: SourceKind, base: HttpUrl, answered: HttpUrl, info: JsonObject?): Answer {
        // Only Jellyfin names its product. Emby has never reached version 10, where Jellyfin began.
        val isJellyfin = info.text("ProductName") != null ||
            (info.text("Version")?.substringBefore('.')?.toIntOrNull() ?: 0) >= 10
        if (isJellyfin != (kind == SourceKind.JELLYFIN)) {
            return Answer.Unsuitable(
                if (isJellyfin) "That is a Jellyfin server. Add it as Jellyfin, not Emby."
                else "That is an Emby server. Add it as Emby, not Jellyfin.",
            )
        }
        // Where it was found in the end, which after a redirect isn't where it was looked for.
        val path = answered.encodedPath
        val found = if (path.endsWith("/$PUBLIC_INFO")) {
            answered.newBuilder().encodedPath(path.removeSuffix(PUBLIC_INFO)).query(null).fragment(null).build()
        } else {
            base
        }
        return Answer.Found(found)
    }

    private fun parse(body: String): JsonObject? = try {
        Json.parseToJsonElement(body).fields
    } catch (e: SerializationException) {
        null
    }

    companion object {
        private const val PUBLIC_INFO = "System/Info/Public"
        private const val MAX_ANSWER = 64L * 1024

        private const val HTTP_PORT = 8096
        private const val HTTPS_PORT = 8920

        private val SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):/+")
        private val PORT = Regex(":\\d+$")

        /**
         * The addresses to try for what was typed, best first; empty if it isn't an address.
         *
         * A port that was typed is kept. With none, the usual ones are tried after the address as
         * it stands. An address typed as https is never tried as plain http: whoever typed it does
         * not want a password sent in the open.
         */
        fun candidates(typed: String): List<HttpUrl> {
            val text = typed.trim()
            val scheme = SCHEME.find(text)
            val rest = if (scheme == null) text else text.substring(scheme.value.length)
            val given = "${scheme?.groupValues?.get(1)?.lowercase() ?: "http"}://$rest".toHttpUrlOrNull() ?: return emptyList()

            // Pasted from a browser, it ends in the web app's own path: /web/index.html#/home
            val web = given.pathSegments.indexOfFirst { it.equals("web", ignoreCase = true) || it.endsWith(".html", ignoreCase = true) }
            val base = given.keeping(if (web < 0) given.pathSegments.size else web)
            fun at(scheme: String, port: Int) = base.newBuilder().scheme(scheme).port(port).build()

            val hasPort = PORT.containsMatchIn(rest.substringBefore('/').substringBefore('?').substringBefore('#'))
            return when {
                hasPort && base.isHttps -> listOf(base)
                hasPort -> listOf(base, at("https", base.port))
                base.isHttps -> listOf(base, at("https", HTTPS_PORT))
                else -> listOf(base, at("http", HTTP_PORT), at("https", HTTPS_PORT), at("https", 443))
            }
        }

        /** This address with only the first [count] parts of its path, and no login, query or fragment. */
        private fun HttpUrl.keeping(count: Int): HttpUrl {
            val kept = encodedPathSegments.take(count).filter { it.isNotEmpty() }
            return newBuilder().username("").password("").query(null).fragment(null).encodedPath("/")
                .apply { kept.forEach { addEncodedPathSegment(it) } }
                .build()
        }
    }
}
