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
 * ## A longer name may only add tag words, at a word boundary
 *
 * Either side may be the longer name, but only where the shorter key ends on a **word
 * boundary** of the longer name. Keys have no spaces, so a bare `startsWith` let `Bridge` claim
 * `Bridgeport Islanders` and `TNA` claim `TN.ar`.
 *
 * The extra words must also be **tags** (region, feed, country: `West`, `London`, `.uk`,
 * `Channel`), see [EXTENSION_TAGS]. `Central`, `VIP`, `International` and `Europe` are not, as
 * they are part of too many names: `Comedy Central` is not `Comedy`. Other extra words are what tell channels apart: `ZDF` is not `ZDF
 * Info`, `Sony Max` is not `Sony Max 2`, `US| NBC 10 KNOXVILLE` is not a guide's plain `NBC`. A
 * longer *guide* name with other extra words makes the whole match refuse, even if another
 * candidate would have been the only one left; a shorter guide name that doesn't fit is only
 * skipped, and a longer *provider* name may only add the country codes providers really use as
 * feed suffixes ([PROVIDER_SUFFIX_TAGS]).
 *
 * A name made of nothing but tags (`USA`, `RU TV`, `beIN`) matches only exactly: as the short
 * side of a prefix it is a country or a region, not a channel. One made only of the generic words
 * in [GENERIC_WORDS] (`TV`) never matches at all.
 *
 * ## Words in a second alphabet may only describe
 *
 * `CCTV-1 综合`, `Discovery Россия`: such words are often left out, by the guide or by the provider.
 * So when no guide has the whole name, and one of the two is in Latin letters alone, the Latin part
 * decides. When both have such words and they differ, the channels do too. And where a list has an
 * `MBC` of its own, `MBC مصر` isn't that one.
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
        /** Every usable guide key, tag-only ones included, for the exact tier. */
        private val exact: Map<String, String>,
        /** Distinct keys that may take part in prefix matching, sorted for binary search. */
        private val sortedKeys: List<String>,
        /** Every epg id seen for a prefix-matchable key (more than one is the ambiguous case). */
        private val byKey: Map<String, Set<String>>,
        /** Ascending offsets in each prefix-matchable key where a word of its name ends. */
        private val wordEndsByKey: Map<String, IntArray>,
        /** What is Latin of the names that also have words in another alphabet. */
        internal val latinParts: Index? = null,
    ) {
        /** See [EpgMatcher.matchName]. */
        fun matchName(providerName: String): String? = matchName(providerName, listOf(this))

        internal fun matchKey(key: String, ends: IntArray): String? {
            exact[key]?.let { return it }

            // `USA`, `BR` or `TV West` identify a channel only when the guide says exactly that;
            // as the short side of a prefix match they are a country or a region, not a name.
            if (allWordsIn(key, 0, ends, TAG_WORDS)) return null
            return matchPrefix(key, ends)
        }

        private fun matchPrefix(groupKey: String, providerEnds: IntArray): String? {
            // Accepted only when every candidate, from either direction, agrees on one epg id.
            var found: String? = null

            // `false` means "two different epg ids seen" — the caller must give up (ambiguous).
            fun consider(epgId: String): Boolean {
                if (found == null) {
                    found = epgId
                    return true
                }
                return found == epgId
            }

            // Guide longer: sorted keys with the provider key as a prefix are contiguous, so walk
            // from the first key >= groupKey while it still starts with groupKey.
            var i = lowerBound(sortedKeys, groupKey)
            while (i < sortedKeys.size && sortedKeys[i].startsWith(groupKey)) {
                val key = sortedKeys[i++]
                val ends = wordEndsByKey[key] ?: continue
                if (ends.binarySearch(groupKey.length) < 0) continue
                // A longer guide name that adds anything but a region/feed tag is another
                // channel, not this one. Refuse outright rather than skip it: skipping would let
                // a lone `BBC One London` win while a `BBC One Plus 1` sits in the same guide.
                if (!allWordsIn(key, groupKey.length, ends, EXTENSION_TAGS)) return null
                val ids = byKey[key]
                if (ids != null) for (id in ids) if (!consider(id)) return null
            }

            // Provider longer, by tag words only (`Discovery Channel`, `US| HBO EAST`). Unlike the
            // other direction, a shorter guide name with non-tag extra words is skipped, not a
            // veto: plain `NBC` beside `NBC 10 KNOXVILLE` says nothing about which NBC this is.
            // Longest first, because `HBO East` describes `HBO EAST USA` better than `HBO` does.
            for (e in providerEnds.size - 2 downTo 0) {
                val end = providerEnds[e]
                if (end < MIN_KEY_LENGTH) break
                val ids = byKey[groupKey.substring(0, end)] ?: continue
                if (!allWordsIn(groupKey, end, providerEnds, PROVIDER_SUFFIX_TAGS)) continue
                for (id in ids) if (!consider(id)) return null
                break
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
     * Matches a provider channel by its raw name, not a stored group key: a name with no
     * letters or digits of its own (`RU| HD`) has a fallback key that is only its tags. Such a
     * channel gets no guide match.
     *
     * @param guides asked in turn, until one of them has the channel.
     * @param listed the group keys of all channels there are.
     */
    fun matchName(providerName: String, guides: List<Index>, listed: Set<String> = emptySet()): String? {
        // A divider row (`###### ROMANIA ######`) is a label, not a channel.
        if (ChannelNameNormalizer.isSeparatorRow(providerName)) return null
        val n = ChannelNameNormalizer.normalize(providerName)
        if (!n.keyFromName) return null
        // Adult channels never get a guessed guide: a wrong match here is the worst kind.
        val key = n.groupKey
        val ends = sortedEnds(n.baseName)
        if (isAdult(providerName, key, ends)) return null
        if (key.length < MIN_KEY_LENGTH) return null
        if (allWordsIn(key, 0, ends, GENERIC_WORDS)) return null
        guides.firstNotNullOfOrNull { it.matchKey(key, ends) }?.let { return it }

        if (key == n.formerKey) return guides.firstNotNullOfOrNull { it.latinParts?.matchKey(key, ends) }
        val latin = latinPartOf(n.baseName)?.takeIf { it.key !in listed } ?: return null
        return guides.firstNotNullOfOrNull { it.matchKey(latin.key, latin.ends) }
    }

    /**
     * Builds the lookup from every `<channel>` element seen across every enabled guide.
     *
     * Both the display-name (`BBC One`) and the raw id (`bbc1.uk`) are indexed — providers
     * that *do* fill in `epg_channel_id` often use the id form, and it costs nothing to
     * accept either.
     */
    fun buildIndex(aliases: Iterable<Pair<String, String>>): Index {
        val whole = IndexBuilder()
        val latinParts = IndexBuilder()

        for ((epgId, name) in aliases) {
            for (candidate in listOf(name, epgId)) {
                // Full normalise, not bare groupKeyOf: free guides append 'HD' to display
                // names ('BBC One East HD'), which would otherwise never key-match a
                // provider's 'BBC ONE EAST'. normalize() strips the quality token.
                val normalized = ChannelNameNormalizer.normalize(candidate)
                val key = normalized.groupKey
                // Not just short: a fallback key is only the tags of the name (see matchName).
                if (!normalized.keyFromName || key.length < MIN_KEY_LENGTH) continue
                val ends = sortedEnds(normalized.baseName)
                if (isAdult(candidate, key, ends)) continue
                // `BYU-TV` loses `BYU-` as a country prefix and is left as `TV`, which every
                // provider name that strips down to `TV` (`US| TV HD`) would hit exactly.
                if (allWordsIn(key, 0, ends, GENERIC_WORDS)) continue
                whole.add(epgId, key, ends)
                latinPartOf(normalized.baseName)?.let { latinParts.add(epgId, it.key, it.ends) }
            }
        }
        return whole.build(latinParts.build())
    }

    private class IndexBuilder {
        private val exact = HashMap<String, String>()
        private val ambiguous = HashSet<String>()
        private val byKey = HashMap<String, MutableSet<String>>()
        private val wordEnds = HashMap<String, MutableSet<Int>>()

        fun add(epgId: String, key: String, ends: IntArray) {
            val existing = exact.putIfAbsent(key, epgId)
            if (existing != null && existing != epgId) {
                // Two different guide channels normalise to the same key. Neither can
                // be trusted for exact matching; drop the key rather than pick a side.
                ambiguous += key
            }
            // A name of tags alone (`USA`, `RU TV`) is matched exactly or not at all.
            if (allWordsIn(key, 0, ends, TAG_WORDS)) return
            byKey.getOrPut(key) { HashSet() }.add(epgId)
            wordEnds.getOrPut(key) { HashSet() }.addAll(ends.asList())
        }

        fun build(latinParts: Index? = null): Index {
            ambiguous.forEach(exact::remove)
            return Index(
                exact,
                byKey.keys.sorted(),
                byKey,
                wordEnds.mapValues { (_, ends) -> ends.sorted().toIntArray() },
                latinParts,
            )
        }
    }

    /** What is compared of a name: its key, and the ascending offsets in it where a word ends. */
    private class Name(val key: String, val ends: IntArray)

    /** What is Latin of a cleaned name that has words in another alphabet too, if that makes a name. */
    private fun latinPartOf(baseName: String): Name? {
        val part = ChannelNameNormalizer.latinPartOf(baseName)
        // `Россия 24` isn't 24.
        if (part == baseName || part.none { it in 'a'..'z' || it in 'A'..'Z' }) return null
        val name = Name(ChannelNameNormalizer.groupKeyOf(part), sortedEnds(part))
        // Nor is `Матч ТВ (RU)` a channel called RU.
        return name.takeIf { it.key.length >= MIN_KEY_LENGTH && !allWordsIn(it.key, 0, it.ends, TAG_WORDS) }
    }

    private fun sortedEnds(baseName: String): IntArray =
        ChannelNameNormalizer.wordEndsOf(baseName).sorted().toIntArray()

    /**
     * [ChannelNameNormalizer.isAdultName], less `Adult Swim`: a mainstream cartoon channel whose
     * name carries the marker word. Its national feeds count too (`Adult Swim UK`, `Adult Swim
     * Canada HD`): the key must start with `adultswim` and add only tag words or a country name.
     * Anything before it (`XXX Adult Swim`) or any other word after it (`Adult Swim 18+`) still
     * counts as adult.
     */
    private fun isAdult(raw: String, key: String, ends: IntArray): Boolean {
        if (!ChannelNameNormalizer.isAdultName(raw)) return false
        val adultSwimFeed = key.startsWith(ADULT_SWIM_KEY) &&
            ends.binarySearch(ADULT_SWIM_KEY.length) >= 0 &&
            allWordsIn(key, ADULT_SWIM_KEY.length, ends, ADULT_SWIM_FEED_WORDS)
        return !adultSwimFeed
    }

    private const val ADULT_SWIM_KEY = "adultswim"

    /**
     * Whether every word of [key] after offset [from] is in [words]. Words are the segments
     * between the ascending [ends]; [from] must itself be 0 or a word end.
     */
    private fun allWordsIn(key: String, from: Int, ends: IntArray, words: Set<String>): Boolean {
        var start = from
        for (end in ends) {
            if (end <= from) continue
            if (key.substring(start, end) !in words) return false
            start = end
        }
        return true
    }

    /**
     * Words so generic that a name made of nothing else (`TV`, `TV Channel`) names no channel
     * at all, even when both sides agree on it. Quality words are here for guide names the
     * normaliser leaves them in.
     */
    private val GENERIC_WORDS: Set<String> = setOf("tv", "channel", "hd", "sd", "fhd", "uhd")

    /**
     * Words a name may gain or lose without it becoming a different channel.
     * Deliberately short and boring: a missing match has a manual override, a wrong one does
     * not announce itself. Digits are not tags (`Sony Max 2`, `NPO 1 Extra`, `+24` timeshifts).
     */
    private val TAG_WORDS: Set<String> = GENERIC_WORDS + (
        // Feed words, compass points and UK regions.
        "int intl international europe european eu vip " +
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
     * What may follow `Adult Swim` in the name of one of its feeds: tags, plus the country names
     * its feeds go by. Elsewhere these are not tags.
     */
    private val ADULT_SWIM_FEED_WORDS: Set<String> =
        TAG_WORDS + "canada america australia brasil brazil latam latino".split(' ')

    /**
     * Tag words that are nonetheless part of a channel's own name often enough that a name may
     * not gain or lose them: `Comedy Central` is not `Comedy`, `Sky Cinema VIP` is not `Sky
     * Cinema`, `CNN International` is not `CNN`. They stay in [TAG_WORDS], so a name made of
     * nothing else (`Central TV`) still matches only exactly.
     */
    private val NAME_TAGS: Set<String> = setOf("central", "vip", "international", "europe")

    /** The tags a longer guide name may add to a provider name. */
    private val EXTENSION_TAGS: Set<String> = TAG_WORDS - NAME_TAGS

    /**
     * [EXTENSION_TAGS] for the provider-longer direction, with the two-letter country codes cut down
     * to ones providers really append as a feed suffix. A guide that indexes a bare `NBC` would
     * otherwise take `US| NBC SN` (Sports Network; `sn` is Senegal) as plain NBC. `in`, `it` and
     * `be` are left out because they end ordinary names as English words. The guide-longer
     * direction keeps every code: there the suffix is usually a guide id's `.sn`-style country.
     */
    private val PROVIDER_SUFFIX_TAGS: Set<String> = run {
        val feedCodes = "uk us ca au nz ie gb de fr es nl pl pt br mx ar".split(' ').toSet()
        EXTENSION_TAGS.filterTo(HashSet()) { word ->
            word.length != 2 || word in GENERIC_WORDS || word in feedCodes
        }
    }

    /**
     * Below this, keys are too generic to mean anything — `e4` is real, but `tv`, `hd` and
     * single letters match everything. 2 keeps `e4`/`5usa`-style names alive.
     */
    private const val MIN_KEY_LENGTH = 2
}
