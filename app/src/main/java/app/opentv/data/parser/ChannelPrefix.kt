/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.parser

import app.opentv.core.ReusedRegex

/**
 * Reads the provider's own leading tag off a channel or category name (`US| ESPN`, `PL-VIP| TVP 1`,
 * `HINDI| ZEE TV`) so the user can hide everything under one tag.
 *
 * Deliberately separate from [ChannelNameNormalizer.COUNTRY_PREFIX]: that regex feeds EPG matching and
 * only takes two or three capitals, so it misses `HINDI`, `PLAY+` and `PL-VIP`. Widening it would change
 * which channels match which guide entries, and a wrong match is the worst bug this app can have. This
 * parser only ever decides what the user sees in a picker.
 *
 * It does not know what a code means. Providers do not follow ISO (in one real guide `AR` is Arabic,
 * `SA` South Africa and `PR` Peru), so the picker shows the code with sample channel names and lets the
 * user judge. The only merging done here is the kind that cannot be wrong: case, a `-SUFFIX` tier tag,
 * and a short list of spellings of the same country that sit side by side in real guides.
 */
object ChannelPrefix {

    /**
     * A tag only counts when it is followed by a pipe. `:` and ` - ` are left alone on purpose: in real
     * guides they introduce league and genre names (`MLB : NETWORK HD`, `XXX - ...`), not countries.
     * No space is allowed inside the code, so `TNT SPORTS | Event 2` is not a prefix.
     */
    private val PREFIX = ReusedRegex("""^\s*([A-Za-z0-9+]{1,12})(?:-([A-Za-z0-9+]{1,12}))?\s*\|""")

    /**
     * Spellings of one place that appear together in real guides. Every pair here was checked against the
     * channels behind both codes. Nothing is added from ISO tables: that is how `AR` would become Argentina.
     */
    private val ALIASES = mapOf(
        "USA" to "US",
        "CND" to "CA",
        "SWE" to "SE",
        "NOR" to "NO",
        "DNK" to "DK",
        "FIN" to "FI",
    )

    /**
     * @property code merged, upper-case tag the picker groups by (`US` for both `US|` and `USA|`).
     * @property raw the tag as the provider wrote it, upper-cased, tier suffix dropped (`USA`).
     * @property tier the `-SUFFIX` part (`VIP` in `PL-VIP|`), or null.
     */
    data class Parsed(val code: String, val raw: String, val tier: String?)

    /** The prefix of [name], or null when it has none. Never guesses from a bare brand name. */
    fun parse(name: String): Parsed? {
        val match = PREFIX.find(ChannelNameNormalizer.foldSuperscripts(name)) ?: return null
        val raw = match.groupValues[1].uppercase()
        val tier = match.groupValues[2].uppercase().ifEmpty { null }
        return Parsed(code = ALIASES[raw] ?: raw, raw = raw, tier = tier)
    }

    /** Shorthand for [parse] when only the merged code matters. */
    fun codeOf(name: String): String? = parse(name)?.code
}
