/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import app.opentv.data.model.Source
import app.opentv.data.model.servers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * What the recordings under way leave room for.
 *
 * Most IPTV accounts allow one connection at a time. A second stream on the same account cuts the
 * recording, and can get the account banned. Another provider has a connection of its own.
 *
 * @param recording the providers that are being recorded from.
 */
class RecordingGuard(private val recording: Set<Long>, sources: List<Source>) {

    private val byId = sources.associateBy { it.id }

    /** The recorded providers whose connection a channel of provider [sourceId] would need as well. */
    fun sharedWith(sourceId: Long): Set<Long> = recording.filterTo(HashSet()) { it == sourceId || sameAccount(it, sourceId) }

    /**
     * Those of them that lose their recording when a channel of [sourceId] is watched. The user's own
     * server or tuner doesn't: it can have several channels open, and says so when there is no more room.
     */
    fun cutShortBy(sourceId: Long): Set<Long> =
        if (byId[sourceId]?.kind?.isOwn == true) emptySet() else sharedWith(sourceId)

    /** The same account may have been added twice, say as a login and again as a playlist. */
    private fun sameAccount(one: Long, other: Long): Boolean {
        val a = account(one) ?: return false
        val b = account(other) ?: return false
        return a.first.any(b.first::contains) && (a.second == b.second || a.second.isEmpty() || b.second.isEmpty())
    }

    /** Where the account is, which can be on several servers, and whose it is as far as that can be told. */
    private fun account(id: Long): Pair<List<String>, String>? {
        val source = byId[id] ?: return null
        val urls = source.servers.mapNotNull { it.trim().toHttpUrlOrNull() }.ifEmpty { return null }
        return urls.map { it.host } to source.username.orEmpty().ifBlank { urls.first().queryParameter("username").orEmpty() }
    }
}
