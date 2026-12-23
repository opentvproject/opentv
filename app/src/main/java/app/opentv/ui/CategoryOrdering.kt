/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import app.opentv.core.AppSettings
import app.opentv.data.model.Category
import app.opentv.data.parser.ChannelNameNormalizer
import app.opentv.data.repo.formerLiveGroupKey
import app.opentv.data.repo.liveGroupKey

/** The entries [raw] makes in a list of live categories: folded by name, or in original mode one each. */
internal fun liveCategoryGroups(
    raw: List<Category>,
    mode: AppSettings.PlaylistMode,
): List<ChannelsViewModel.CategoryGroup> =
    if (mode == AppSettings.PlaylistMode.ORIGINAL) {
        raw.map { category ->
            // Two providers can use one number for different things, so only both together are the key.
            // The viewer's order knows the number alone.
            val own = AppSettings.categoryKey(category.sourceId, category.id)
            ChannelsViewModel.CategoryGroup(own, category.name, listOf(category.id), listOf(own), orderKey = category.id)
        }
    } else {
        foldLiveCategories(raw)
    }

/**
 * Folds codec-split provider categories into one logical entry each — 'UK| GENERAL HD/RAW' and
 * 'UK| GENERAL hevc' become a single "General" that filters across every category underneath at once.
 */
internal fun foldLiveCategories(raw: List<Category>): List<ChannelsViewModel.CategoryGroup> =
    raw.groupBy(::liveGroupKey).map { (key, members) ->
        ChannelsViewModel.CategoryGroup(
            key = key,
            label = ChannelNameNormalizer.normalize(members.first().name).baseName,
            ids = members.map { it.id }.distinct(),
            categoryKeys = members.map { AppSettings.categoryKey(it.sourceId, it.id) },
            formerOrderKey = formerLiveGroupKey(members.first()),
        )
    }

internal fun sortLiveCategories(
    groups: List<ChannelsViewModel.CategoryGroup>,
    order: List<String>,
): List<ChannelsViewModel.CategoryGroup> {
    if (order.isEmpty()) return groups
    val orderMap = order.withIndex().associate { it.value to it.index }
    return groups.sortedBy { orderMap[it.orderKey] ?: orderMap[it.formerOrderKey] ?: (Int.MAX_VALUE / 2) }
}

internal fun sortVodCategories(categories: List<Category>, order: List<String>): List<Category> {
    if (order.isEmpty()) return categories
    val orderMap = order.withIndex().associate { it.value to it.index }
    return categories.sortedWith(
        compareBy<Category> { category ->
            orderMap["${category.sourceId}:${category.id}"]
                ?: orderMap[category.id]
                ?: orderMap[category.name]
                ?: (Int.MAX_VALUE / 2 + category.sortIndex)
        }.thenBy { it.name },
    )
}

internal fun isVodCategoryHidden(category: Category, hidden: Set<String>): Boolean =
    "${category.sourceId}:${category.id}" in hidden || category.id in hidden || category.name in hidden

/** Reorders the visible subset without dropping saved entries hidden by the current source filter. */
internal fun reorderVisibleCategories(
    visibleKeys: List<String>,
    savedOrder: List<String>,
    key: String,
    delta: Int,
): List<String>? {
    val oldIndex = visibleKeys.indexOf(key)
    val newIndex = oldIndex + delta
    if (oldIndex < 0 || newIndex !in visibleKeys.indices) return null

    val reordered = visibleKeys.toMutableList()
    reordered.add(newIndex, reordered.removeAt(oldIndex))
    val reorderedKeys = reordered.toSet()
    val remaining = ArrayDeque(reordered)
    return buildList {
        for (savedKey in savedOrder) {
            if (savedKey in reorderedKeys && remaining.isNotEmpty()) add(remaining.removeFirst())
            else add(savedKey)
        }
        addAll(remaining)
    }
}
