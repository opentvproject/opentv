/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.core.AppSettings
import app.opentv.data.antenna.ANTENNA_ID
import app.opentv.data.model.Category

/**
 * The Live TV categories hidden behind the parental PIN (Settings → Parental controls).
 *
 * A lock goes by name. So it holds at every provider that has the category, for a provider that was
 * removed and added again, on another device, and whichever way the playlist is shown:
 *  - merged, it is the name categories are folded under ([liveGroupKey]);
 *  - original, it is the category's whole name ([wholeName]), so that locking "US| SPORTS" leaves
 *    "UK| SPORTS" alone.
 *
 * Up to 0.15.8 the original list stored the provider's number for the category, which another provider
 * uses for something else, and the merged one a key that left out every letter but a to z
 * ([formerLiveGroupKey]). Those locks still count until they are switched off: an update must not open
 * what was closed.
 */
data class CategoryLocks(
    /** As stored: [AppSettings.hiddenCategories]. */
    private val keys: Set<String>,
    /** Whether the playlist is shown the way the provider has it. */
    private val original: Boolean,
) {
    val isEmpty get() = keys.isEmpty()

    fun holds(category: Category): Boolean = !isEmpty && keysOf(category).any { it in keys }

    /**
     * What to store once [categories], one entry of the list, are locked too. One that is really called
     * "RU" goes by its whole name, where `ru` would lock the "RU| НОВОСТИ" among [all] along with it.
     */
    fun with(categories: List<Category>, all: List<Category>): Set<String> {
        val taken = all.filter { it !in categories }.flatMapTo(HashSet(), ::keysOf)
        return keys + categories.map { category ->
            liveGroupKey(category).takeIf { !original && it !in taken } ?: wholeName(category)
        }
    }

    /**
     * What to store once [categories] are open again. What locked them may have locked others of [all]
     * too, by a name or a number they share. Those stay locked, under their own names.
     */
    fun without(categories: List<Category>, all: List<Category>): Set<String> {
        val rest = copy(keys = keys - categories.flatMapTo(HashSet(), ::keysOf))
        val opened = categories.mapTo(HashSet(), ::wholeName)
        return rest.keys + all.filter { holds(it) && !rest.holds(it) }.map(::wholeName).filter { it !in opened }
    }

    private fun keysOf(category: Category): List<String> =
        listOfNotNull(
            liveGroupKey(category), formerLiveGroupKey(category), wholeName(category), category.id.takeIf { original },
        )

    companion object {
        val NONE = CategoryLocks(emptySet(), original = false)

        /** The [stored] locks, for a playlist shown in [mode]. */
        fun of(stored: Set<String>, mode: AppSettings.PlaylistMode) =
            CategoryLocks(stored, original = mode == AppSettings.PlaylistMode.ORIGINAL)

        /** Marked as a name, so it can't be taken for a folded name or a provider's number. */
        private fun wholeName(category: Category): String =
            if (category.sourceId == ANTENNA_ID) liveGroupKey(category) else "name:" + category.name.trim().lowercase()

        /**
         * Gives the locks that only have a provider's number the names as well, so they hold in the
         * merged list too. For the first start with a version that knows names; [live] is what is stored.
         */
        fun nameTheNumbered(settings: AppSettings, live: List<Category>) {
            if (settings.playlistMode.value != AppSettings.PlaylistMode.ORIGINAL) return
            val stored = settings.hiddenCategories.value
            val numbered = live.filter { it.id in stored }
            if (numbered.isNotEmpty()) settings.setHiddenCategories(stored + numbered.map(::wholeName))
        }
    }
}
