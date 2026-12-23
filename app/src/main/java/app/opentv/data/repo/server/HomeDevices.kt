/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo.server

import app.opentv.data.db.SourceDao
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.HdHomeRunApi
import app.opentv.data.remote.server.JellyfinApi
import app.opentv.data.remote.server.JellyfinException
import app.opentv.data.remote.server.ServerLogin
import kotlinx.coroutines.flow.first

/**
 * Turns a media server or a tuner of the user's own into a provider to save.
 *
 * Each of them has an id of its own, so one that is already here gets its new address and login
 * instead of being added a second time.
 */
class HomeDevices(
    private val sources: SourceDao,
    private val jellyfin: JellyfinApi,
    private val tuners: HdHomeRunApi,
) {
    /**
     * The provider for a server the user has just signed in to. [name] is theirs for it, if they
     * gave one. [replacing] is the provider they set out to sign in to again: if this turns out to
     * be another server (one that was installed afresh has a new id), it takes that one's place.
     */
    suspend fun provider(kind: SourceKind, login: ServerLogin, name: String = "", replacing: Source? = null): Source {
        val known = known(kind, login.serverId) ?: replacing?.takeIf { it.kind == kind }
        return (known ?: Source(name = login.serverName, kind = kind, url = login.url)).copy(
            name = name.trim().ifEmpty { known?.name.orEmpty() }.ifEmpty { login.serverName },
            url = login.url,
            // Only to show whose login it is. The password is never kept.
            username = login.userName,
            password = null,
            authToken = login.token,
            accountToken = login.accountToken,
            serverUserId = login.userId,
            serverId = login.serverId,
        )
    }

    suspend fun provider(tuner: HdHomeRunApi.Tuner, name: String = "", replacing: Source? = null): Source {
        val known = known(SourceKind.HDHOMERUN, tuner.id) ?: replacing?.takeIf { it.kind == SourceKind.HDHOMERUN }
        return (known ?: Source(name = tuner.name, kind = SourceKind.HDHOMERUN, url = tuner.url)).copy(
            name = name.trim().ifEmpty { known?.name.orEmpty() }.ifEmpty { tuner.name },
            url = tuner.url,
            serverId = tuner.id,
        )
    }

    /**
     * [draft] with everything there has to be in it. One that was filled in on a phone or in a
     * browser holds no more than an address and perhaps a login, so this is where the app looks
     * the tuner up or signs in to the server. Any other kind of provider comes back as it is.
     *
     * Throws when that fails, with a message fit to show.
     */
    suspend fun complete(draft: Source): Source = when {
        draft.kind == SourceKind.HDHOMERUN && draft.serverId == null -> provider(tuners.find(draft.url), draft.name)
        (draft.kind == SourceKind.JELLYFIN || draft.kind == SourceKind.EMBY) && draft.authToken == null -> {
            val username = draft.username?.trim().orEmpty()
            if (username.isEmpty()) throw JellyfinException("Type the username you sign in to the server with.")
            val address = jellyfin.findServer(draft.kind, draft.url)
            // A user without a password is allowed on both, and usual on a home server.
            provider(draft.kind, jellyfin.signIn(draft.kind, address, username, draft.password.orEmpty()), draft.name)
        }
        else -> draft
    }

    /**
     * Whether there is anything at the address in [draft], in a sentence to show. Throws when there
     * isn't. Only the address: signing in would end the login this device already has there.
     */
    suspend fun check(draft: Source): String? = when (draft.kind) {
        SourceKind.HDHOMERUN -> "Found ${tuners.find(draft.url).name}."
        SourceKind.JELLYFIN, SourceKind.EMBY -> {
            jellyfin.findServer(draft.kind, draft.url)
            "Found the server. Your login is checked when you add it."
        }
        else -> null
    }

    private suspend fun known(kind: SourceKind, serverId: String): Source? =
        if (serverId.isBlank()) null else sources.observeAll().first().firstOrNull { it.kind == kind && it.serverId == serverId }
}
