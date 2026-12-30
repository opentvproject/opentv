/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.core.AppSettings
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.StreamKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * What the viewer has closed off in Live TV. Every list of channels goes by these, wherever it gets
 * them from: the guide, Search, Radio, Sports, the player's own list.
 *
 * Channels hidden one by one are not in here: they are the database's job, and every query skips them.
 */
data class ViewerRules(
    /** Categories switched off, as [AppSettings.categoryKey]s. */
    val off: Set<String> = emptySet(),
    /** Categories hidden behind the parental PIN: none while this session is unlocked. */
    val behindPin: CategoryLocks = CategoryLocks.NONE,
    /** Channels locked with the PIN, as [AppSettings.channelLockKey]s. */
    val locked: Set<String> = emptySet(),
) {
    /** The rules worked out against the categories there are. */
    fun over(categories: List<Category>): VisibleChannels {
        val hidden = categories.filter { it.kind == StreamKind.LIVE && behindPin.holds(it) }
        return VisibleChannels(off + hidden.map { AppSettings.categoryKey(it.sourceId, it.id) }, locked)
    }

    companion object {
        /** The rules as they stand, and again whenever the viewer changes one. */
        fun observe(settings: AppSettings): Flow<ViewerRules> =
            combine(
                settings.offCategories,
                combine(settings.hiddenCategories, settings.playlistMode, settings.hiddenUnlocked) { keys, mode, unlocked ->
                    if (unlocked) CategoryLocks.NONE else CategoryLocks.of(keys, mode)
                },
                // A lock without a PIN locks nothing.
                combine(settings.lockedChannels, settings.pinIsSet) { keys, pin -> if (pin) keys else emptySet() },
                ::ViewerRules,
            ).distinctUntilChanged()
    }
}

/** Which channels may be listed. See [ViewerRules.over]. */
data class VisibleChannels internal constructor(
    /** Categories that are switched off or behind the PIN, as [AppSettings.categoryKey]s. */
    val closedCategories: Set<String>,
    private val lockedChannels: Set<String>,
) {
    /**
     * For a list that keeps the channels locked one by one: there it is the picture and sound that wait
     * for the PIN (#126). [shows] leaves those out as well.
     */
    fun lists(channel: Channel): Boolean = lists(channel.sourceId, channel.categoryId)

    fun lists(sourceId: Long, categoryId: String?): Boolean = isOpen(sourceId, categoryId)

    fun shows(channel: Channel): Boolean = shows(channel.sourceId, channel.categoryId, channel.streamId)

    fun shows(sourceId: Long, categoryId: String?, streamId: String): Boolean =
        isOpen(sourceId, categoryId) &&
            (lockedChannels.isEmpty() || AppSettings.channelLockKey(sourceId, streamId) !in lockedChannels)

    // Mostly nothing is closed, and a list can have tens of thousands of channels.
    private fun isOpen(sourceId: Long, categoryId: String?): Boolean =
        closedCategories.isEmpty() || AppSettings.categoryKey(sourceId, categoryId) !in closedCategories
}
