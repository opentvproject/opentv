/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.data.parser.ChannelNameNormalizer
import kotlin.math.abs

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
 * ## A channel in two qualities is one channel
 *
 * Many guides have a `BBC One` and a `BBC One HD`, each with an id of its own. That is no question of
 * which channel it is, so no reason to refuse: any of the ids is right, and the nearest in quality is
 * best ([Listing]). Two ids with the very same name are a question: `CNN` and `CNN` may be two countries'.
 *
 * Quality isn't all that a key leaves out. Which of `Sport1` and `Sport1+` it is, or of the `CNN` of
 * two countries, is told by the rest of the name and by the guide's id ([Name.agreesWith]).
 *
 * ## A guide without programmes is in nobody's way
 *
 * Panels and servers like Tvheadend list all their channels in a guide of their own, whether they know
 * what is on or not. So where the guides together give no answer, or one without programmes, each is
 * asked by itself. What the same guide lists still counts: if it has a `Sportsnet West` without
 * programmes, its `Sportsnet` is another channel.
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

    /** What is compared of a name. */
    internal class Name(
        val key: String,
        /** Ascending offsets in [key] where a word ends. */
        val ends: IntArray,
        /** What [key] leaves out though it can make another channel. Null for a part of a name, which doesn't tell. */
        val signs: String? = null,
        /** Two letters. Null if neither the name nor the guide's id says it. */
        val country: String? = null,
    ) {
        /** Whether nothing that the keys leave out speaks against the two being one channel. */
        fun agreesWith(other: Name): Boolean = signs != null && signs == other.signs &&
            (country == null || other.country == null || country == other.country)
    }

    /** What a guide calls one of its channels: the display-name or the id itself. */
    private class Alias(
        val epgId: String,
        val name: Name,
        /** What is Latin of the name, if it has words in another alphabet too. */
        val latinPart: Name?,
        val quality: Int,
        val filled: Boolean,
    )

    /** A channel of the guide, once for all the qualities that the guide has it in. */
    internal class Listing(val name: Name) {
        /** By quality rank. Null where two have the same one: it could be either. */
        private val ids = HashMap<Int, String?>(2)

        /** Whether it has programmes. */
        var filled = false
            private set

        /** An id without programmes counts only as long as there is none that has some. */
        fun add(epgId: String, quality: Int, filled: Boolean) {
            if (this.filled && !filled) return
            if (filled && !this.filled) ids.clear()
            this.filled = filled
            ids[quality] = epgId.takeIf { quality !in ids }
        }

        /** The id that is nearest to [quality], and rather on the same side of HD. */
        fun idFor(quality: Int): String? = ids[
            ids.keys.minWith(
                compareBy<Int> { (it >= HD_RANK) != (quality >= HD_RANK) }.thenBy { abs(it - quality) }.thenByDescending { it },
            ),
        ]
    }

    class Index internal constructor(
        /** Every usable guide key that only one channel has, tag-only ones included, for the exact tier. */
        private val exact: Map<String, Listing>,
        /** The keys that several channels have. */
        private val alike: Map<String, Set<Listing>>,
        /** Distinct keys that may take part in prefix matching, sorted for binary search. */
        private val sortedKeys: List<String>,
        /** Ascending offsets in each prefix-matchable key where a word of its name ends. */
        private val wordEndsByKey: Map<String, IntArray>,
        /** What is Latin of the names that also have words in another alphabet. */
        internal val latinParts: Index? = null,
        /** Each guide with programmes by itself, if there are others in here. */
        private val each: List<Index> = emptyList(),
    ) {
        /** See [EpgMatcher.matchName]. */
        fun matchName(providerName: String): String? = matchName(providerName, listOf(this))

        internal fun find(name: Name): Listing? {
            exact[name.key]?.let { return it }
            alike[name.key]?.let { return channelOf(name.key, name) }

            // `USA`, `BR` or `TV West` identify a channel only when the guide says exactly that;
            // as the short side of a prefix match they are a country or a region, not a name.
            if (allWordsIn(name.key, 0, name.ends, TAG_WORDS)) return null
            return matchPrefix(name)
        }

        /**
         * What the guides say that have programmes for the channel, each asked by itself. If there are several,
         * the first, as long as all of them mean the same country's.
         */
        internal fun findInEach(name: Name): Listing? {
            // The others are missing there, so nothing about the name may speak against the one that is found.
            val found = each.mapNotNull { guide -> guide.find(name)?.takeIf { it.filled && name.agreesWith(it.name) } }
            val country = found.firstOrNull()?.name?.country
            return found.firstOrNull()?.takeIf { found.size == 1 || country != null && found.all { it.name.country == country } }
        }

        /** The guide's channel with this key. If several have it, the one that agrees with [name], if only one does. */
        private fun channelOf(key: String, name: Name): Listing? {
            exact[key]?.let { return it }
            val agreeing = alike[key].orEmpty().filter { name.agreesWith(it.name) }
            return agreeing.singleOrNull()
                // Where the guide doesn't always say the country, the same one goes first.
                ?: agreeing.singleOrNull { name.country != null && it.name.country == name.country }
        }

        private fun matchPrefix(name: Name): Listing? {
            val groupKey = name.key
            // Accepted only when every candidate, from either direction, agrees on one channel.
            var found: Listing? = null

            // `false` means "two different channels seen" — the caller must give up (ambiguous).
            fun consider(channel: Listing?): Boolean {
                if (channel == null) return false
                if (found == null) {
                    found = channel
                    return true
                }
                return found == channel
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
                if (!consider(channelOf(key, name))) return null
            }

            // Provider longer, by tag words only (`Discovery Channel`, `US| HBO EAST`). Unlike the
            // other direction, a shorter guide name with non-tag extra words is skipped, not a
            // veto: plain `NBC` beside `NBC 10 KNOXVILLE` says nothing about which NBC this is.
            // Longest first, because `HBO East` describes `HBO EAST USA` better than `HBO` does.
            for (e in name.ends.size - 2 downTo 0) {
                val end = name.ends[e]
                if (end < MIN_KEY_LENGTH) break
                val key = groupKey.substring(0, end)
                if (key !in wordEndsByKey) continue
                if (!allWordsIn(groupKey, end, name.ends, PROVIDER_SUFFIX_TAGS)) continue
                if (!consider(channelOf(key, name))) return null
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
     * @param quality the rank to look for where a guide has the channel in several. Null for the name's own.
     */
    fun matchName(
        providerName: String,
        guides: List<Index>,
        listed: Set<String> = emptySet(),
        quality: Int? = null,
    ): String? {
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
        val rank = quality ?: n.qualityRank
        // `AR|` stands for Arabic at least as often as for Argentina.
        val name = Name(key, ends, signsOf(n), n.region?.takeIf { it != "AR" }?.let(::countryOf))
        for (guide in guides) {
            guide.find(name)?.takeIf { it.filled }?.idFor(rank)?.let { return it }
            guide.findInEach(name)?.idFor(rank)?.let { return it }
        }
        guides.firstNotNullOfOrNull { it.find(name)?.idFor(rank) }?.let { return it }

        if (key == n.formerKey) return guides.firstNotNullOfOrNull { it.latinParts?.find(Name(key, ends))?.idFor(rank) }
        val latin = latinPartOf(n.baseName)?.takeIf { it.key !in listed } ?: return null
        return guides.firstNotNullOfOrNull { it.find(latin)?.idFor(rank) }
    }

    /** The lookup for a single guide. */
    fun buildIndex(aliases: Iterable<Pair<String, String>>, populated: Set<String>? = null): Index =
        buildIndex(listOf(aliases), populated)

    /**
     * Builds the lookup from every `<channel>` element seen across every enabled guide.
     *
     * Both the display-name (`BBC One`) and the raw id (`bbc1.uk`) are indexed — providers
     * that *do* fill in `epg_channel_id` often use the id form, and it costs nothing to
     * accept either.
     *
     * @param guides the id and the name of each channel. Of two guides, the better one goes first.
     * @param populated the ids that have programmes. Null if that isn't known.
     * @param otherNames these are what the channels are called besides. They may be short codes, as `SHOW`
     *   for Showtime, so only the exact tier has them.
     */
    fun buildIndex(
        guides: List<Iterable<Pair<String, String>>>,
        populated: Set<String>? = null,
        otherNames: Boolean = false,
    ): Index {
        val whole = IndexBuilder(exactOnly = otherNames)
        val latinParts = IndexBuilder(exactOnly = otherNames)
        val each = ArrayList<Index>()

        for (guide in guides) {
            val aliases = guide.flatMap { (epgId, name) ->
                val filled = populated != null && epgId in populated
                (if (otherNames) listOf(name) else listOf(name, epgId)).mapNotNull { aliasOf(epgId, it, filled) }
            }
            for (alias in aliases) {
                whole.add(alias)
                alias.latinPart?.let { latinParts.add(alias, filedAs = it) }
            }
            // One without programmes has no answer of its own.
            if (guides.size > 1 && aliases.any { it.filled }) {
                each += IndexBuilder(exactOnly = otherNames).also { for (alias in aliases) it.add(alias) }.build()
            }
        }
        return whole.build(latinParts.build(), each)
    }

    /** Null for what can't be matched. */
    private fun aliasOf(epgId: String, candidate: String, filled: Boolean): Alias? {
        // Full normalise, not bare groupKeyOf: free guides append 'HD' to display
        // names ('BBC One East HD'), which would otherwise never key-match a
        // provider's 'BBC ONE EAST'. normalize() strips the quality token.
        val normalized = ChannelNameNormalizer.normalize(candidate)
        val key = normalized.groupKey
        // Not just short: a fallback key is only the tags of the name (see matchName).
        if (!normalized.keyFromName || key.length < MIN_KEY_LENGTH) return null
        val ends = sortedEnds(normalized.baseName)
        if (isAdult(candidate, key, ends)) return null
        // `BYU-TV` loses `BYU-` as a country prefix and is left as `TV`, which every
        // provider name that strips down to `TV` (`US| TV HD`) would hit exactly.
        if (allWordsIn(key, 0, ends, GENERIC_WORDS)) return null
        val country = normalized.region?.let(::countryOf) ?: countryOfId(epgId)
        return Alias(epgId, Name(key, ends, signsOf(normalized), country), latinPartOf(normalized.baseName), normalized.qualityRank, filled)
    }

    private class IndexBuilder(private val exactOnly: Boolean) {
        private val byId = HashMap<String, Listing>()
        private val byName = HashMap<Any, Listing>()
        private val exact = HashMap<String, Listing>()
        private val alike = HashMap<String, MutableSet<Listing>>()
        private val wordEnds = HashMap<String, MutableSet<Int>>()

        /** @param filedAs what of its name is looked up, if not all of it. */
        fun add(alias: Alias, filedAs: Name = alias.name) {
            val name = alias.name
            val channel = byId.getOrPut(alias.epgId) {
                byName.getOrPut(Triple(name.key, name.signs, name.country)) { Listing(name) }
                    .also { it.add(alias.epgId, alias.quality, alias.filled) }
            }
            val key = filedAs.key
            val existing = exact.putIfAbsent(key, channel)
            // Two different guide channels normalise to the same key, so it takes more than the key.
            if (existing != null && existing != channel) alike.getOrPut(key) { hashSetOf(existing) } += channel
            // A name of tags alone (`USA`, `RU TV`) is matched exactly or not at all.
            if (exactOnly || allWordsIn(key, 0, filedAs.ends, TAG_WORDS)) return
            wordEnds.getOrPut(key) { HashSet() }.addAll(filedAs.ends.asList())
        }

        fun build(latinParts: Index? = null, each: List<Index> = emptyList()): Index {
            alike.keys.forEach(exact::remove)
            return Index(
                exact,
                alike,
                wordEnds.keys.sorted(),
                wordEnds.mapValues { (_, ends) -> ends.sorted().toIntArray() },
                latinParts,
                each,
            )
        }
    }

    /** What is Latin of a cleaned name that has words in another alphabet too, if that makes a name. */
    private fun latinPartOf(baseName: String): Name? {
        val part = ChannelNameNormalizer.latinPartOf(baseName)
        // `Россия 24` isn't 24.
        if (part == baseName || part.none { it in 'a'..'z' || it in 'A'..'Z' }) return null
        val name = Name(ChannelNameNormalizer.groupKeyOf(part), sortedEnds(part))
        // Nor is `Матч ТВ (RU)` a channel called RU.
        return name.takeIf { it.key.length >= MIN_KEY_LENGTH && !allWordsIn(it.key, 0, it.ends, TAG_WORDS) }
    }

    /**
     * What tells channels apart though it isn't in the key: the plus of `Sport1+`, and letters with an
     * accent, as the key of both `Téva` and `TVA` is `tva`.
     */
    private fun signsOf(name: ChannelNameNormalizer.Normalized): String = buildString {
        for (c in ChannelNameNormalizer.latinPartOf(name.baseName).lowercase()) {
            if (c == '+' || c == '&' || (c.isLetter() && c !in 'a'..'z')) append(c)
        }
        // These are taken for marks of the stream, but `Plus` is a plus, and only `Dolby Vision` a mark.
        val marks = name.qualityLabel.uppercase().split(' ')
        if ("PLUS" in marks) append('+')
        if ("VISION" in marks && "DOLBY" !in marks) append("vision")
    }

    /** The country that a channel's name says (`UK| BBC One`), or else its guide id (`bbc1.uk`). Null if neither does. */
    internal fun countryOf(name: String, epgId: String?): String? =
        ChannelNameNormalizer.normalize(name).region?.let(::countryOf) ?: epgId?.let { countryOfId(it.trim()) }

    /** `UK` and `GB` are one country. Null for what is none, as `VIP`. */
    private fun countryOf(code: String): String? = when (val country = code.lowercase()) {
        "gb" -> "uk"
        "usa" -> "us"
        "can" -> "ca"
        "aus" -> "au"
        else -> country.takeIf { it in COUNTRY_CODES }
    }

    /** `CNN.us`, `BYU-TV.us2`. */
    private fun countryOfId(epgId: String): String? =
        countryOf(epgId.substringAfterLast('.', "").trimEnd { it.isDigit() })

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

    /** ISO country codes: guide ids end `.uk`, `.de`, `.us` and display names `(CA)`. */
    private val COUNTRY_CODES: Set<String> = (
        "uk ae af al am ao ar at au az ba bd be bf bg bh bo br by ca ch cl cm cn co cr " +
            "cu cy cz de dk do dz ec ee eg es et fi fr gb ge gh gr gt hk hn hr ht hu ie il in " +
            "iq ir it jm jo jp ke kr kw kz lb lt lu lv ly ma md mk mt mu mx my na ng ni nl nz " +
            "om pa pe ph pk pl pr ps pt py qa ro rs ru sa se sg si sk sn sv sy th tn tr tw tz " +
            "ua ug us uy uz ve vn za zw"
        ).split(' ').toSet()

    /**
     * Words a name may gain or lose without it becoming a different channel.
     * Deliberately short and boring: a missing match has a manual override, a wrong one does
     * not announce itself. Digits are not tags (`Sony Max 2`, `NPO 1 Extra`, `+24` timeshifts).
     */
    private val TAG_WORDS: Set<String> = GENERIC_WORDS + COUNTRY_CODES + (
        // Feed words, compass points and UK regions.
        "int intl international europe european eu vip " +
            "east west north south central " +
            "london wales scotland ireland england cymru midlands yorkshire usa"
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

    /** From this rank on a channel is in high definition. */
    private val HD_RANK: Int = checkNotNull(ChannelNameNormalizer.qualityRankOfToken("HD"))

    /**
     * Below this, keys are too generic to mean anything — `e4` is real, but `tv`, `hd` and
     * single letters match everything. 2 keeps `e4`/`5usa`-style names alive.
     */
    private const val MIN_KEY_LENGTH = 2
}
