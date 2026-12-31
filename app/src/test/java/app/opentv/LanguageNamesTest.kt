/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.parser.LanguageDetector
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * What [LanguageDetector] makes of names the way providers write them. What it recognises can be hidden, and
 * then nobody sees that it was there: so the names that must say nothing are as much part of this as the others.
 */
class LanguageNamesTest {

    private fun channel(name: String) = LanguageDetector.detect(name, isChannel = true)

    private fun title(name: String) = LanguageDetector.detect(name)

    @Test
    fun `a tag in front of a name`() {
        for (name in listOf(
            "UK| Harbour", "UK | Harbour", "|UK| Harbour", "||UK|| Harbour", "[UK] Harbour", "(UK) Harbour", "UK: Harbour", "UK : Harbour", "UK - Harbour",
            "UK ✦ Harbour", "UK • Harbour", "UK ▎Harbour", "UK ┃ Harbour", "┃UK┃ Harbour", "UK │ Harbour", "UK ★ Harbour", "UK ► Harbour", "UK » Harbour", "UK ➤ Harbour",
            "UK-VIP| Harbour", "UK VIP | Harbour", "UK FHD| Harbour", "UK HD: Harbour", "UK ᴴᴰ| Harbour", "Harbour (UK)", "Harbour (2019) (UK)", "Harbour [ENG]",
        )) {
            assertWithMessage(name).that(channel(name)).isEqualTo("en")
            assertWithMessage(name).that(title(name)).isEqualTo("en")
        }
    }

    @Test
    fun `tags and names of many countries`() {
        for ((name, language) in listOf(
            "ALB| Porti" to "sq", "SRB| Luka" to "sr", "CRO| Luka" to "hr", "BIH| Luka" to "bs", "MKD| Luka" to "mk", "SLO| Luka" to "sl", "SVK| Luka" to "sk",
            "SWE| Hamn" to "sv", "AUT| Hafen" to "de", "LTU| Uostas" to "lt", "LV| Osta" to "lv", "EE| Sadam" to "et", "ARG| Puerto" to "es", "PAK| Harbour" to "ur", "KU| Harbour" to "ku",
            "FRANCE| Port" to "fr", "FRENCH| Port" to "fr", "ITALIA| Porto" to "it", "TÜRKİYE| Liman" to "tr", "POLSKA| Port" to "pl", "LATINO| Puerto" to "es",
            "TAMIL| Harbour" to "ta", "PUNJABI| Harbour" to "pa", "ARABIC| Harbour" to "ar",
        )) assertWithMessage(name).that(channel(name)).isEqualTo(language)
    }

    /** `NO: …` is a Norwegian channel. As the title of a film it can be anything. */
    @Test
    fun `tags that are also words are trusted for channels only`() {
        for ((name, language) in listOf(
            "NO: Havn" to "no", "NO - Havn" to "no", "IT: Porto Uno" to "it", "IT - Porto Uno" to "it", "SE: Hamn" to "sv", "AT: Hafen" to "de", "HI: Bandar" to "hi",
        )) {
            assertWithMessage(name).that(channel(name)).isEqualTo(language)
            assertWithMessage(name).that(title(name)).isNull()
        }
        assertThat(title("NO| Havn")).isEqualTo("no")
        assertThat(title("Porto (IT)")).isEqualTo("it")
    }

    @Test
    fun `names that say nothing about a language`() {
        for (name in listOf(
            "Harbour", "Le Port", "Ron - The Return", "Dan - A Life", "Us - 2019", "Fin - The End", "Lat - Harbour", "Sr - Harbour", "No - Harbour", "Hi - Harbour",
            "Pol-Position", "CRO-MAGNON", "SLO-MO", "HE-MAN", "PT-109", "Harbour (Fin)", "Harbour (Dan)", "Harbour (it)", "Harbour (no)",
            "ID - Crime Harbour", "ID: Crime Harbour", "FRA - GER", "ENG - ITA", "MLB : Harbour", "XXX - Harbour", "VIP - Harbour", "SPORT| Harbour", "4K| Harbour",
            // Countries with more than one language, and a tag that means two of them
            "CH| Hafen", "BE| Haven", "CA| Harbour", "IN| Harbour", "EX-YU| Luka", "AR| Harbour", "Harbour (AR)", "Harbour (CA)", "Harbour (SUB)",
        )) {
            assertWithMessage(name).that(channel(name)).isNull()
            assertWithMessage(name).that(title(name)).isNull()
        }
    }

    @Test
    fun `categories that name their language`() {
        for ((name, language) in listOf(
            "UK| NEWS" to "en", "UK NEWS" to "en", "VIP UK SPORTS" to "en", "24/7 US" to "en", "ENGLISH MOVIES" to "en", "EN - Movies" to "en",
            "FRANCE" to "fr", "FRENCH" to "fr", "FR - FILMS" to "fr", "Films Français" to "fr", "FILMS FRANÇAISES" to "fr", "VOD| FR| ACTION" to "fr", "SERIES | FR" to "fr", "NETFLIX FR" to "fr",
            "GERMANY" to "de", "DEUTSCHLAND" to "de", "DEUTSCHE FILME" to "de", "SERIES - DE" to "de", "VOD | DE | KINO" to "de", "CH| DE" to "de", "ÖSTERREICH" to "de",
            "ITALY" to "it", "ITALIA" to "it", "SPAIN" to "es", "ESPAÑA" to "es", "LATINO" to "es", "MOVIES - ES" to "es", "PORTUGAL" to "pt", "BRASIL" to "pt", "PT/BR FILMES" to "pt",
            "TURKEY" to "tr", "TÜRKİYE" to "tr", "TÜRK FİLMLERİ" to "tr", "TR 2024" to "tr", "POLAND" to "pl", "POLSKA" to "pl", "FILMY POLSKIE" to "pl",
            "RUSSIA" to "ru", "РУССКИЕ ФИЛЬМЫ" to "ru", "ALBANIA" to "sq", "SHQIP" to "sq", "KURDISH" to "ku", "PERSIAN" to "fa", "PAKISTAN" to "ur", "URDU" to "ur",
            "ARABIC MOVIES" to "ar", "EGYPT" to "ar", "HINDI" to "hi", "PUNJABI" to "pa", "TAMIL" to "ta", "TELUGU" to "te", "MALAYALAM" to "ml", "KANNADA" to "kn", "BENGALI" to "bn", "MARATHI" to "mr",
            "Korean Drama" to "ko", "Japanese Anime" to "ja", "FR| LIGUE 1" to "fr", "FR| VOSTFR" to "fr",
        )) assertWithMessage(name).that(LanguageDetector.ofCategory(name)).isEqualTo(language)
    }

    @Test
    fun `categories that don't`() {
        for (name in listOf(
            null, "", "Action", "NEWS", "SPORT", "VIP", "INDIAN", "INDIA", "CANADA", "BELGIUM", "SWITZERLAND", "EX-YU", "AFGHANISTAN", "AR| NEWS", "Multi Audio",
            "English-French Movies", "Dual Audio (Hindi-English)", "FR-NL",
            // Where it is played, not what is spoken
            "Italian Serie A", "English Premier League", "French Open", "German Grand Prix", "Spanish La Liga", "Turkish Super Lig", "Dutch Eredivisie", "QATAR WORLD CUP", "US OPEN",
            // What can be read, not what is spoken
            "Foreign (English Subtitles)", "Netflix - English Subs", "Anime (EN SUB)", "Filmes Legendados Portugal", "ANIME VOSTFR FRANCE",
            // Small words that look like tags
            "Lo mejor de la semana", "Todo es posible", "Cine en casa", "EN VIVO", "EN DIRECT", "A DE B",
        )) assertWithMessage("$name").that(LanguageDetector.ofCategory(name)).isNull()
    }

    @Test
    fun `a script stands for all the languages written in it`() {
        val cyrillic = LanguageDetector.SCRIPT_CYRILLIC
        assertThat(LanguageDetector.isHidden("uk", setOf(cyrillic))).isTrue()

        // One of them switched on: what is only known to be in that script may be in it, so that comes back too.
        val withoutUkrainian = LanguageDetector.switched(setOf(cyrillic, "fr"), "uk", hide = false)
        assertThat(LanguageDetector.isHidden("uk", withoutUkrainian)).isFalse()
        assertThat(LanguageDetector.isHidden(cyrillic, withoutUkrainian)).isFalse()
        for (still in listOf("ru", "bg", "fr")) assertWithMessage(still).that(LanguageDetector.isHidden(still, withoutUkrainian)).isTrue()

        assertThat(LanguageDetector.switched(setOf("fr", "de"), "fr", hide = false)).containsExactly("de")
        assertThat(LanguageDetector.switched(setOf("de"), "fr", hide = true)).containsExactly("de", "fr")
        assertThat(LanguageDetector.switched(setOf(cyrillic, "de"), cyrillic, hide = false)).containsExactly("de")
    }
}
