/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.core.AppSettings
import app.opentv.data.antenna.ANTENNA_ID
import app.opentv.data.model.Category
import app.opentv.data.parser.ChannelNameNormalizer

/**
 * The key a provider category folds under in the Live TV rail, the Categories screen and the sync
 * bundle. Codec variants of one channel group ("UK| GENERAL HD" and "UK| GENERAL RAW") share it.
 */
fun liveGroupKey(category: Category): String =
    if (category.sourceId == ANTENNA_ID) TUNER_KEY else ChannelNameNormalizer.normalize(category.name).groupKey.ifEmpty { category.id }

/**
 * The TV tuner's category goes by this, whatever it is called. Its name is in the app's language: by that, a lock would be off
 * as soon as the language is changed. No folded name has a colon in it.
 */
private const val TUNER_KEY = "tv:tuner"

/**
 * What [liveGroupKey] was up to 0.15.8, when it knew the letters a to z and no others: `ru` for
 * "RU| НОВОСТИ", the provider's number for "НОВОСТИ". The viewer's stored choices can still go by it.
 */
fun formerLiveGroupKey(category: Category): String =
    if (category.sourceId == ANTENNA_ID) TUNER_KEY else ChannelNameNormalizer.normalize(category.name).formerKey.ifEmpty { category.id }

/** What the entry of a list of categories is called for which [category] stands: without the country, and without HD or RAW. */
fun liveGroupLabel(category: Category): String =
    if (category.sourceId == ANTENNA_ID) category.name else ChannelNameNormalizer.normalize(category.name).baseName

/**
 * The Live TV groups the user has switched off, as group keys. A group counts only when every provider
 * category folded into it is off. This is the form a sync bundle carries, because a source id means
 * nothing on another device but a group name does. A TV's own tuner is that TV's business.
 */
fun offLiveGroupKeys(off: Set<String>, live: List<Category>): List<String> =
    live.filter { it.sourceId != ANTENNA_ID }.groupBy { liveGroupKey(it) }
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
    val groups = live.groupBy(::liveGroupKey)
    // Only for a key that no category goes by today: "RU" switched off elsewhere isn't "RU| НОВОСТИ".
    val former = live.groupBy(::formerLiveGroupKey)
    val matched = hidden.mapNotNull { key -> (groups[key] ?: former[key])?.let { key to it } }.toMap()
    if (matched.isEmpty()) return
    settings.setCategoriesOff(matched.values.flatten().map { AppSettings.categoryKey(it.sourceId, it.id) }, true)
    settings.setUserHiddenLiveCategories(hidden - matched.keys)
}
