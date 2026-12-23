/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import android.content.Context
import app.opentv.BuildConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where OpenSubtitles is, and the key this app is known by there.
 *
 * One key for the whole app is their rule: they shut out apps that ask each viewer to bring one. A
 * viewer who wants more than a few downloads a day signs in with an account of their own instead.
 */
internal class OpenSubtitlesConfig(
    val apiKey: String,
    private val api: HttpUrl = "https://api.opensubtitles.com/api/v1".toHttpUrl(),
) {
    /**
     * The API on [host], which is what a viewer may be told to use when they sign in. Anywhere but at
     * OpenSubtitles itself it stays where it is: what is sent there has the viewer's login in it.
     */
    fun at(host: String?): HttpUrl =
        if (host == null || !host.isTheirs() || !api.host.isTheirs()) api
        else runCatching { api.newBuilder().host(host).build() }.getOrDefault(api)

    private fun String.isTheirs() = endsWith(".opensubtitles.com")

    companion object {
        /** Null when this copy of the app was built without a key. Nothing of OpenSubtitles shows or runs then. */
        fun of(context: Context): OpenSubtitlesConfig? = of(
            BuildConfig.OPENSUBTITLES_API_KEY,
            if (!BuildConfig.DEBUG) null else { name ->
                context.getSharedPreferences("opentv_settings", Context.MODE_PRIVATE).getString(name, null)
            },
        )

        /** [debugSetting] can point a debug build at a pretend OpenSubtitles. It is null in a release build. */
        fun of(builtIn: String, debugSetting: ((name: String) -> String?)?): OpenSubtitlesConfig? {
            fun setting(name: String) = debugSetting?.invoke(name)?.trim()?.ifEmpty { null }
            val key = setting("debug_opensubtitles_key") ?: builtIn.trim().ifEmpty { return null }
            val base = setting("debug_opensubtitles_base")?.toHttpUrlOrNull() ?: return OpenSubtitlesConfig(key)
            return OpenSubtitlesConfig(key, base)
        }
    }
}
