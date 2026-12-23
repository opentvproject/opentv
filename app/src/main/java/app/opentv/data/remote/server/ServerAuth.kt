/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import java.net.URLEncoder
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/** How this app introduces itself to a media server. */
data class ServerDevice(
    /** What the server's owner sees in its list of devices. */
    val name: String,
    /** Random, made once per install. Not a hardware id. */
    val id: String,
    val appVersion: String,
)

/**
 * Sends each media server its own token, and nobody else.
 *
 * A stream, poster or subtitle address never carries the token (see [MediaServerApi]). This adds it
 * as a header at the last moment. It is a *network* interceptor, so it looks at every hop: a server
 * that redirects to another host does not take the token with it.
 */
class ServerAuth(
    private val device: ServerDevice,
    /** The signed-in media servers. Called for every request, so it has to be cheap. */
    private val sources: () -> List<Source>,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val source = sources().firstOrNull { it.kind.isMediaServer && covers(it.url, request.url) }
            ?: return chain.proceed(request)
        val token = source.authToken?.takeIf { it.isNotBlank() } ?: return chain.proceed(request)
        val headers = headers(source.kind, token, device)
        // A client that is signing in, or has just been given a new token, sets its own.
        if (headers.keys.any { request.header(it) != null }) return chain.proceed(request)
        val signed = request.newBuilder().apply { headers.forEach { (name, value) -> header(name, value) } }.build()
        return chain.proceed(signed)
    }

    companion object {
        const val PRODUCT = "OpenTV"

        /** Whether [url] is on the server at [baseUrl]: same scheme, host and port, and under its path. */
        fun covers(baseUrl: String, url: HttpUrl): Boolean {
            val base = baseUrl.toHttpUrlOrNull() ?: return false
            if (base.scheme != url.scheme || base.host != url.host || base.port != url.port) return false
            val prefix = base.encodedPath.trimEnd('/')
            return prefix.isEmpty() || url.encodedPath == prefix || url.encodedPath.startsWith("$prefix/")
        }

        /**
         * The headers that identify this app and, once signed in, the user. With no [token] they
         * are what the sign-in calls themselves need.
         */
        fun headers(kind: SourceKind, token: String?, device: ServerDevice): Map<String, String> = when (kind) {
            // One header with everything in it. Jellyfin 12 accepts no other form.
            SourceKind.JELLYFIN -> mapOf("Authorization" to mediaBrowser("MediaBrowser", token, device))
            SourceKind.EMBY -> buildMap {
                put("X-Emby-Authorization", mediaBrowser("Emby", null, device))
                if (!token.isNullOrBlank()) put("X-Emby-Token", token)
            }
            SourceKind.PLEX -> buildMap {
                put("X-Plex-Client-Identifier", device.id)
                put("X-Plex-Product", PRODUCT)
                put("X-Plex-Version", device.appVersion)
                put("X-Plex-Platform", "Android")
                put("X-Plex-Device-Name", headerSafe(device.name))
                if (!token.isNullOrBlank()) put("X-Plex-Token", token)
            }
            else -> emptyMap()
        }

        private fun mediaBrowser(scheme: String, token: String?, device: ServerDevice): String = buildString {
            append(scheme).append(' ')
            if (!token.isNullOrBlank()) append("Token=\"").append(encoded(token)).append("\", ")
            append("Client=\"").append(PRODUCT).append("\", ")
            append("Device=\"").append(encoded(device.name)).append("\", ")
            append("DeviceId=\"").append(encoded(device.id)).append("\", ")
            append("Version=\"").append(encoded(device.appVersion)).append('"')
        }

        /** Values are URL-encoded: a device called `Lounge "TV"` must not end the value early. */
        private fun encoded(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        /** Header values are printable ASCII; OkHttp refuses anything else outright. */
        private fun headerSafe(value: String): String =
            value.filter { it in ' '..'~' }.trim().ifEmpty { PRODUCT }
    }
}
