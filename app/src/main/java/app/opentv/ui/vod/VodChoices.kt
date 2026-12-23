/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import app.opentv.data.model.Addon
import app.opentv.data.model.Source

/**
 * What there is to choose from at the top of Movies or Shows: the providers that have any, and the
 * Stremio add-ons with lists of their own.
 */
data class VodChoices(
    val providers: List<Source> = emptyList(),
    val addons: List<Addon> = emptyList(),
    /** By number, or null for every provider at once. */
    private val chosen: Long? = null,
) {
    /** The lists of an add-on fill the page. Where no provider has anything for it, those of the first one do. */
    val addon: Addon? =
        addons.firstOrNull { it.id == chosen } ?: if (chosen == null && providers.isEmpty()) addons.firstOrNull() else null

    /** The one that was chosen, or null for all of them. */
    val provider: Long? = chosen.takeIf { addon == null }

    /** Whether what was chosen is still to be had. */
    val isValid: Boolean = chosen == null || addon != null || providers.any { it.id == chosen }

    /** By number and name, null standing for [everyProvider]. Empty if there is nothing to choose. */
    fun entries(everyProvider: String): List<Pair<Long?, String>> = buildList {
        if (providers.size > 1) add(null to everyProvider)
        providers.mapTo(this) { it.id to it.name }
        addons.mapTo(this) { it.id to it.name }
    }.takeIf { it.size > 1 }.orEmpty()

    fun isShown(entry: Long?): Boolean = when {
        addon != null -> entry == addon.id
        provider != null -> entry == provider
        // The only one there is, is every one there is.
        else -> entry == null || entry == providers.singleOrNull()?.id
    }
}
