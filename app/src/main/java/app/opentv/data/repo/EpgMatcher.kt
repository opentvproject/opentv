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
 * The words the guide adds must also be **tags** (region, feed, country: `West`, `International`,
 * `.uk`), see [TAG_WORDS]. `ZDF` is not `ZDF Info`, `Sony Max` is not `Sony Max 2`, `CBS West` is
 * not `CBS West Palm Beach`. Any longer guide name with other extra words makes the whole match
 * refuse, even if another candidate would have been the only one left.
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
        /**
         * Matches a provider channel by its raw name. Prefer this to [match] with a stored key:
         * a name with no letters or digits of its own (`RU| ЗВЕЗДА`) has a fallback key that is
         * only its country tag, and `ru` would claim `RU TV`. Such a channel gets no guide match.
         */
        fun matchName(providerName: String): String? {
            // A divider row (`###### ROMANIA ######`) is a label, not a channel.
            if (ChannelNameNormalizer.isSeparatorRow(providerName)) return null
            // Adult channels never get a guessed guide: a wrong match here is the worst kind.
            if (ChannelNameNormalizer.isAdultName(providerName)) return null
            val n = ChannelNameNormalizer.normalize(providerName)
            if (!n.keyFromName || isOnlyTags(n)) return null
            return match(n.groupKey)
        }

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
                val ends = wordEndsByKey[key].orEmpty()
                if (groupKey.length !in ends) continue
                // A longer guide name that adds anything but a region/feed tag is another
                // channel, not this one. Refuse outright rather than skip it: skipping would let
                // a lone `BBC One London` win while a `BBC One Plus 1` sits in the same guide.
                if (!extraWordsAreTags(key, groupKey.length, ends)) return null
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
                if (ChannelNameNormalizer.isAdultName(candidate)) continue
                // Full normalise, not bare groupKeyOf: free guides append 'HD' to display
                // names ('BBC One East HD'), which would otherwise never key-match a
                // provider's 'BBC ONE EAST'. normalize() strips the quality token.
                val normalized = ChannelNameNormalizer.normalize(candidate)
                val key = normalized.groupKey
                // Not just short: a fallback key is the country tag, shared by every
                // non-Latin channel of that country (see Index.matchName).
                if (!normalized.keyFromName || key.length < MIN_KEY_LENGTH) continue
                // `BYU-TV` loses `BYU-` as a country prefix and is left as `TV`. A key made of
                // nothing but tag words would be the exact-match target of every provider name
                // that strips down to `TV` (`XXX - RAW TV`).
                if (isOnlyTags(normalized)) continue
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

    /** True when the cleaned name has no word beyond tags, so it cannot identify a channel. */
    private fun isOnlyTags(n: ChannelNameNormalizer.Normalized): Boolean {
        // Fallback keys (empty base) don't line up with the base's words; leave those alone.
        if (ChannelNameNormalizer.groupKeyOf(n.baseName) != n.groupKey) return false
        return extraWordsAreTags(n.groupKey, 0, ChannelNameNormalizer.wordEndsOf(n.baseName))
    }

    /**
     * Whether everything after [from] in the guide [key] is a region, feed or quality tag
     * (`West`, `International`, `uk`, `London`), as opposed to a word that names another channel
     * (`Info`, `Music`, `2`, `Reality`, `Palm Beach`). Words are the segments between [ends].
     */
    private fun extraWordsAreTags(key: String, from: Int, ends: Set<Int>): Boolean {
        var start = from
        for (end in ends.filter { it > from }.sorted()) {
            if (key.substring(start, end) !in TAG_WORDS) return false
            start = end
        }
        return true
    }

    /**
     * Words a guide may append to a channel's name without it becoming a different channel.
     * Deliberately short and boring: a missing match has a manual override, a wrong one does
     * not announce itself. Digits are not tags (`Sony Max 2`, `NPO 1 Extra`, `+24` timeshifts).
     */
    private val TAG_WORDS: Set<String> = (
        // Generic feed/quality words, compass points and UK regions.
        "tv channel hd sd fhd uhd int intl international europe european eu vip " +
            "east west north south central " +
            "london wales scotland ireland england cymru midlands yorkshire " +
            // ISO country codes: guide ids end `.uk`, `.de`, `.us` and display names `(CA)`.
            "uk usa ae af al am ao ar at au az ba bd be bf bg bh bo br by ca ch cl cm cn co cr " +
            "cu cy cz de dk do dz ec ee eg es et fi fr gb ge gh gr gt hk hn hr ht hu ie il in " +
            "iq ir it jm jo jp ke kr kw kz lb lt lu lv ly ma md mk mt mu mx my na ng ni nl nz " +
            "om pa pe ph pk pl pr ps pt py qa ro rs ru sa se sg si sk sn sv sy th tn tr tw tz " +
            "ua ug us uy uz ve vn za zw"
        ).split(' ').toSet()

    /**
     * Below this, keys are too generic to mean anything — `e4` is real, but `tv`, `hd` and
     * single letters match everything. 2 keeps `e4`/`5usa`-style names alive.
     */
    private const val MIN_KEY_LENGTH = 2
}
