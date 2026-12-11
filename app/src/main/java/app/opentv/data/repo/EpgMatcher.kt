/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.data.parser.ChannelNameNormalizer

/**
 * Joins provider channels to guide channels when nobody gave us a join key.
 *
 * The provider says `UK| BBC ONE FHD`. The guide says `BBC One` (id `bbc1.uk`). The only
 * bridge between them is the name, so both sides are pushed through
 * [ChannelNameNormalizer.groupKeyOf] and matched on the result.
 *
 * ## The design rule: prefer no match to a wrong match
 *
 * A missing guide entry reads as "provider doesn't do EPG" and can be fixed with a manual
 * override. A *wrong* one shows EastEnders against a sports channel, and the user reasonably
 * concludes the whole guide is broken. So the fuzzy tier only accepts a prefix match when it
 * is **unambiguous** — exactly one guide channel fits. `bbcone` will claim `BBC One` when
 * that is the only candidate, but if the guide carries `BBC One London` *and* `BBC One
 * Wales` and nothing plain, we refuse to guess between regions.
 *
 * ## Only the guide may be the longer name, and only at a word boundary
 *
 * The extra words on a provider name are what tell channels apart: `US| NBC 10 KNOXVILLE` is
 * not a guide's plain `NBC`, `AU| ABC KIDS` is not `ABC Boston`. So a provider key never claims
 * a *shorter* guide key. The guide may only extend the provider's name (`BBC One` → `BBC One
 * London`), and only where the provider's key ends on a **word boundary** of the guide name.
 * Keys have no spaces, so a bare `startsWith` let `Bridge` claim `Bridgeport Islanders` and
 * `TNA` claim `TN.ar`.
 *
 * ## Why the index is sorted
 *
 * A big provider ships 20k+ channels and only a few hundred get an exact hit; the rest fall
 * through to the prefix tier. Scanning every guide alias for each of those — O(channels ×
 * aliases) — is hundreds of millions of comparisons on a TV box, which pins a core for minutes
 * and reads as a frozen "loading". So the keys are sorted once and "a guide key extends the
 * provider key" is a contiguous range found by binary search: ~O(log A + matches) per channel
 * instead of O(A).
 */
object EpgMatcher {

    /** One guide channel, pre-normalised. */
    data class Alias(
        val epgId: String,
        /** Normalised display-name or id: `bbcone`, `bbc1uk`. */
        val key: String,
    )

    class Index internal constructor(
        private val exact: Map<String, String>,
        /** Distinct normalised keys, sorted ascending, for binary-searched prefix ranges. */
        private val sortedKeys: List<String>,
        /** Every epg id seen for a given key (usually one; more than one is the ambiguous case). */
        private val byKey: Map<String, Set<String>>,
        /** Offsets in each guide key where a word of its name ends. */
        private val wordEndsByKey: Map<String, Set<Int>>,
    ) {
        /** Returns the epg id for a provider channel's group key, or null. */
        fun match(groupKey: String): String? {
            if (groupKey.length < MIN_KEY_LENGTH) return null

            exact[groupKey]?.let { return it }

            // Prefix tier: the guide name extends the provider name ("bbcone" vs
            // "bbconelondon"), ending on a word of the guide name. Accepted only when every
            // candidate agrees on a single epg id. The reverse (provider name longer than the
            // guide's) is deliberately not tried; see the class comment.
            var found: String? = null

            // `false` means "two different epg ids seen" — the caller must give up (ambiguous).
            fun consider(epgId: String): Boolean {
                if (found == null) {
                    found = epgId
                    return true
                }
                return found == epgId
            }

            // Sorted keys with the provider key as a prefix are contiguous, so walk from the
            // first key >= groupKey while it still starts with groupKey.
            var i = lowerBound(sortedKeys, groupKey)
            while (i < sortedKeys.size && sortedKeys[i].startsWith(groupKey)) {
                val key = sortedKeys[i++]
                if (groupKey.length !in wordEndsByKey[key].orEmpty()) continue
                val ids = byKey[key]
                if (ids != null) for (id in ids) if (!consider(id)) return null
            }

            return found
        }

        /** First index whose key is >= [key] (standard lower-bound binary search). */
        private fun lowerBound(keys: List<String>, key: String): Int {
            var lo = 0
            var hi = keys.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (keys[mid] < key) lo = mid + 1 else hi = mid
            }
            return lo
        }
    }

    /**
     * Builds the lookup from every `<channel>` element seen across every enabled guide.
     *
     * Both the display-name (`BBC One`) and the raw id (`bbc1.uk`) are indexed — providers
     * that *do* fill in `epg_channel_id` often use the id form, and it costs nothing to
     * accept either.
     */
    fun buildIndex(aliases: Iterable<Pair<String, String>>): Index {
        val exact = HashMap<String, String>()
        val ambiguous = HashSet<String>()
        val byKey = HashMap<String, MutableSet<String>>()
        val wordEnds = HashMap<String, MutableSet<Int>>()

        for ((epgId, name) in aliases) {
            for (candidate in listOf(name, epgId)) {
                // Full normalise, not bare groupKeyOf: free guides append 'HD' to display
                // names ('BBC One East HD'), which would otherwise never key-match a
                // provider's 'BBC ONE EAST'. normalize() strips the quality token.
                val normalized = ChannelNameNormalizer.normalize(candidate)
                val key = normalized.groupKey
                if (key.length < MIN_KEY_LENGTH) continue
                byKey.getOrPut(key) { HashSet() }.add(epgId)
                // Boundaries only when the base name really produced this key; the empty-base
                // fallback keys off the raw string and its words don't line up.
                if (ChannelNameNormalizer.groupKeyOf(normalized.baseName) == key) {
                    wordEnds.getOrPut(key) { HashSet() }
                        .addAll(ChannelNameNormalizer.wordEndsOf(normalized.baseName))
                }
                val existing = exact.putIfAbsent(key, epgId)
                if (existing != null && existing != epgId) {
                    // Two different guide channels normalise to the same key. Neither can
                    // be trusted for exact matching; drop the key rather than pick a side.
                    ambiguous += key
                }
            }
        }
        ambiguous.forEach(exact::remove)

        return Index(exact, byKey.keys.sorted(), byKey, wordEnds)
    }

    /**
     * Below this, keys are too generic to mean anything — `e4` is real, but `tv`, `hd` and
     * single letters match everything. 2 keeps `e4`/`5usa`-style names alive.
     */
    private const val MIN_KEY_LENGTH = 2
}
