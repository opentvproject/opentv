/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.parser

import app.opentv.core.SearchFold
import java.util.Locale

/**
 * Works out which language a channel, movie or show is in, from what the provider wrote, so the user can
 * hide the languages they never watch.
 *
 * Evidence, in the only places providers put it:
 *  1. a tag on the title itself: `EN - Barbie`, `[FR] Amélie`, `DE| RTL`, `|UK| BBC ONE`, `PL: TVP 1`,
 *     `TAMIL| Sun TV`, `Our Sticky Love (KR)`;
 *  2. the category name: the same tags, a language word (`Arabic Movies`, `Deutsch`) or a country with one
 *     language (`FRANCE`, `POLSKA`);
 *  3. the writing system of the title (Hangul, Thai, Greek…), where one script means one language.
 *
 * The rule that shapes everything: **answer only on positive evidence, otherwise `null`**. Hiding is
 * silent, so a wrong "hidden" is far worse than a title left visible. That is why
 *  - a tag that doubles as a country or an ordinary word is not trusted (`AR` is Arabic in one guide and
 *    Argentina in another, `IN`/`CA`/`BE` name countries with several languages, `IT:` opens real titles);
 *  - before a mere dash or colon a tag has to be in capitals: `Ron - The Return` is not Romanian;
 *  - the words of a competition say nothing (`Italian Serie A` can have any commentary), nor do those about
 *    subtitles (`Foreign (English Subtitles)`);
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
        add("en", "EN", "ENG", "US", "USA", "UK", "GB", "AU", "AUS", "NZ", "IE", "IRL")
        add("es", "ES", "ESP", "SPA", "LAT", "MX", "MEX", "ARG")
        add("fr", "FR", "FRA", "FRE")
        add("de", "DE", "GER", "DEU", "AT", "AUT")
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
        add("hr", "HR", "HRV", "CRO")
        add("bg", "BG", "BUL")
        add("sk", "SK", "SVK")
        add("sl", "SL", "SLO", "SVN")
        add("sr", "SR", "SRB", "RS")
        add("bs", "BIH")
        add("mk", "MK", "MKD")
        add("sq", "ALB")
        add("lt", "LT", "LTU")
        add("lv", "LV", "LVA")
        add("et", "EE")
        add("ja", "JP", "JPN")
        add("ko", "KR", "KOR")
        add("zh", "CN")
        add("vi", "VN")
        add("th", "TH")
        add("id", "ID")
        add("he", "HE", "HEB", "IL")
        add("hi", "HI", "HIN")
        add("fa", "FA", "IR", "IRN")
        add("ur", "UR", "PK", "PAK")
        add("ku", "KU", "KUR")
        // `AR` is left out on purpose; the three-letter form is unambiguous.
        add("ar", "ARA")
    }

    /**
     * Tags that are also ordinary words or names (`IT: Chapter Two`, `NO - Time to Die`, `Hi - …`). In a title
     * these are trusted only inside brackets or before a bar, never before a dash or a colon. A channel is no
     * sentence: `NO: NRK 1` and `IT - Rai 1` mean what they look like.
     */
    private val WORD_TAGS = setOf("IT", "NO", "ID", "HE", "HI", "SE", "AT", "EL", "RS", "MK", "LT", "LV", "EE", "IR", "PK", "KU", "IRL")

    /** Tags that are names or words unless they are in capitals: `(Fin)` closes a French series, `Dan` is a man. */
    private val NAME_TAGS = setOf("FIN", "DAN", "RON", "POL", "POR", "SPA", "LAT", "NOR", "HUN", "ARA", "SLO", "CRO", "ARG", "BUL")

    /** Tags that are words of a category's name as well: `UK NEWS`, `Netflix FR`. `DE`, `EN` and `ES` are too common as words. */
    private val WORDS_IN_CATEGORIES = setOf(
        "UK", "US", "USA", "ENG", "FR", "FRA", "GER", "NL", "PL", "POL", "TR", "TUR", "RU", "RUS", "PT", "BR", "ITA", "ESP",
        "GR", "RO", "HU", "CZ", "BG", "UA", "UKR", "DK", "SWE", "NOR", "ALB", "SRB", "CRO",
    )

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

    /** The languages written in the script [group]; none if it isn't one. */
    fun languagesOf(group: String): Set<String> = SCRIPT_MEMBERS[group].orEmpty().filterTo(LinkedHashSet()) { GROUP_OF_LANG[it] == group }

    /**
     * [hidden] after the switch of [language] was moved. A language can be off because its script is. When it
     * is switched on, so is the script, for titles that only show their script may well be in it. The other
     * languages in that script stay off.
     */
    fun switched(hidden: Set<String>, language: String, hide: Boolean): Set<String> {
        if (hide) return hidden + language
        val group = GROUP_OF_LANG[language]?.takeIf { it in hidden } ?: return hidden - language
        return hidden - group + languagesOf(group) - language
    }

    private val SCRIPT_LANG: Map<Character.UnicodeScript, String> = mapOf(
        Character.UnicodeScript.HANGUL to "ko",
        Character.UnicodeScript.THAI to "th",
        Character.UnicodeScript.GREEK to "el",
        Character.UnicodeScript.HEBREW to "he",
        Character.UnicodeScript.DEVANAGARI to "hi",
        Character.UnicodeScript.TAMIL to "ta",
        Character.UnicodeScript.TELUGU to "te",
        Character.UnicodeScript.BENGALI to "bn",
        Character.UnicodeScript.GURMUKHI to "pa",
        Character.UnicodeScript.GUJARATI to "gu",
        Character.UnicodeScript.KANNADA to "kn",
        Character.UnicodeScript.MALAYALAM to "ml",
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
        TAG_LANG.values.toSet() + SCRIPT_LANG.values.filter { !it.startsWith("und") } + listOf("mr", "az", "so")

    /** Countries where nearly every channel is in one language. Canada, Belgium, Switzerland and India aren't among them. */
    private val COUNTRY_LANG: Map<String, String> = buildMap {
        fun add(lang: String, countries: String) = countries.split(' ').forEach { put(it, lang) }
        add("en", "IE AU NZ")
        add("es", "ES MX AR CL CO PE VE EC UY")
        add("pt", "PT BR")
        add("de", "DE AT")
        add("ar", "EG IQ SY LB KW QA YE LY BH")
        add("zh", "CN TW")
        for ((lang, country) in listOf(
            "fr" to "FR", "it" to "IT", "nl" to "NL", "pl" to "PL", "ru" to "RU", "uk" to "UA", "tr" to "TR", "sv" to "SE",
            "no" to "NO", "da" to "DK", "fi" to "FI", "el" to "GR", "ro" to "RO", "cs" to "CZ", "sk" to "SK", "hu" to "HU",
            "hr" to "HR", "sl" to "SI", "sr" to "RS", "bg" to "BG", "sq" to "AL", "lt" to "LT", "lv" to "LV", "et" to "EE",
            "he" to "IL", "fa" to "IR", "ur" to "PK", "ja" to "JP", "vi" to "VN", "th" to "TH", "id" to "ID", "bn" to "BD",
            "hy" to "AM", "so" to "SO",
        )) put(country, lang)
    }

    /**
     * A language's or a country's name → language, lower-case and without accents. Built once from [Locale]:
     * the English names and those in the language itself.
     */
    private val NAME_LANG: Map<String, String> by lazy {
        val map = HashMap<String, String>()
        fun add(name: String, code: String) {
            val word = SearchFold.fold(name)
            // A display name that is just the code means the runtime has no data for it; skip it.
            if (word.length >= 4 && word != code) map.putIfAbsent(word, code)
        }
        for (code in KNOWN_LANGUAGES) {
            val locale = Locale(code)
            for (inWords in listOf(Locale.ENGLISH, locale)) add(locale.getDisplayLanguage(inWords), code)
        }
        for ((country, code) in COUNTRY_LANG) {
            for (inWords in listOf(Locale.ENGLISH, Locale(code))) add(Locale("", country).getDisplayCountry(inWords), code)
        }
        // Words providers use that Locale does not return, or not on every Android.
        for ((word, code) in listOf(
            "latino" to "es", "latina" to "es", "latam" to "es", "brasil" to "pt", "brazilian" to "pt",
            "mandarin" to "zh", "cantonese" to "zh", "farsi" to "fa", "kurdistan" to "ku", "korea" to "ko",
            "england" to "en", "british" to "en", "turkey" to "tr", "turkiye" to "tr", "holland" to "nl",
            "bosnia" to "bs", "bosna" to "bs", "macedonia" to "mk", "makedonija" to "mk", "srbija" to "sr",
            "azerbaijan" to "az", "bengali" to "bn", "bangla" to "bn", "arab" to "ar", "arabe" to "ar", "arabes" to "ar",
            // The same names as adjectives: FILMS FRANÇAISES, DEUTSCHE SERIEN, TÜRK FİLMLERİ.
            "francaise" to "fr", "francaises" to "fr", "deutsche" to "de", "deutscher" to "de", "italiana" to "it",
            "italiani" to "it", "italiane" to "it", "espanola" to "es", "espanolas" to "es", "espanoles" to "es",
            "portuguesa" to "pt", "portuguesas" to "pt", "brasileiro" to "pt", "brasileiros" to "pt", "brasileiras" to "pt",
            "polskie" to "pl", "turk" to "tr", "ceske" to "cs", "русские" to "ru", "українські" to "uk",
        )) map[word] = code
        map
    }

    /**
     * With one of these in a category's name, a language in it is that of a competition or of the subtitles,
     * and not what is spoken.
     */
    private val OTHER_MATTERS = setOf(
        "league", "liga", "laliga", "ligue", "lig", "bundesliga", "eredivisie", "cup", "copa", "coppa", "coupe", "pokal",
        "open", "prix", "gp", "f1", "formula", "motogp", "masters", "championship", "football", "futbol", "fussball",
        "soccer", "calcio", "rugby", "cricket", "tennis", "golf", "boxing", "ufc", "mma", "fifa", "uefa",
        "sub", "subs", "subbed", "subtitle", "subtitles", "subtitled", "vostfr", "legendado", "legendados", "legendas",
        "subtitulado", "subtitulada", "subtituladas", "subtitulados", "sottotitoli", "sottotitolati", "ondertiteld",
        "untertitel", "altyazi", "altyazili", "napisy",
    )

    private val LEADING_BRACKET = Regex("""^\s*[\[(]\s*([A-Za-z]{2,3})\s*[])]""")
    private val TRAILING_BRACKET = Regex("""[\[(]\s*([A-Za-z]{2,3})\s*[])]\s*$""")
    private val WORDS = Regex("""[\p{L}\p{M}\p{Nd}]+""")

    /** `Serie A` to `Serie D`: by itself the word is Italian for any series. */
    private val SERIE = Regex("""\bserie [a-d]\b""")

    /** What stands between the parts of a category's name: `VOD| FR| ACTION`, `SERIES - DE`. */
    private val BETWEEN_PARTS = Regex("""\s[-–—]\s|[|¦ǀ｜│┃▎•»]""")

    /** The language a provider category name announces, or null. Compute once per category, not per title. */
    fun ofCategory(name: String?): String? {
        if (name.isNullOrBlank()) return null
        val folded = ChannelNameNormalizer.foldSuperscripts(name)
        val found = LinkedHashSet<String>()
        tagOf(folded, isTitle = false)?.let { found += it }
        // A tag that is a part all by itself, wherever that is.
        for (part in folded.split(BETWEEN_PARTS).map(String::trim)) if (part.isInCapitals()) lookup(part, trusted = true)?.let { found += it }

        val words = WORDS.findAll(folded).map { it.value }.toList()
        val plain = words.map(SearchFold::fold)
        if (plain.none { it in OTHER_MATTERS } && !SERIE.containsMatchIn(plain.joinToString(" "))) {
            for (word in plain) NAME_LANG[word]?.let { found += it }
            for (word in words) if (word in WORDS_IN_CATEGORIES) TAG_LANG[word]?.let { found += it }
        }
        // Two different languages in one category name ("English-French Movies"): no single answer.
        return found.singleOrNull()
    }

    /**
     * The language of [title], or null when it cannot be said. [categoryLanguage] is [ofCategory] of the
     * title's category, passed in so a 20,000-title catalogue works the category out once, not 20,000 times.
     * [isChannel] tells the name of a channel from the title of a film or show; see [WORD_TAGS].
     */
    fun detect(title: String, categoryLanguage: String? = null, isChannel: Boolean = false): String? {
        val folded = ChannelNameNormalizer.foldSuperscripts(title)
        val tag = tagOf(folded, isTitle = !isChannel)
        val script = scriptOf(folded)

        if (tag != null && categoryLanguage != null && tag != categoryLanguage) return null
        val language = tag ?: categoryLanguage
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

    /**
     * The bars that set a tag off, and the lines, blocks, arrows and stars that providers draw in their place:
     * `UK| …`, `┃UK┃ …`, `UK ★ …`.
     */
    private fun isBar(c: Char) =
        c in "|¦ǀ｜•»" || c in '\u2190'..'\u21FF' || c in '\u2500'..'\u27BF' || c in '\u2B00'..'\u2BFF'

    /** A tag at the front of [text] (or, failing that, in brackets at the end), mapped to a language. */
    private fun tagOf(text: String, isTitle: Boolean): String? {
        // Read letter by letter, with a regex only where there is a bracket: on a 32-bit Fire Stick three regex
        // runs per title across a 50,000-row list are the difference between instant and a visible pause.
        val start = skipSpaces(text, 0)
        if (start < text.length) {
            if (text[start] == '[' || text[start] == '(') {
                LEADING_BRACKET.find(text)?.let { return lookup(it.groupValues[1], trusted = true) }
            } else {
                bareTagOf(text, start, isTitle)?.let { return it }
            }
        }
        var end = text.length - 1
        while (end >= 0 && text[end].isWhitespace()) end--
        if (end >= 0 && (text[end] == ']' || text[end] == ')')) {
            TRAILING_BRACKET.find(text)?.let { return lookup(it.groupValues[1], trusted = true) }
        }
        return null
    }

    /** The tag that stands at [start] without brackets, before a bar, a colon or a dash. */
    private fun bareTagOf(text: String, start: Int, isTitle: Boolean): String? {
        var from = start
        while (from < text.length && isBar(text[from])) from = skipSpaces(text, from + 1)
        var to = from
        while (to < text.length && text[to].isLetter()) to++
        val sign = skipSpaces(text, to)
        if (to - from < 2 || sign == text.length) return null
        val tag = text.substring(from, to)
        // Before a bar a whole word is as good: `FRENCH| …`.
        if (isBar(text[sign])) return if (tag.length <= 3) lookup(tag, trusted = true) else NAME_LANG[SearchFold.fold(tag)]
        if (tag.length > 3 || !tag.isInCapitals()) return null

        // `UK-VIP| …`, `DE FHD: …`: the tier or the quality belongs to the tag.
        val quality = if (text[sign] == '-') sign + 1 else sign
        var after = quality
        while (after < text.length && text[after].isLetterOrDigit()) after++
        val bar = skipSpaces(text, after)
        if (after > quality && bar < text.length && (isBar(text[bar]) || text[bar] == ':') && isTier(text.substring(quality, after))) {
            return lookup(tag, trusted = true)
        }

        if (text[sign] !in ":-–—") return null
        // `CRO-MAGNON`, `HE-MAN` and `PT-109` are one word each. `EN-Barbie` isn't.
        val apart = text[sign] == ':' || sign > to || text.getOrNull(sign + 1)?.isWhitespace() == true
        if (!apart && (tag.length > 2 || text.getOrNull(sign + 1)?.isLetter() != true)) return null
        // `ID` is the name of a channel as well.
        val language = lookup(tag, trusted = !isTitle && apart && tag != "ID") ?: return null
        // `FRA - GER`: a match, and not a channel from either.
        val next = skipSpaces(text, sign + 1)
        var end = next
        while (end < text.length && text[end].isLetter()) end++
        return language.takeIf { tag.length != 3 || end - next != 3 || text.substring(next, end) !in TAG_LANG }
    }

    private fun isTier(word: String) =
        word == "VIP" || ChannelNameNormalizer.qualityRankOfToken(word) != null || ChannelNameNormalizer.isStreamMarker(word)

    private fun skipSpaces(text: String, from: Int): Int {
        var at = from
        while (at < text.length && text[at].isWhitespace()) at++
        return at
    }

    private fun String.isInCapitals() = isNotEmpty() && all { it in 'A'..'Z' }

    private fun lookup(tag: String, trusted: Boolean): String? {
        val upper = tag.uppercase(Locale.ROOT)
        // Lower-case `it`/`no` inside brackets is a real word far more often than a code.
        if (upper in WORD_TAGS && (!trusted || tag != upper) || upper in NAME_TAGS && tag != upper) return null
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
