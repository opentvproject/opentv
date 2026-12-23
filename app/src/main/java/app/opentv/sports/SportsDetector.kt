/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

/** What a guide's category says of everything filed under it. */
internal class Filing(val kind: Kind, val sport: Sport = Sport.OTHER, val repeat: Boolean = false) {
    enum class Kind {
        SPORT,

        /** Something else, however much the titles read like sport. */
        NOT_SPORT,

        /** No category, or one that says nothing: only the title is left to go by. */
        UNFILED,
    }

    companion object {
        val NOT_SPORT = Filing(Kind.NOT_SPORT)
        val UNFILED = Filing(Kind.UNFILED)
    }
}

/** How much a title tells of which event it is. */
internal enum class Precision {
    /** Two sides against each other: the same match wherever both are named. */
    SIDES,

    /** A name of its own: "UFC 301", "Formula 1: Monaco Grand Prix". */
    NAMED,

    /** "Live Football" is any match, and five channels can have five of them. */
    VAGUE,
}

/**
 * What a title turned out to be about.
 *
 * @property repeat highlights, a repeat or a magazine rather than the event itself, where the guide says so.
 * @property subject the same for the same event however its title is dressed up: the two sides, if the
 *   title names them, or else its words.
 */
internal data class Sighting(val sport: Sport, val repeat: Boolean, val subject: String, val precision: Precision)

/**
 * Tells sport from everything else in the guide by what the guide itself says: the category or, where
 * there is none, a title that leaves no doubt.
 *
 * The two mistakes are not equal. A match that is missed is still in the guide; a film between the
 * matches makes the page look broken. So a title alone needs two things that point the same way, or one
 * that can't mean anything else.
 */
internal object SportsDetector {

    /** Everything at once, for a single airing. A whole guide reads each category once: see [fileUnder]. */
    fun spot(category: String?, title: String): Sighting? = spot(fileUnder(category), title)

    fun fileUnder(category: String?): Filing {
        if (category.isNullOrBlank()) return Filing.UNFILED
        val said = category.replace(ALL_BUT, "")
        val words = GuideWords.of(said)
        if (words.size == 0 || words.joined(0, words.size) in SAYS_NOTHING) return Filing.UNFILED
        val found = Phrasebook.find(words, inCategory = true)
        val unspaced = Phrasebook.findUnspaced(said)
        val clues = found.map { it.phrase } + unspaced
        val sport = clues.sport() ?: Sport.OTHER.takeIf { words.any { word -> SPORT_STEMS.any(word::startsWith) } }
        // "News/Sport" is the news; "Sports news" is about sport.
        val opening = clues.firstOrNull { it.clue == Clue.NEWS || it.sport != null }
        if (sport == null || opening?.clue == Clue.NEWS || clues.any { it.clue == Clue.RULES_OUT } ||
            words.any { word -> FICTION_ENDINGS.any(word::endsWith) }
        ) {
            return Filing.NOT_SPORT
        }
        return Filing(Filing.Kind.SPORT, sport, repeat = clues.any { it.clue in NOT_THE_EVENT })
    }

    fun spot(filing: Filing, title: String): Sighting? {
        if (filing.kind == Filing.Kind.NOT_SPORT) return null
        if (filing.kind == Filing.Kind.UNFILED && !Phrasebook.mayHold(title)) return null

        val words = GuideWords.of(if ('ᴺ' in title) title.replace(NEW_MARK, " ") else title)
        val found = Phrasebook.find(words)
        val unspaced = Phrasebook.findUnspaced(title)
        val against = sidesOf(words, found)
        if (filing.kind == Filing.Kind.UNFILED && !isSport(title, words, found, unspaced, against)) return null

        val sides = against ?: hostsOf(words, found)
        val clues = found.map { it.phrase } + unspaced
        val live = clues.any { it.clue == Clue.LIVE }
        return Sighting(
            sport = refine(filing.sport, clues),
            repeat = filing.repeat || isMarkedRepeat(title) ||
                clues.any { it.clue == Clue.REPEAT || (it.clue == Clue.SHOW && !live) },
            subject = sides ?: subjectOf(words, found),
            precision = when {
                sides != null -> Precision.SIDES
                namesEvent(title, words, found, unspaced) -> Precision.NAMED
                else -> Precision.VAGUE
            },
        )
    }

    /**
     * The two sides at the start of a description, as [Sighting.subject] has them. Many guides call every
     * match "Live Football" and begin the description with "Northport v Southbay from the Harbour Stadium".
     */
    fun sidesIn(about: String): String? {
        val words = GuideWords.of(about.take(LONGEST_OPENING))
        val found = Phrasebook.find(words)
        val at = found.firstOrNull { it.clue == Clue.AGAINST && it.from in 1 until words.size - 1 }?.from ?: return null
        if (words.partedAt(at) || words.partedAt(at + 1)) return null
        val first = segmentStart(words, at - 1)
        // "Live: …" may come before, a sentence about something else may not.
        if ((0 until first).any { index -> found.none { index in it.from until it.until } }) return null
        // The second name ends where the sentence goes on in small letters.
        var last = at + 1
        while (last < segmentEnd(words, at + 1) && words.couldBeName(last)) last++
        return if (isName(words, found, first, at) && isName(words, found, at + 1, last)) {
            sides(words.joined(first, at), words.joined(at + 1, last))
        } else {
            null
        }
    }

    /** The sport [text] is about, for an airing that is known to be sport. */
    fun sportIn(text: String): Sport? {
        if (!Phrasebook.mayHold(text)) return null
        return (Phrasebook.find(GuideWords.of(text)).map { it.phrase } + Phrasebook.findUnspaced(text)).sport()
            ?.takeIf { it != Sport.OTHER }
    }

    /** Whether anything is left of a title once the sport, the competition and words like "day 3" are taken away. */
    private fun namesEvent(title: String, words: GuideWords, found: List<Found>, unspaced: List<Phrase>): Boolean {
        if (unspaced.isNotEmpty()) {
            val rest = unspaced.fold(title.lowercase()) { text, phrase -> text.replace(phrase.words.first(), " ") }
            return rest.count { it.isLetterOrDigit() } > 2
        }
        return (0 until words.size).any { index ->
            val word = words[index]
            word !in NOT_IN_A_NAME && found.none { index in it.from until it.until } &&
                // "UFC 301" is one evening; "Round 12" and "2027" are not.
                if (word.all { it.isDigit() }) word.length == 3 else word.length > 2
        }
    }

    private fun refine(filed: Sport, clues: List<Phrase>): Sport = when (filed) {
        Sport.OTHER -> clues.sport() ?: filed
        // Where football is another game, that is what the guide calls it.
        Sport.FOOTBALL -> clues.sport()?.takeIf { it in OTHER_FOOTBALLS } ?: filed
        else -> filed
    }

    /**
     * The sport that a name, a competition or a programme among these stands for. A name counts before a
     * competition: the Premier League has darts as well, and the Bundesliga handball.
     */
    private fun List<Phrase>.sport(): Sport? {
        val told = firstOrNull { it.sport in OTHER_FOOTBALLS }
            ?: firstOrNull { it.clue == Clue.NAME || it.clue == Clue.NAME_IN_CATEGORY }
            ?: firstOrNull { it.sport != null && it.sport != Sport.OTHER }
            ?: firstOrNull { it.sport != null }
        return told?.sport
    }

    private fun isSport(
        title: String,
        words: GuideWords,
        found: List<Found>,
        unspaced: List<Phrase>,
        sides: String?,
    ): Boolean {
        val clues = found.map { it.clue }
        if (Clue.RULES_OUT in clues || unspaced.any { it.clue == Clue.RULES_OUT }) return false
        if (words.joined(0, words.size) in TITLES_OF_THEIR_OWN) return false
        if (isUnspacedSport(title, unspaced)) return true
        if (Clue.EVENT in clues || Clue.SHOW in clues) return true
        if (found.any { it.clue == Clue.EVENT_ALONE && it.standsAlone(words, found) }) return true
        val named = found.any { it.namesSport }
        if (named && (opensWithSport(words, found) || saidLive(found))) return true
        val competition = Clue.HINT in clues || Clue.EVENT_ALONE in clues
        return if (named) competition || sides != null else competition && sides != null && Clue.NOT_SPORT !in clues
    }

    private val Found.namesSport: Boolean get() = clue == Clue.NAME || clue == Clue.SPORT

    /** "Tennis: …", "Live Tennis …", or "Tennis" and nothing else. */
    private fun opensWithSport(words: GuideWords, found: List<Found>): Boolean {
        val opening = found.dropWhile { it.clue == Clue.LIVE && it.from == 0 }
        val start = if (found.size > opening.size) found[0].until else 0
        val name = opening.firstOrNull()?.takeIf { it.namesSport && it.from == start } ?: return false
        val next = opening.getOrNull(1)?.takeIf { it.from == name.until }
        return start > 0 || words.partedAt(name.until) || next?.clue in GOES_WITH_SPORT
    }

    /** "… Live Boxing", "… Boxing live". */
    private fun saidLive(found: List<Found>): Boolean = found.zipWithNext().any { (one, two) ->
        one.until == two.from && ((one.clue == Clue.LIVE && two.namesSport) || (one.namesSport && two.clue == Clue.LIVE))
    }

    /** Whether nothing but a season or "highlights" shares the stretch between two marks with this. */
    private fun Found.standsAlone(words: GuideWords, found: List<Found>): Boolean {
        fun goesWith(index: Int) = words[index].all { it.isDigit() } ||
            found.any { index in it.from until it.until && (it.clue == Clue.LIVE || it.clue == Clue.REPEAT || it.clue == Clue.HINT) }
        var first = from
        while (!words.partedAt(first)) if (goesWith(first - 1)) first-- else return false
        var next = until
        while (!words.partedAt(next)) if (goesWith(next)) next++ else return false
        return true
    }

    /**
     * Without spaces there are no words to weigh. The sport's name has to open the title, or stand with
     * two sides or a word for live.
     */
    private fun isUnspacedSport(title: String, clues: List<Phrase>): Boolean {
        if (clues.any { it.clue == Clue.EVENT || it.clue == Clue.SHOW }) return true
        val names = clues.filter { it.clue == Clue.NAME || it.clue == Clue.SPORT }.map { it.words.first() }
        if (names.isEmpty()) return false
        val text = title.lowercase().dropWhile { !it.isLetter() }
        return names.any(text::startsWith) || UNSPACED_SIGNS.any { it in text }
    }

    /** Two sides against each other, the same whichever is named first. */
    private fun sides(one: String, other: String): String = if (one < other) "$one/$other" else "$other/$one"

    /** "A v B", or "A - B" when both read like names and nothing else. */
    private fun sidesOf(words: GuideWords, found: List<Found>): String? {
        for (at in 1 until words.size) {
            if (words.againstAt(at)) return sidesAround(words, found, at, at) ?: continue
            val against = found.any { it.from == at && it.clue == Clue.AGAINST }
            if (against && !words.partedAt(at) && !words.partedAt(at + 1)) {
                val spelledOut = words[at].length > 1
                // "Rocky V", "Racer X": a letter only stands between two names.
                if (spelledOut || (words.couldBeName(at - 1) && words.couldBeName(at + 1))) {
                    sidesAround(words, found, at, at + 1)?.let { return it }
                }
            }
        }
        for (at in 1 until words.size) {
            if (!words.dashAt(at)) continue
            val first = segmentStart(words, at - 1)
            val last = segmentEnd(words, at)
            if (isName(words, found, first, at) && isName(words, found, at, last)) {
                return sides(words.joined(first, at), words.joined(at, last))
            }
        }
        return null
    }

    /**
     * "Bears at Kings", as American guides have it. It takes a title that is about sport already: so
     * much else is at somewhere.
     */
    private fun hostsOf(words: GuideWords, found: List<Found>): String? {
        for (at in 1 until words.size - 1) {
            if (words[at] != "at" || words.partedAt(at) || words.partedAt(at + 1)) continue
            val first = segmentStart(words, at - 1)
            val last = segmentEnd(words, at + 1)
            if (isName(words, found, first, at) && isName(words, found, at + 1, last)) {
                return sides(words.joined(first, at), words.joined(at + 1, last))
            }
        }
        return null
    }

    /** The sides that end before word [until] and start at word [from], without "Live" or "Premier League" stuck to them. */
    private fun sidesAround(words: GuideWords, found: List<Found>, until: Int, from: Int): String? {
        fun isClue(index: Int) = found.any { index in it.from until it.until && it.clue != Clue.NOT_SPORT }
        val segmentStart = segmentStart(words, until - 1)
        val segmentEnd = segmentEnd(words, from)
        if (segmentStart >= until || from >= segmentEnd) return null
        var first = segmentStart
        while (first < until && isClue(first)) first++
        var last = segmentEnd
        while (last > from && isClue(last - 1)) last--
        return sides(
            words.joined(if (first < until) first else segmentStart, until),
            words.joined(from, if (last > from) last else segmentEnd),
        )
    }

    private fun isName(words: GuideWords, found: List<Found>, from: Int, until: Int): Boolean =
        until - from in 1..LONGEST_NAME && words.couldBeName(from) &&
            (from until until).none { words[it] in NOT_IN_A_NAME } &&
            (from until until).any { index -> words[index].any { it.isLetter() } } &&
            found.none { it.from < until && it.until > from && it.clue != Clue.NOT_SPORT }

    private fun segmentStart(words: GuideWords, index: Int): Int {
        var at = index
        while (!words.partedAt(at)) at--
        return at
    }

    private fun segmentEnd(words: GuideWords, index: Int): Int {
        var at = index + 1
        while (!words.partedAt(at)) at++
        return at
    }

    private fun isMarkedRepeat(title: String): Boolean =
        title.any { it == '(' || it == '[' || it == 'ᴿ' } && REPEAT_MARK.containsMatchIn(title)

    /** The title without "live", so that one guide's "Live: Super Sunday" is another's "Super Sunday". */
    private fun subjectOf(words: GuideWords, found: List<Found>): String =
        (0 until words.size).filter { index -> found.none { it.clue == Clue.LIVE && index in it.from until it.until } }
            .joinToString(" ") { words[it] }

    private val OTHER_FOOTBALLS = setOf(Sport.AMERICAN_FOOTBALL, Sport.AUSTRALIAN_FOOTBALL)
    private val NOT_THE_EVENT = setOf(Clue.REPEAT, Clue.SHOW, Clue.NEWS)
    private val GOES_WITH_SPORT = setOf(Clue.LIVE, Clue.REPEAT, Clue.HINT, Clue.FOLLOWS, Clue.EVENT, Clue.EVENT_ALONE)

    /** Sport in compounds and inflections: "Sportsendung", "sportowy", "спортивные", "αθλητικός". */
    private val SPORT_STEMS = listOf("sport", "спорт", "αθλητ", "رياض", "الرياض", "ספורט", "urheil")

    /** "Sportfilm", "Boxerdrama". */
    private val FICTION_ENDINGS = listOf("film", "filme", "drama", "komodie")

    private val UNSPACED_SIGNS = listOf("×", " vs ", " vs.", "対", "中継", "直播", "중계", "ถ่ายทอดสด")

    /** "(R)", "[Rpt]", ᴿ. Not "(W)", which is more often said of a women's match. */
    private val REPEAT_MARK = Regex("""[(\[]\s*(?:r|rpt|rep)\.?\s*[)\]]|ᴿ""", RegexOption.IGNORE_CASE)

    /** ᴺᵉʷ or ᴺᴱᵂ, which some guides end a title with. */
    private val NEW_MARK = Regex("ᴺ[ᴱᵉ][ᵂʷ]")

    /** Digital television's own list of genres has "Team sports (excluding football)". */
    private val ALL_BUT =
        Regex("""\b(?:excluding|except|außer|ohne|hors|sauf|excepto|excluyendo|eccetto|escluso)\b.*""", RegexOption.IGNORE_CASE)

    /** "Brighton & Hove Albion", "SV Werder Bremen II" and a word to spare. */
    private const val LONGEST_NAME = 5

    /** As much of a description as may come before the end of its first sentence. */
    private const val LONGEST_OPENING = 80

    /** What follows a dash in a title when it isn't the other side. */
    private val NOT_IN_A_NAME = words(
        """
        part, teil, partie, parte, episode, episodio, épisode, folge, odcinek, серия, часть, bölüm, season, saison, staffel,
        temporada, stagione, sezon, сезон, day, tag, jour, día, giorno, dzień, день, round, runde, ronde, runda, stage, etappe, étape,
        etapa, tappa, этап, week, woche, race, rennen, lauf, course, carrera, gara, corrida, sprint, practice, training, session,
        group, gruppe, groupe, grupo, gruppo, grupa, группа, set, heat, warm, men, women, mens, womens, herren, damen, männer, frauen,
        hommes, femmes, messieurs, dames, hombres, mujeres, masculino, femenino, uomini, donne, mężczyzn, kobiet, мужчины, женщины,
        final, finals, finale, finał, финал, semi, semifinal, semifinals, semifinale, quarter, quarterfinal, halbfinale, viertelfinale,
        achtelfinale, полуфинал, четвертьфинал, tour, the, les, der, die, das, il
        """,
    )

    private val SAYS_NOTHING = words(SportsWords.SAYS_NOTHING)
    private val TITLES_OF_THEIR_OWN = words(SportsWords.TITLES_OF_THEIR_OWN)

    private fun words(list: String): Set<String> =
        list.split(',', '\n').filter { it.isNotBlank() }
            .mapTo(HashSet()) { entry -> GuideWords.of(entry).let { it.joined(0, it.size) } }

    private inline fun GuideWords.any(test: (String) -> Boolean): Boolean = (0 until size).any { test(this[it]) }
}
