/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo.server

import app.opentv.data.model.PlaybackPosition
import app.opentv.data.remote.server.ServerWatch
import kotlin.math.abs

/**
 * Settles where the viewer is in each title of a list, between what this device has kept and what
 * the server says.
 *
 * The server is what all their devices have in common, so it is usually right. This device knows
 * better when it was used last, or when the server hasn't been told yet.
 */
internal object WatchMerge {

    class Outcome(
        /** Positions to store here. */
        val save: List<PlaybackPosition>,
        /** Media keys whose tick goes, because it was taken away on another device. */
        val forget: List<String>,
        /** What the server has to be told, by its own id for the title. Null is "not watched". */
        val tell: Map<String, PlaybackPosition?>,
    )

    /**
     * @param titles every title of the list: the server's id for it, and its media key here.
     * @param watched the server's answer. A title that isn't in it hasn't been watched.
     * @param here what this device has, by media key.
     */
    fun settle(
        profileId: Long,
        titles: Map<String, String>,
        watched: List<ServerWatch>,
        here: Map<String, PlaybackPosition>,
        note: ServerNotes.Note,
    ): Outcome {
        val server = watched.associateBy { it.itemId }
        val save = ArrayList<PlaybackPosition>()
        val forget = ArrayList<String>()
        val tell = LinkedHashMap<String, PlaybackPosition?>()
        for ((itemId, key) in titles) {
            val mine = here[key]
            if (key in note.untold) {
                tell[itemId] = mine
                continue
            }
            val theirs = server[itemId]?.let { position(profileId, key, it) }
            when {
                theirs == null -> if (mine?.isFinished == true && itemId in note.played) forget += key
                mine == null -> save += theirs
                same(mine, theirs) -> Unit
                theirs.updatedAtMillis > mine.updatedAtMillis -> save += theirs
            }
        }
        return Outcome(save, forget, tell)
    }

    /** Part-way comes before watched: someone watching a film for the second time is part-way through it. */
    private fun position(profileId: Long, key: String, watch: ServerWatch): PlaybackPosition? = when {
        watch.positionMillis > 0 && watch.durationMillis > 0 ->
            PlaybackPosition(profileId, key, watch.positionMillis, watch.durationMillis, watch.lastPlayedMillis)
        watch.played -> PlaybackPosition.watched(profileId, key, watch.lastPlayedMillis)
        else -> null
    }

    private fun same(a: PlaybackPosition, b: PlaybackPosition): Boolean =
        if (a.isFinished || b.isFinished) a.isFinished == b.isFinished
        else abs(a.positionMillis - b.positionMillis) < CLOSE_MILLIS

    private const val CLOSE_MILLIS = 5_000L
}
