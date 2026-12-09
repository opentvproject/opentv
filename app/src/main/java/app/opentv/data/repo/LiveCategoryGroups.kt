/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.core.AppSettings
import app.opentv.data.model.Category
import app.opentv.data.parser.ChannelNameNormalizer

/**
 * The key a provider category folds under in the Live TV rail, the Categories screen and the sync
 * bundle. Codec variants of one channel group ("UK| GENERAL HD" and "UK| GENERAL RAW") share it.
 */
fun liveGroupKey(category: Category): String =
    ChannelNameNormalizer.normalize(category.name).groupKey.ifEmpty { category.id }

/**
 * The Live TV groups the user has switched off, as group keys. A group counts only when every provider
 * category folded into it is off. This is the form a sync bundle carries, because a source id means
 * nothing on another device but a group name does.
 */
fun offLiveGroupKeys(off: Set<String>, live: List<Category>): List<String> =
    live.groupBy { liveGroupKey(it) }
        .filter { (_, members) -> members.all { AppSettings.categoryKey(it.sourceId, it.id) in off } }
        .keys
        .toList()

/**
 * Moves Live TV groups hidden as group keys into the switched-off set, the one store the rail, the
 * channel managers and the sync all read. Every provider category in a hidden group goes off with it.
 *
 * This covers the old `user_hidden_live_cats` list from before Settings → Categories shared the
 * switched-off store, and the groups a sync bundle brings from another device. It does nothing until
 * the catalogue has categories. A hidden group that matches none of them yet (its provider isn't
 * synced, or is disabled) stays in the list, so a later sync can still apply it.
 */
fun migrateLiveHiddenCategories(settings: AppSettings, live: List<Category>) {
    val hidden = settings.userHiddenLiveCategories.value
    if (hidden.isEmpty() || live.isEmpty()) return
    val matched = live.filter { liveGroupKey(it) in hidden }
    if (matched.isEmpty()) return
    settings.setCategoriesOff(matched.map { AppSettings.categoryKey(it.sourceId, it.id) }, true)
    settings.setUserHiddenLiveCategories(hidden - matched.map { liveGroupKey(it) }.toSet())
}
