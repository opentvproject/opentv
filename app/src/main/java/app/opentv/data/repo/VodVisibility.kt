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
 * The hidden ones among [categories], a line for each with its provider and its number: the way every
 * query that lists films or shows takes them. A title carries only its category's number, so a hide by
 * name is looked up here. Empty when nothing is hidden.
 */
internal fun closedTitles(categories: List<Category>, hidden: Set<String>): String =
    categories.filter { isVodCategoryHidden(it, hidden) }.takeIf { it.isNotEmpty() }
        ?.joinToString("\n", "\n", "\n") { "${it.sourceId}:${it.id}" }.orEmpty()
