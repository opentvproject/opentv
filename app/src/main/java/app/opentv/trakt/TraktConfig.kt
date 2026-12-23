/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.content.Context
import app.opentv.BuildConfig

/** Where Trakt is, and the id this app is registered there under. The id is public. */
data class TraktConfig(
    val clientId: String,
    val api: String = "https://api.trakt.tv",
    val signIn: String = "https://auth.trakt.tv",
) {
    companion object {
        /** Null when this copy of the app was built without an id. Nothing of Trakt shows or runs then. */
        fun of(context: Context): TraktConfig? = of(
            BuildConfig.TRAKT_CLIENT_ID,
            if (!BuildConfig.DEBUG) null else { name ->
                context.getSharedPreferences("opentv_settings", Context.MODE_PRIVATE).getString(name, null)
            },
        )

        /**
         * A debug build can be pointed at a pretend Trakt: `debug_trakt_base` is then the address of
         * both its halves. [debugSetting] is null in a release build, which ignores both settings.
         */
        internal fun of(builtIn: String, debugSetting: ((name: String) -> String?)?): TraktConfig? {
            fun setting(name: String) = debugSetting?.invoke(name)?.trim()?.ifEmpty { null }
            val id = setting("debug_trakt_client_id") ?: builtIn.trim().ifEmpty { return null }
            val base = setting("debug_trakt_base")?.trimEnd('/') ?: return TraktConfig(id)
            return TraktConfig(id, api = base, signIn = base)
        }
    }
}
