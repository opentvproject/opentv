/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import app.opentv.data.repo.Addons
import app.opentv.data.repo.TitleIdentity
import app.opentv.player.WatchEvent
import app.opentv.player.WatchEvent.Kind
import app.opentv.player.WatchListener
import kotlin.math.floor
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Tells Trakt what a signed-in viewer is watching while they watch it, and passes ticks put on and
 * taken off by hand to the sync.
 */
internal class TraktScrobbler(
    private val accounts: TraktAccounts,
    private val session: TraktSession,
    private val sync: TraktSync,
    /** Finds out what a media key stands for, asking the provider if need be. */
    private val identify: suspend (mediaKey: String) -> TitleIdentity?,
    /** The same from what is stored, for when the provider is too slow about it. */
    private val identifyStored: suspend (mediaKey: String) -> TitleIdentity?,
    private val syncSoon: (profileId: Long, inMillis: Long) -> Unit,
    private val now: () -> Long,
) : WatchListener {

    /** What was last looked up. A viewing is a dozen events about the same title. */
    private var current: Pair<String, TraktTitle>? = null

    override suspend fun onWatch(event: WatchEvent) {
        if (accounts[event.profileId] == null) return
        when (event.kind) {
            Kind.START, Kind.RESUME -> tell("start", event)
            Kind.PAUSE -> tell("pause", event)
            Kind.STOP -> tell("stop", event)
            // Trakt knows how long a title is, and works out by itself where a viewer has got to.
            Kind.PROGRESS -> Unit
            Kind.MARKED_WATCHED, Kind.MARKED_UNWATCHED -> {
                sync.marked(event.profileId, event.mediaKey, watched = event.kind == Kind.MARKED_WATCHED)
                syncSoon(event.profileId, SECOND_THOUGHTS_MILLIS)
            }
        }
    }

    private suspend fun tell(action: String, event: WatchEvent) {
        val account = accounts[event.profileId] ?: return
        if (!account.send || account.tokens == null) return
        val title = title(event.mediaKey) ?: return
        val percent = if (event.durationMillis <= 0) 0.0
        else (100.0 * event.positionMillis / event.durationMillis).coerceIn(0.0, 100.0)
        // To two decimals, and never up: 79.999 is not 80.
        val body = title.scrobble(floor(percent * 100) / 100)
        try {
            val answer = session.call(event.profileId) { scrobble(it, action, body) }
            if (answer.watched) sync.told(event.profileId, event.mediaKey, answer.atSeconds)
        } catch (e: TraktException) {
            accounts.change(event.profileId) { it?.copy(last = TraktResult(now(), problem = e.problem, code = e.code)) }
            throw e
        } finally {
            // Whether or not it got through: the sync finds out what Trakt has, and makes up the rest.
            if (action == "stop" && percent >= TraktClient.WATCHED_PERCENT) syncSoon(event.profileId, SETTLING_MILLIS)
        }
    }

    private suspend fun title(mediaKey: String): TraktTitle? {
        // Recordings and catch-up go through the same player, and are nothing Trakt knows.
        if (!mediaKey.startsWith("movie:") && !mediaKey.startsWith("ep:") && !Addons.isKey(mediaKey)) return null
        current?.let { (key, title) -> if (key == mediaKey) return title }
        val identity = withTimeoutOrNull(IDENTIFY_MILLIS) { identify(mediaKey) } ?: identifyStored(mediaKey)
        return identity?.forTrakt()?.also { current = mediaKey to it }
    }

    private fun TraktTitle.scrobble(progress: Double) =
        if (isMovie) ScrobbleBody(progress, movie = media)
        else ScrobbleBody(progress, show = media, episode = ScrobbleBody.Episode(season!!, number!!))

    private companion object {
        /** Long enough to undo a press on the wrong thing before Trakt hears of it. */
        const val SECOND_THOUGHTS_MILLIS = 5_000L

        /** Leaves the player time to save where it stopped, and Trakt to put the title on its list. */
        const val SETTLING_MILLIS = 10_000L

        const val IDENTIFY_MILLIS = 20_000L
    }
}
