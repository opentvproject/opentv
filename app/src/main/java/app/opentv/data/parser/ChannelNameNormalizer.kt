/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.parser

import app.opentv.core.ReusedRegex
import java.text.Normalizer

/**
 * Turns the channel names IPTV providers actually ship into something usable.
 *
 * A real provider list contains entries like:
 *
 *     UK| BBC ONE FHD
 *     UK - BBC One HD
 *     [UK] BBC 1 ᵁᴴᴰ
 *     ### PRIME RAW 60fps ####
 *
 * while an XMLTV guide calls the same channel `BBC One`. Nothing in either format joins
 * them. This normaliser produces, for any name:
 *
 *  - a **base name** with country prefixes, quality tags and decorations stripped
 *  - a **group key** (the base's letters and digits, in lower case) used to fold quality
 *    variants of one channel into a single row, and to match against guide data
 *  - a **quality rank and label**, so the app can pick the best variant by default and
 *    offer the rest as a switch during playback
 *
 * This one object is the foundation of both headline features: EPG matching and quality
 * grouping. It is pure and heavily tested — when a channel matches the wrong guide entry,
 * the fix almost certainly starts here, in a test case named after the offending channel.
 */
object ChannelNameNormalizer {

    data class Normalized(
        /** Human-readable name with the junk removed: `BBC One`. */
        val baseName: String,
        /** Join/group key: letters and digits only, in lower case: `bbc1`. See [groupKeyOf]. */
        val groupKey: String,
        /** Higher is better. 0 when the name carries no quality information. */
        val qualityRank: Int,
        /** What to show on the quality switch: `FHD`, `HD`, `RAW 60fps`, or `""`. */
        val qualityLabel: String,
        /** Country hint from a stripped prefix (`UK`, `US`…), or null. */
        val region: String?,
        /**
         * False when nothing of the name itself survived cleaning (`RU| HD`) and [groupKey] fell
         * back to the raw string, so it is really just the tags (`ruhd`). Grouping may use such a
         * key; guide matching must not.
         */
        val keyFromName: Boolean = true,
        /**
         * The key as it was up to 0.15.8, when it knew the letters a to z and no others: `ru` for
         * `RU| ЗВЕЗДА`. What was stored by then goes by it. For a name in the Latin alphabet it
         * is [groupKey].
         */
        val formerKey: String = groupKey,
    )

    /** Quality/codec tokens, matched as whole words, case-insensitively. */
    private val QUALITY_RANKS = mapOf(
        "8K" to 500,
        "4K" to 400, "UHD" to 400, "FUHD" to 400, "2160P" to 400,
        "FHD" to 300, "1080" to 300, "1080P" to 300, "FULLHD" to 300,
        "HD" to 200, "720P" to 200, "720" to 200,
        "SD" to 100, "LQ" to 100, "480P" to 100, "576P" to 100,
    )

    /** Tokens that describe the stream but not its resolution. Stripped, kept in the label. */
    private val EXTRA_TOKENS = setOf(
        "RAW", "HEVC", "H265", "H.265", "H264", "H.264", "AV1",
        "50FPS", "60FPS", "25FPS", "30FPS", "FPS",
        "HDR", "DOLBY", "VISION", "PLUS",
    )

    /**
     * Unicode modifier/superscript letters folded to ASCII before tokenising.
     *
     * Providers love these as anti-copy decoration: `ᴴᴰ`, `ʰᵉᵛᶜ`, `ᴿᴬᵂ`, `ᵁᴴᴰ`, `⁸ᴷ`,
     * `³⁸⁴⁰ᴾ`. Both cases exist in the wild — often in the SAME list — so this covers the
     * full A–Z in both the uppercase modifier block and the lowercase superscript block,
     * plus superscript digits. Without the lowercase half, `ʰᵉᵛᶜ`/`ᴿᴬᵂ` survive into the
     * channel name and read as junk, which is the single biggest source of a "messy" list.
     */
    private val SUPERSCRIPT_MAP: Map<Char, Char> = buildMap {
        // Uppercase modifier letters (U+1D2C block, plus strays).
        val upper = "ᴬ:A,ᴮ:B,ꟲ:C,ᴰ:D,ᴱ:E,ꟳ:F,ᴳ:G,ᴴ:H,ᴵ:I,ᴶ:J,ᴷ:K,ᴸ:L,ᴹ:M,ᴺ:N," +
            "ᴼ:O,ᴾ:P,ꟴ:Q,ᴿ:R,ᵀ:T,ᵁ:U,ⱽ:V,ᵂ:W,ᔆ:S"
        // Lowercase superscript/modifier letters.
        val lower = "ᵃ:a,ᵇ:b,ᶜ:c,ᵈ:d,ᵉ:e,ᶠ:f,ᵍ:g,ʰ:h,ᶦ:i,ʲ:j,ᵏ:k,ˡ:l,ᵐ:m,ⁿ:n," +
            "ᵒ:o,ᵖ:p,ʳ:r,ˢ:s,ᵗ:t,ᵘ:u,ᵛ:v,ʷ:w,ˣ:x,ʸ:y,ᶻ:z"
        val digits = "⁰:0,¹:1,²:2,³:3,⁴:4,⁵:5,⁶:6,⁷:7,⁸:8,⁹:9"
        for (chunk in "$upper,$lower,$digits".split(',')) {
            if (chunk.length >= 3) put(chunk[0], chunk[2])
        }
    }

    /**
     * Leading country tag: `UK|`, `UK -`, `UK:`, `[UK]`, `(US)`, `USA |` and so on.
     * Two or three capitals only — long enough for ISO codes and `USA`, short enough that
     * `BEIN| SPORTS` is left alone.
     *
     * Two alternatives on purpose. Brackets are themselves the delimiter, so `[UK] ITV`
     * needs no separator after them; a bare code **must** have one, or `BBC ONE` would
     * lose its BBC.
     */
    private val COUNTRY_PREFIX = ReusedRegex(
        """^\s*(?:[\[(]((?!XXX\b)[A-Z]{2,3})[\])]\s*[|:\-–—]?|((?!XXX\b)[A-Z]{2,3})\s*[|:\-–—])\s*"""
    )

    /**
     * Whole-word adult markers providers put in channel names (`XXX | ...`, `ADULT`, `18+`).
     * Deliberately only unambiguous generic markers, not brand names: the parental PIN covers
     * categories, and this exists for what happens *before* that: merging and guide matching.
     */
    private val ADULT_MARKER = ReusedRegex(
        """(?<![\p{L}\p{Nd}])(?:xxx|porn|adults?|erotic[a]?|18\s?\+|18\s?plus)(?![\p{L}\p{Nd}])""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Whether [raw] announces itself as adult. Such a name must never fold into a mainstream
     * channel's quality group or borrow its guide: `XXX - Disney` is not `Disney`, and a child
     * switching quality on one must not land on the other. [COUNTRY_PREFIX] leaves `XXX` in the
     * name for the same reason, so the group key keeps it (`xxxdisney`).
     */
    fun isAdultName(raw: String): Boolean = ADULT_MARKER.containsMatchIn(foldSuperscripts(raw))

    /**
     * Decorations providers use as separators or eye-catchers — stripped from the display
     * name. Broad on purpose: anything outside letters, digits, spaces and the handful of
     * punctuation marks that appear inside real names (& - + . / : | ( )) is decoration.
     * The groupKey ignores all of it anyway, so matching is unaffected either way; this is
     * purely so the name on screen reads like a channel and not a ransom note.
     *
     * The signs Hindi, Thai and their neighbours write their vowels with are part of the name, where
     * they follow a letter.
     */
    private val DECORATION =
        ReusedRegex("""(?:[^\p{L}\p{M}\p{Nd} &+.\-/:|()']|(?<![\p{L}\p{M}])\p{M}+|[$LOOSE_MARKS])+""")

    /** Marks that can sit on any character: accents that found no letter, strokes, the frames of emoji. */
    private const val LOOSE_MARKS =
        """\u0300-\u036F\u0483-\u0489\u1AB0-\u1AFF\u1DC0-\u1DFF\u20D0-\u20FF\uFE00-\uFE0F\uFE20-\uFE2F"""

    private val MULTI_SPACE = ReusedRegex("""\s+""")

    /**
     * Folds unicode superscript/modifier decorations to ASCII (`ᴴᴰ` → `HD`, `ᴿᴬᵂ` → `RAW`).
     *
     * Exposed so other cleaners — notably [app.opentv.data.parser.VodTitleCleaner] for VOD titles —
     * reuse the exact same decoration table instead of maintaining a second, drifting copy. Returns
     * the input untouched (and without allocating) when it carries no such characters.
     */
    fun foldSuperscripts(raw: String): String {
        if (raw.none { it in SUPERSCRIPT_MAP }) return raw
        return buildString(raw.length) {
            for (c in raw) append(SUPERSCRIPT_MAP[c] ?: c)
        }
    }

    /**
     * The quality rank of a single token if it is a known resolution/quality tag (`4K`, `FHD`, `HD`,
     * `SD`, `UHD`…), matched whole-word and case-insensitively, else null. Exposed so the VOD title
     * cleaner strips exactly the tags this normaliser recognises rather than reinventing the list.
     */
    fun qualityRankOfToken(token: String): Int? = QUALITY_RANKS[token.uppercase()]

    /** Whether a single token is a non-resolution stream marker (`RAW`, `HEVC`, `60FPS`, `HDR`…). */
    fun isStreamMarker(token: String): Boolean = token.uppercase() in EXTRA_TOKENS

    /**
     * One character of a divider's banner: anything but letters, digits, whitespace and the
     * punctuation that appears inside real names (`. + & ( ) ' / : [ ]`), so `BBC One...` and
     * `ITV+++` style truncations are not banners.
     */
    private const val BANNER_CHAR = """[^\p{L}\p{Nd}\s.+&()'/:\[\]]"""

    /** At least three banner characters at the start AND at the end: `==== UK ====`. */
    private val BANNER_BOTH_ENDS = ReusedRegex("""^\s*$BANNER_CHAR{3,}.*$BANNER_CHAR{3,}\s*$""")

    /** Not one letter or digit, in any script: `------`, `*****`. */
    private val NO_LETTER_OR_DIGIT = ReusedRegex("""[\p{L}\p{N}]""")

    /**
     * Whether [raw] is a divider row rather than a channel: `###### ROMANIA ######`,
     * `*** SPORTS ***`, `==== PRIME ====`, or a row of nothing but decoration (`------`).
     * Providers use these rows as category headings that happen to be playable entries.
     *
     * The one rule for both uses: import hides these rows, and guide matching skips them (the
     * words inside, `RELAX` or `ROMANIA`, are a category label, and matching them to the real
     * channel of that name shows a programme on a row with no stream). Decoration at one end
     * only does not count: `*** Sky Sports Box Office` is a real channel with an eye-catcher,
     * still shown, so it must still get its guide.
     */
    fun isSeparatorRow(raw: String): Boolean {
        val t = foldSuperscripts(raw).trim()
        if (BANNER_BOTH_ENDS.matches(t)) return true
        return t.length >= 3 && !NO_LETTER_OR_DIGIT.containsMatchIn(t)
    }

    fun normalize(raw: String): Normalized {
        val otherAlphabet = raw.any(::isOfOtherAlphabet)
        // Fold superscript decorations (ᴴᴰ → HD) so the token pass can see them.
        var working = foldSuperscripts(raw.trim())
        // `й` can come as one character or as `и` with an accent after it.
        if (otherAlphabet) working = Normalizer.normalize(working, Normalizer.Form.NFC)

        // Country prefix BEFORE decoration stripping: the brackets in `[UK]` are the
        // delimiter, and the decoration pass would eat them and lose the tag.
        var region: String? = null
        COUNTRY_PREFIX.find(working)?.let { match ->
            region = match.groupValues[1].ifEmpty { match.groupValues[2] }
            working = working.removeRange(match.range)
        }

        working = DECORATION.replace(working, " ")

        // Tokenise and pull out quality/extra markers wherever they appear.
        var bestRank = 0
        val labelParts = ArrayList<String>(2)
        val keptTokens = ArrayList<String>()

        for (token in working.split(' ', '\t', '/').filter { it.isNotBlank() }) {
            val bare = token.trim('.', ',', ':', ';', '|', '-', '(', ')', '[', ']')
            if (bare.isEmpty()) continue
            val upper = bare.uppercase()

            val rank = QUALITY_RANKS[upper]
            when {
                rank != null -> {
                    if (rank > bestRank) bestRank = rank
                    labelParts += upper
                }
                upper in EXTRA_TOKENS -> labelParts += bare
                else -> keptTokens += bare
            }
        }

        val base = MULTI_SPACE.replace(keptTokens.joinToString(" "), " ").trim()
        val ownKey = groupKeyOf(base)
        val key = ownKey.ifEmpty { groupKeyOf(raw) }

        return Normalized(
            baseName = base.ifEmpty { raw.trim() },
            groupKey = key,
            qualityRank = bestRank,
            qualityLabel = labelParts.joinToString(" "),
            region = region,
            keyFromName = ownKey.isNotEmpty(),
            formerKey = if (otherAlphabet) groupKeyOf(latinPartOf(base)).ifEmpty { groupKeyOf(latinPartOf(raw)) } else key,
        )
    }

    /**
     * The canonical join key: lowercase letters and digits only.
     *
     * Aggressive on purpose. `BBC One`, `BBC1`, `bbc-one` and `B B C One` should all meet in
     * the middle — false negatives here mean channels with no guide, which is the failure
     * users actually notice. The word-number folding handles `BBC ONE` vs `BBC 1`.
     *
     * The letters of every other alphabet count as well. Without them all of a Russian or Arabic
     * list would be copies of a few channels, told apart by nothing but their numbers. Accented
     * Latin letters are left out, on both sides of any comparison.
     */
    fun groupKeyOf(name: String): String = keyWordsOf(name).joinToString("")

    /**
     * [name] without what is written in another alphabet: `CCTV-1 综合` gives `CCTV-1`, `ЗВЕЗДА` nothing.
     */
    fun latinPartOf(name: String): String =
        if (name.none(::isOfOtherAlphabet)) name
        else buildString(name.length) { for (c in name) append(if (isOfOtherAlphabet(c)) ' ' else c) }.trim()

    /**
     * Offsets inside [groupKeyOf]`(name)` at which a word ends (the full length included).
     *
     * The group key throws the spaces away, so `bridge` looks like a prefix of
     * `bridgeportislanders`. The matcher uses these offsets to accept a prefix match only where
     * a real word ends: `bbc1` ends a word in `BBC One London` (offset 4), `bridge` does not in
     * `Bridgeport Islanders`.
     */
    fun wordEndsOf(name: String): Set<Int> {
        val ends = HashSet<Int>()
        var offset = 0
        for (word in keyWordsOf(name)) {
            offset += word.length
            ends += offset
        }
        return ends
    }

    // Split CamelCase first so `BbcOne` sees the same words as `BBC One`, then fold
    // number WORDS to digits — whole words only, never substrings, or `money` becomes
    // `m1y` on one side of a match and not the other.
    private fun keyWordsOf(name: String): List<String> {
        val text = CAMEL_BOUNDARY.replace(spelledOneWay(name), "$1 $2").lowercase()
        return buildString(text.length) {
            for (c in text) append(if (c in 'a'..'z' || c in '0'..'9' || isOfOtherAlphabet(c)) c else ' ')
        }
            .split(' ')
            .filter { it.isNotEmpty() }
            .map { word -> NUMBER_WORDS[word] ?: word }
    }

    /**
     * One spelling for what another alphabet can write in several ways: `Σκάι` and `ΣΚΑΪ`, `Звёзды` and
     * `Звезды`, Arabic with its short vowels or stretched, `٢` and `2`. Vowel signs that are a matter
     * of spelling stay. A name in the Latin alphabet comes back as it is.
     */
    private fun spelledOneWay(name: String): String {
        if (name.none(::isOfOtherAlphabet)) return name
        val plain = OPTIONAL_MARKS.replace(Normalizer.normalize(name, Normalizer.Form.NFD), "")
        return buildString(plain.length) {
            for (c in Normalizer.normalize(plain, Normalizer.Form.NFC)) {
                append(if (c.code > 127 && c.isDigit()) '0' + Character.digit(c, 10) else c)
            }
        }
    }

    /** Accents of Greek and Cyrillic, the vowel points of Hebrew and Arabic, and the stroke that stretches Arabic. */
    private val OPTIONAL_MARKS = ReusedRegex(
        """[\u0300-\u036F\u0483-\u0489\u0591-\u05C7\u0610-\u061A\u0640\u064B-\u065F\u0670\u06D6-\u06ED]"""
    )

    /** Whether [c] spells something in another alphabet than the Latin one: a letter, a vowel sign or a digit. */
    private fun isOfOtherAlphabet(c: Char): Boolean =
        c >= FIRST_OTHER_ALPHABET && LATIN_BEYOND.none { c in it } &&
            (c.isLetterOrDigit() || c.category == CharCategory.NON_SPACING_MARK || c.category == CharCategory.COMBINING_SPACING_MARK)

    /** Where Greek begins. Up to there Unicode is Latin letters and their accents. */
    private const val FIRST_OTHER_ALPHABET = '\u0370'

    /** More Latin letters, and the marks and symbols that belong to no alphabet. */
    private val LATIN_BEYOND = listOf(
        '\u1AB0'..'\u1AFF', '\u1D00'..'\u1EFF', '\u2000'..'\u2BFF', '\u2C60'..'\u2C7F', '\uA700'..'\uA7FF',
        '\uAB30'..'\uAB6F', '\uFB00'..'\uFB06', '\uFE00'..'\uFE2F', '\uFF00'..'\uFF60',
    )

    private val CAMEL_BOUNDARY = ReusedRegex("""([a-z])([A-Z])""")
    private val NUMBER_WORDS = mapOf(
        "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
        "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9",
    )
}
