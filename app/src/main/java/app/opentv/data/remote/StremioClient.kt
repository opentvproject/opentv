/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.data.model.AddonCatalog
import app.opentv.data.model.AddonDetails
import app.opentv.data.model.AddonManifest
import app.opentv.data.model.AddonTitle
import app.opentv.data.model.StremioStream
import app.opentv.data.remote.server.PlexConnections
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** What came of asking an add-on, when it wasn't an answer. [code] is the web server's, if it gave one. */
class AddonException(val problem: AddonProblem, val code: Int? = null, cause: Throwable? = null) :
    IOException("$problem${code?.let { " $it" }.orEmpty()}", cause)

enum class AddonProblem {
    /** No such address could exist. */
    ADDRESS,
    UNREACHABLE,
    /** It answered with an error. */
    REFUSED,
    /** Something is there, but it isn't an add-on, or not one that can be made sense of. */
    NOT_UNDERSTOOD,
}

/** What an add-on has to play for a title: [playable], and how much [elsewhere] only a torrent client or a browser could open. */
data class AddonStreams(val playable: List<StremioStream>, val elsewhere: Int = 0)

/**
 * A thin, read-only client for the open Stremio add-on protocol — the same protocol Stremio and
 * many Kodi add-ons speak. OpenTV ships with no add-ons and hosts no content; this only talks to
 * manifest URLs the user has pasted in themselves.
 *
 * Debrid-backed add-ons resolve a title to a direct URL internally (using the debrid key baked into
 * the user's personalised manifest URL), so OpenTV never handles a debrid key and never touches a
 * torrent — it just plays the URL the add-on hands back.
 *
 * An address can have such a key in it, so none is ever written to the log.
 *
 * @throws AddonException from all of these.
 */
class StremioClient(http: OkHttpClient) {

    private val http = http.newBuilder()
        // Finding streams can take an add-on a while: it asks other services in turn.
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun manifest(address: String): AddonManifest = readManifest(manifestText(address))

    /** The manifest as it was sent, once it has proved to be one. */
    suspend fun manifestText(address: String): String {
        val text = fetch(address.toHttpUrlOrNull() ?: throw AddonException(AddonProblem.ADDRESS))
        readManifest(text)
        return text
    }

    fun readManifest(text: String): AddonManifest =
        StremioAnswers.manifest(read(text)) ?: throw AddonException(AddonProblem.NOT_UNDERSTOOD)

    /** [extras] narrow the list down, or have it start further on: see [AddonCatalog]. */
    suspend fun titles(address: String, catalog: AddonCatalog, extras: Map<String, String> = emptyMap()): List<AddonTitle> =
        StremioAnswers.titles(ask(address, "catalog", catalog.type, catalog.id, extras), catalog.type)

    /** Null if the add-on doesn't know the title. */
    suspend fun details(address: String, type: String, id: String): AddonDetails? =
        askFor(address, "meta", type, id)?.let { StremioAnswers.details(it, type) }

    /**
     * What [address] offers for a video: for a film the title's own id, an IMDb number such as
     * `tt1234567` in most add-ons, and `tt1234567:1:3` for the third episode of a first season.
     */
    suspend fun streams(address: String, addonName: String, type: String, id: String): AddonStreams =
        askFor(address, "stream", type, id)?.let { StremioAnswers.streams(it, addonName) } ?: AddonStreams(emptyList())

    /** [ask], with null for something the add-on has never heard of. */
    private suspend fun askFor(address: String, resource: String, type: String, id: String): JsonObject? = try {
        ask(address, resource, type, id)
    } catch (e: AddonException) {
        if (e.code == 404) null else throw e
    }

    private suspend fun ask(
        address: String,
        resource: String,
        type: String,
        id: String,
        extras: Map<String, String> = emptyMap(),
    ): JsonObject = read(
        fetch(StremioAddress.of(address, resource, type, id, extras) ?: throw AddonException(AddonProblem.ADDRESS)),
    )

    private fun read(text: String): JsonObject = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (e: SerializationException) {
        null
    } ?: throw AddonException(AddonProblem.NOT_UNDERSTOOD)

    /** Leaving the page that asked drops the connection. */
    private suspend fun fetch(url: HttpUrl): String = withContext(Dispatchers.IO) {
        val call = http.newCall(Request.Builder().url(url).header("User-Agent", "OpenTV").header("Accept", "application/json").build())
        suspendCancellableCoroutine { waiting ->
            waiting.invokeOnCancellation { call.cancel() }
            waiting.resumeWith(
                runCatching {
                    try {
                        call.execute().use { response ->
                            if (!response.isSuccessful) throw AddonException(AddonProblem.REFUSED, response.code)
                            val source = response.body?.source() ?: throw AddonException(AddonProblem.NOT_UNDERSTOOD)
                            if (source.request(LONGEST_ANSWER + 1)) throw AddonException(AddonProblem.NOT_UNDERSTOOD)
                            source.readUtf8()
                        }
                    } catch (e: AddonException) {
                        throw e
                    } catch (e: IOException) {
                        throw AddonException(AddonProblem.UNREACHABLE, cause = e)
                    }
                },
            )
        }
    }

    private companion object {
        /** A show with a thousand episodes stays well under a megabyte. */
        const val LONGEST_ANSWER = 24L * 1024 * 1024
    }
}

/** Where to ask an add-on for something, going by the address of its manifest. */
internal object StremioAddress {

    /**
     * What somebody typed or pasted as the address of a manifest, or null if it can't be one. Links
     * that would open Stremio are taken too, and so are an add-on's own page and its set-up page.
     */
    fun tidied(typed: String): String? {
        val text = typed.trim().replace(Regex("^stremio://", RegexOption.IGNORE_CASE), "")
        val url = when {
            "://" in text -> text.toHttpUrlOrNull()
            // One that runs on something at home hardly ever has a certificate.
            else -> "https://$text".toHttpUrlOrNull()?.let { if (isAtHome(it.host)) "http://$text".toHttpUrlOrNull() else it }
        } ?: return null
        val path = url.encodedPath.trimEnd('/')
        if (path.endsWith("/$MANIFEST")) return url.toString()
        return url.newBuilder().encodedPath("${path.removeSuffix("/configure")}/$MANIFEST").build().toString()
    }

    private fun isAtHome(host: String): Boolean =
        PlexConnections.isPrivate(host) || host.endsWith(".local") || ('.' !in host && ':' !in host)

    fun of(address: String, resource: String, type: String, id: String, extras: Map<String, String> = emptyMap()): HttpUrl? {
        val manifest = address.trim().toHttpUrlOrNull() ?: return null
        val base = manifest.encodedPath.removeSuffix(MANIFEST).trimEnd('/')
        val parts = listOf(resource, type, id).map(::encoded) +
            listOfNotNull(extras.entries.joinToString("&") { (name, value) -> "${encoded(name)}=${encoded(value)}" }.ifEmpty { null })
        // A query belongs to the add-on, which may keep the viewer's settings there: it goes along.
        return manifest.newBuilder().encodedPath("$base/${parts.joinToString("/")}.json").build()
    }

    /** As `encodeURIComponent` does it, which is what add-ons are written for: "tt1:2:3" goes out as "tt1%3A2%3A3". */
    private fun encoded(text: String): String = buildString {
        for (byte in text.toByteArray()) {
            val char = byte.toInt().toChar()
            if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-_.!~*'()") append(char)
            else append('%').append("%02X".format(byte))
        }
    }

    private const val MANIFEST = "manifest.json"
}
