/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.data.model.Category

/**
 * Whether a Movies or Shows category is one the viewer hid. A hide is stored as `sourceId:id`, or,
 * from older versions and sync bundles, as the bare id or the category's name.
 */
internal fun isVodCategoryHidden(category: Category, hidden: Set<String>): Boolean =
    "${category.sourceId}:${category.id}" in hidden || category.id in hidden || category.name in hidden

/**
 * The hidden categories among [categories], as [vodCategoryKey]s. A title carries only its category's
 * id, so a hide by name has to be turned into ids against the categories there are.
 */
internal fun closedVodKeys(categories: List<Category>, hidden: Set<String>): Set<String> {
    if (hidden.isEmpty()) return emptySet()
    return categories.asSequence()
        .filter { isVodCategoryHidden(it, hidden) }
        .mapTo(HashSet()) { vodCategoryKey(it.sourceId, it.id) }
}

/** A Movies or Shows category, told apart from another provider's with the same id. */
internal fun vodCategoryKey(sourceId: Long, categoryId: String?): String = "$sourceId:$categoryId"
