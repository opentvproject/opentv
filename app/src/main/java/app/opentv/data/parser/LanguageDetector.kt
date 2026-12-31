/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.parser

import java.util.Locale

/**
 * Works out which language a channel, movie or show is in, from what the provider wrote, so the user can
 * hide the languages they never watch.
 *
 * Evidence, in the only places providers put it:
 *  1. a tag on the title itself: `EN - Barbie`, `[FR] Amélie`, `DE| RTL`, `Our Sticky Love (KR)`;
 *  2. the category name: the same tags, or a language word (`Arabic Movies`, `Deutsch`);
 *  3. the writing system of the title (Hangul, Thai, Greek…), where one script means one language.
 *
 * The rule that shapes everything: **answer only on positive evidence, otherwise `null`**. Hiding is
 * silent, so a wrong "hidden" is far worse than a title left visible. That is why
 *  - a tag that doubles as a country or an ordinary word is not trusted (`AR` is Arabic in one guide and
 *    Argentina in another, `IN`/`CA`/`BE` name countries with several languages, `IT:` opens real titles);
 *  - two pieces of evidence that disagree give `null`;
 *  - a script shared by several languages (Cyrillic, Arabic, Han) is reported as a script group
 *    ([SCRIPT_CYRILLIC]…), never as a guessed single language;
 *  - a Latin-script title with no tag (`Parasite`) is unknown. Latin script cannot separate English from
 *    Spanish from French, so no amount of cleverness here would be more than a guess.
 *
 * Language names are not stored here: they come from [Locale], which already knows them in every
 * language. The app's `strings.xml` files were considered and rejected as a source. They hold the app's
 * own UI text, not provider vocabulary, and say nothing about a channel.
 *
 * Deliberately separate from [ChannelNameNormalizer] and [VodTitleCleaner]: those decide matching and
 * display, where a missed tag is cosmetic. This decides what disappears, so its tag list is stricter.
 */
object LanguageDetector {

    /** Cyrillic titles with nothing saying which language (Russian, Ukrainian, Bulgarian, Serbian…). */
    const val SCRIPT_CYRILLIC = "und-Cyrl"

    /** Arabic-script titles with nothing saying which language (Arabic, Persian, Urdu…). */
    const val SCRIPT_ARABIC = "und-Arab"

    /** Han-only titles: Chinese, or Japanese written without kana. */
    const val SCRIPT_HAN = "und-Hani"

    /**
     * Provider tag → ISO 639-1 language. Only tags that name one language in practice. `UK` is the United
     * Kingdom, never Ukrainian, in every guide checked (Ukraine is `UA`).
     */
    private val TAG_LANG: Map<String, String> = buildMap {
        fun add(lang: String, vararg tags: String) = tags.forEach { put(it, lang) }
        add("en", "EN", "ENG", "US", "USA", "UK", "GB", "AU", "AUS", "NZ", "IE")
        add("es", "ES", "ESP", "SPA", "LAT", "MX", "MEX")
        add("fr", "FR", "FRA", "FRE")
        add("de", "DE", "GER", "DEU")
        add("it", "IT", "ITA")
        add("pt", "PT", "POR", "BR", "BRA")
        add("nl", "NL", "DUT")
        add("pl", "PL", "POL")
        add("ru", "RU", "RUS")
        add("uk", "UA", "UKR")
        add("tr", "TR", "TUR")
        add("sv", "SV", "SWE", "SE")
        add("no", "NO", "NOR")
        add("da", "DA", "DAN", "DK")
        add("fi", "FI", "FIN")
        add("el", "EL", "GRE", "GR")
        add("ro", "RO", "RON")
        add("cs", "CS", "CZE", "CZ")
        add("hu", "HU", "HUN")
        add("hr", "HR")
        add("bg", "BG")
        add("sk", "SK")
        add("sl", "SL")
        add("sr", "SR")
        add("ja", "JP", "JPN")
        add("ko", "KR", "KOR")
        add("zh", "CN")
        add("vi", "VN")
        add("th", "TH")
        add("id", "ID")
        add("he", "HE", "HEB", "IL")
        add("hi", "HI", "HIN")
        add("fa", "FA")
        add("ur", "UR")
        // `AR` is left out on purpose; the three-letter form is unambiguous.
        add("ar", "ARA")
    }

    /**
     * Tags that are also ordinary words or names (`IT: Chapter Two`, `NO - Time to Die`, `Hi - …`). These are
     * trusted only inside brackets or before a pipe, never after a bare dash.
     */
    private val WORD_TAGS = setOf("IT", "NO", "ID", "HE", "HI", "SE")

    /** Which languages a script group can hold, so `Cyrillic title + category "Russian"` is not a conflict. */
    private val SCRIPT_MEMBERS: Map<String, Set<String>> = mapOf(
        SCRIPT_CYRILLIC to setOf("ru", "uk", "bg", "sr", "mk", "be"),
        SCRIPT_ARABIC to setOf("ar", "fa", "ur"),
        SCRIPT_HAN to setOf("zh", "ja", "ko"),
    )

    private val GROUP_OF_LANG: Map<String, String> = buildMap {
        for ((group, members) in SCRIPT_MEMBERS) {
            // Han is only compatibility: hiding "Han characters" must not hide Korean or Japanese-by-kana.
            if (group != SCRIPT_HAN) members.forEach { put(it, group) }
        }
    }

    /**
     * The script group a specific language belongs to, or null. Hiding `und-Cyrl` hides Russian and Ukrainian
     * too, because "Cyrillic script" is exactly what the user ticked.
     */
    fun scriptGroupOf(language: String): String? = GROUP_OF_LANG[language]

    private val SCRIPT_LANG: Map<Character.UnicodeScript, String> = mapOf(
        Character.UnicodeScript.HANGUL to "ko",
        Character.UnicodeScript.THAI to "th",
        Character.UnicodeScript.GREEK to "el",
        Character.UnicodeScript.HEBREW to "he",
        Character.UnicodeScript.DEVANAGARI to "hi",
        Character.UnicodeScript.TAMIL to "ta",
        Character.UnicodeScript.TELUGU to "te",
        Character.UnicodeScript.BENGALI to "bn",
        Character.UnicodeScript.GEORGIAN to "ka",
        Character.UnicodeScript.ARMENIAN to "hy",
        Character.UnicodeScript.HIRAGANA to "ja",
        Character.UnicodeScript.KATAKANA to "ja",
        Character.UnicodeScript.CYRILLIC to SCRIPT_CYRILLIC,
        Character.UnicodeScript.ARABIC to SCRIPT_ARABIC,
        Character.UnicodeScript.HAN to SCRIPT_HAN,
    )

    /** Languages a user can meaningfully be offered: everything a tag, a name or a script can produce. */
    private val KNOWN_LANGUAGES: Set<String> =
        TAG_LANG.values.toSet() + SCRIPT_LANG.values.filter { !it.startsWith("und") }

    /** A language word in a category name → language. Built once from [Locale]: English and native names. */
    private val NAME_LANG: Map<String, String> by lazy {
        val map = HashMap<String, String>()
        for (code in KNOWN_LANGUAGES) {
            val locale = Locale(code)
            for (name in listOf(locale.getDisplayLanguage(Locale.ENGLISH), locale.getDisplayLanguage(locale))) {
                val word = name.lowercase(Locale.ROOT)
                // A display name that is just the code means the runtime has no data for it; skip it.
                if (word.length >= 4 && word != code) map.putIfAbsent(word, code)
            }
        }
        // Words providers use that Locale does not return.
        map["latino"] = "es"; map["latina"] = "es"
        map["brasil"] = "pt"; map["brazilian"] = "pt"
        map["mandarin"] = "zh"; map["cantonese"] = "zh"
        map["farsi"] = "fa"
        map
    }

    private val LEADING_BRACKET = Regex("""^\s*[\[(]\s*([A-Za-z]{2,3})\s*[])]""")
    private val LEADING_BARE = Regex("""^\s*([A-Za-z]{2,3})\s*([|\-–—])""")
    private val TRAILING_BRACKET = Regex("""[\[(]\s*([A-Za-z]{2,3})\s*[])]\s*$""")
    private val WORDS = Regex("""\p{L}+""")

    /** The language a provider category name announces, or null. Compute once per category, not per title. */
    fun ofCategory(name: String?): String? {
        if (name.isNullOrBlank()) return null
        val folded = ChannelNameNormalizer.foldSuperscripts(name)
        val found = LinkedHashSet<String>()
        tagOf(folded)?.let { found += it }
        for (word in WORDS.findAll(folded)) NAME_LANG[word.value.lowercase(Locale.ROOT)]?.let { found += it }
        // Two different languages in one category name ("English-French Movies"): no single answer.
        return found.singleOrNull()
    }

    /**
     * The language of [title], or null when it cannot be said. [categoryLanguage] is [ofCategory] of the
     * title's category, passed in so a 20,000-title catalogue works the category out once, not 20,000 times.
     */
    fun detect(title: String, categoryLanguage: String? = null): String? {
        val folded = ChannelNameNormalizer.foldSuperscripts(title)
        val specific = LinkedHashSet<String>()
        tagOf(folded)?.let { specific += it }
        categoryLanguage?.let { specific += it }
        val script = scriptOf(folded)

        if (specific.size > 1) return null
        val language = specific.singleOrNull()
        if (script == null) return language

        val members = SCRIPT_MEMBERS[script]
        return when {
            language == null -> script
            // A script that pins one language (Hangul = Korean) must agree with the tag.
            members == null -> if (language == script) language else null
            language in members -> language
            else -> null
        }
    }

    /** A tag at the front of [text] (or, failing that, at the end), mapped to a language. */
    private fun tagOf(text: String): String? {
        // The regexes below are the rule; these checks only skip a regex that cannot match. Most titles
        // ("Barbie", "The Matrix (1999)") fail them, and on a 32-bit Fire Stick three regex runs per title
        // across a 50,000-row list is the difference between instant and a visible pause.
        var start = 0
        while (start < text.length && text[start].isWhitespace()) start++
        if (start < text.length) {
            val first = text[start]
            if (first == '[' || first == '(') {
                LEADING_BRACKET.find(text)?.let { return lookup(it.groupValues[1], trusted = true) }
            } else if (asciiLetter(first)) {
                // The tag is exactly two or three letters, so a longer word cannot be one.
                var end = start
                while (end < text.length && asciiLetter(text[end])) end++
                if (end - start in 2..3) {
                    LEADING_BARE.find(text)?.let { m ->
                        lookup(m.groupValues[1], trusted = m.groupValues[2] == "|" || m.groupValues[1].uppercase() !in WORD_TAGS)
                            ?.let { return it }
                    }
                }
            }
        }
        var end = text.length - 1
        while (end >= 0 && text[end].isWhitespace()) end--
        if (end >= 0 && (text[end] == ']' || text[end] == ')')) {
            TRAILING_BRACKET.find(text)?.let { return lookup(it.groupValues[1], trusted = true) }
        }
        return null
    }

    private fun asciiLetter(c: Char) = c in 'A'..'Z' || c in 'a'..'z'

    private fun lookup(tag: String, trusted: Boolean): String? {
        val upper = tag.uppercase(Locale.ROOT)
        // Lower-case `it`/`no` inside brackets is a real word far more often than a code.
        if (upper in WORD_TAGS && tag != upper) return null
        if (!trusted && upper in WORD_TAGS) return null
        return TAG_LANG[upper]
    }

    /**
     * The script group or script language of [text] when non-Latin letters outnumber Latin ones, so
     * `Pokémon 포켓몬` is not called Korean but `포켓몬 Pokémon` is. Kana beats Han: a title with any kana is
     * Japanese. Latin and mixed-but-Latin-led titles return null, which means "no script evidence".
     */
    private fun scriptOf(text: String): String? {
        var latin = 0
        var hasKana = false
        val counts = HashMap<String, Int>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (!Character.isLetter(cp)) continue
            // ASCII is Latin by definition; skipping the script lookup for it is most of this loop's cost.
            if (cp < 0x80) {
                latin++
                continue
            }
            val script = Character.UnicodeScript.of(cp)
            if (script == Character.UnicodeScript.LATIN) {
                latin++
                continue
            }
            val tag = SCRIPT_LANG[script] ?: continue
            if (script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA) hasKana = true
            counts.merge(tag, 1, Int::plus)
        }
        if (counts.isEmpty()) return null
        if (hasKana) return "ja"
        val best = counts.maxByOrNull { it.value } ?: return null
        return if (best.value > latin) best.key else null
    }

    /** Whether [language] (from [detect]) is covered by the user's [hidden] set, directly or by its script group. */
    fun isHidden(language: String?, hidden: Set<String>): Boolean {
        if (language == null || hidden.isEmpty()) return false
        return language in hidden || GROUP_OF_LANG[language]?.let { it in hidden } == true
    }
}
