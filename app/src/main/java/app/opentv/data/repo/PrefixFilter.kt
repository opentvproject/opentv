/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.core.AppSettings
import app.opentv.data.model.Category
import app.opentv.data.parser.ChannelPrefix

/**
 * "Hide by prefix": works out what hiding every channel under some provider tags would change, without
 * changing anything. The screen shows [summarise] as the picker and [plan] as the confirmation list; only
 * after the user confirms is the plan applied (see `CatalogRepository.applyPrefixFilter`).
 *
 * Pure functions over lists so the rules below can be tested without a database.
 *
 * Rules:
 *  - Only channels the user can currently see are considered. A channel already hidden, or sitting in a
 *    category that is switched off, is ignored: it is not counted, not listed and not touched.
 *  - The tag is read from [PrefixRow.name], the provider's verbatim name. [PrefixRow.displayName] has the
 *    prefix already stripped.
 *  - A category is switched off only when this very plan leaves it with no visible channel. A category
 *    that was already empty, or still has a visible channel, is left alone.
 */
/**
 * The few columns of a channel this feature reads. A full `Channel` row carries URLs, logos and catch-up
 * fields, which on a catalogue of tens of thousands would be tens of megabytes held just to read a name.
 */
data class PrefixRow(
    val id: Long,
    val sourceId: Long,
    val categoryId: String?,
    val name: String,
    val displayName: String,
    val hidden: Boolean,
)

object PrefixFilter {

    /** How many example channel names the picker shows per tag. */
    const val SAMPLE_COUNT = 3

    /**
     * One row of the picker.
     *
     * @property code merged tag (`US` for both `US|` and `USA|`).
     * @property spellings the tags the provider actually wrote for it, tier included, so the picker can
     *   show `US, USA, US-VIP`.
     * @property count visible channels under this tag.
     * @property samples a few channel names so the user can judge what the tag means.
     */
    data class Group(
        val code: String,
        val spellings: List<String>,
        val count: Int,
        val samples: List<String>,
    )

    /**
     * What applying a selection would do.
     *
     * @property channels the channels that would be hidden, in the order given.
     * @property categories the categories that would end up empty and be switched off.
     * @property countByCode how many channels each selected code accounts for.
     * @property byCode the same channels split by code, so the review does not parse every name again.
     */
    data class Plan(
        val channels: List<PrefixRow>,
        val categories: List<Category>,
        val countByCode: Map<String, Int>,
        val byCode: Map<String, List<PrefixRow>> = emptyMap(),
    ) {
        val isEmpty: Boolean get() = channels.isEmpty()

        /** [AppSettings.categoryKey]s of [categories], ready for `AppSettings.setCategoriesOff`. */
        val categoryKeys: List<String> get() = categories.map { AppSettings.categoryKey(it.sourceId, it.id) }
    }

    internal class Entry(val row: PrefixRow, val parsed: ChannelPrefix.Parsed, val key: String)

    /**
     * The catalogue read once. Parsing every name is the costly part, and a tick in the picker used to
     * redo it for every channel on the main thread; slow TV boxes felt that. Build this off the main
     * thread, then [plan] only compares codes.
     */
    class Index internal constructor(
        private val tagged: List<Entry>,
        private val visibleByCategory: Map<String, Int>,
        private val offCategoryKeys: Set<String>,
    ) {
        /** The picker rows, most channels first. Channels with no prefix are not listed. */
        fun groups(): List<Group> {
            val byCode = LinkedHashMap<String, MutableList<Entry>>()
            for (e in tagged) byCode.getOrPut(e.parsed.code) { mutableListOf() }.add(e)
            return byCode.map { (code, rows) ->
                Group(
                    code = code,
                    // With the tier kept (`UK-SPORTS`): ticking UK takes those channels too, so the picker
                    // has to say so.
                    spellings = rows.map { e -> e.parsed.tier?.let { "${e.parsed.raw}-$it" } ?: e.parsed.raw }
                        .distinct().sorted(),
                    count = rows.size,
                    // Everything after the pipe: displayName only strips 2-3 letter tags, so for PRIME, TUBI
                    // and the like it would repeat the tag the row is already named after.
                    samples = rows.asSequence().map { sampleName(it.row) }.distinct().take(SAMPLE_COUNT).toList(),
                )
            }.sortedWith(compareByDescending<Group> { it.count }.thenBy { it.code })
        }

        /**
         * What hiding every visible channel under [selectedCodes] would change. [categories] is every live
         * category, used to name the ones that end up empty.
         */
        fun plan(categories: List<Category>, selectedCodes: Set<String>): Plan {
            if (selectedCodes.isEmpty()) return EMPTY
            val picked = tagged.filter { it.parsed.code in selectedCodes }
            if (picked.isEmpty()) return EMPTY

            val hiddenByCategory = HashMap<String, Int>()
            val counts = HashMap<String, Int>()
            val byCode = LinkedHashMap<String, MutableList<PrefixRow>>()
            for (e in picked) {
                hiddenByCategory.merge(e.key, 1, Int::plus)
                counts.merge(e.parsed.code, 1, Int::plus)
                byCode.getOrPut(e.parsed.code) { mutableListOf() }.add(e.row)
            }
            // Only a category this plan empties: it lost a channel and has none left standing.
            val emptied = categories.filter {
                val key = AppSettings.categoryKey(it.sourceId, it.id)
                val lost = hiddenByCategory[key] ?: return@filter false
                key !in offCategoryKeys && lost >= (visibleByCategory[key] ?: 0)
            }
            return Plan(picked.map { it.row }, emptied, counts, byCode)
        }
    }

    private val EMPTY = Plan(emptyList(), emptyList(), emptyMap())

    private fun sampleName(row: PrefixRow): String =
        row.name.substringAfter('|').trim().ifEmpty { row.displayName }

    /** Parses [rows] once. Channels already hidden, or in a switched-off category, are left out. */
    fun index(rows: List<PrefixRow>, offCategoryKeys: Set<String>): Index {
        val tagged = ArrayList<Entry>()
        val visibleByCategory = HashMap<String, Int>()
        for (row in rows) {
            if (row.hidden) continue
            val key = AppSettings.categoryKey(row.sourceId, row.categoryId)
            if (key in offCategoryKeys) continue
            visibleByCategory.merge(key, 1, Int::plus)
            val parsed = ChannelPrefix.parse(row.name) ?: continue
            tagged.add(Entry(row, parsed, key))
        }
        return Index(tagged, visibleByCategory, offCategoryKeys)
    }

    fun summarise(rows: List<PrefixRow>, offCategoryKeys: Set<String>): List<Group> =
        index(rows, offCategoryKeys).groups()

    fun plan(
        rows: List<PrefixRow>,
        categories: List<Category>,
        offCategoryKeys: Set<String>,
        selectedCodes: Set<String>,
    ): Plan = index(rows, offCategoryKeys).plan(categories, selectedCodes)
}