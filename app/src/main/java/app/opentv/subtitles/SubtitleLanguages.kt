/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import java.util.Locale

/** The languages OpenSubtitles has subtitles in. It has codes of its own for some of them. */
object SubtitleLanguages {

    /** Where their code isn't what the rest of the world uses, or the usual one leaves out which kind is meant. */
    private val TAGS = mapOf(
        "at" to "ast", "ma" to "mni", "me" to "cnr", "sy" to "syr", "tl" to "fil",
        "pt-pt" to "pt-PT", "pt-br" to "pt-BR", "zh-cn" to "zh-Hans", "zh-tw" to "zh-Hant", "ze" to "zh",
    )

    /** For those Android may have no name for. */
    private val NAMES = mapOf("me" to "Montenegrin", "ma" to "Manipuri", "sy" to "Syriac", "ze" to "Chinese (bilingual)")

    val ALL: List<String> = (
        "af sq ar an hy at eu be bn bs br bg my ca zh-cn zh-tw ze hr cs da nl en eo et fi fr gl ka de el he hi hu is id it " +
            "ja kk km ko lv lt lb mk ms ml ma mn me no oc fa pl pt-pt pt-br ro ru sr si sk sl es sw sv sy tl ta te th tr uk ur uz vi"
        ).split(' ')

    /** The language tag everything else goes by. */
    fun tag(code: String): String = TAGS[code] ?: code

    /** What [code] is called in the language of [reader]. */
    fun name(code: String, reader: Locale = Locale.getDefault()): String {
        val locale = Locale.forLanguageTag(tag(code))
        val name = (if (code == "ze") "" else locale.getDisplayName(reader)).takeUnless { it.isBlank() || it.equals(locale.language, ignoreCase = true) }
        return (name ?: NAMES[code] ?: code).replaceFirstChar { it.titlecase(reader) }
    }

    /** Their code for the language of [locale], or English if they have nothing in it. */
    fun codeFor(locale: Locale): String = when (val language = locale.language) {
        "zh" -> when (locale.script) {
            "Hant" -> "zh-tw"
            "Hans" -> "zh-cn"
            else -> if (locale.country in setOf("TW", "HK", "MO")) "zh-tw" else "zh-cn"
        }
        "pt" -> if (locale.country == "BR") "pt-br" else "pt-pt"
        // What Java used to call these, and Android still does.
        "iw" -> "he"
        "in" -> "id"
        "nb", "nn" -> "no"
        "fil" -> "tl"
        else -> if (language in ALL) language else TAGS.entries.firstOrNull { it.value == language }?.key ?: "en"
    }

    /**
     * Whether a track marked [tag] (`eng`, `en-US`, `pt`) is in the language [code] stands for. British
     * and American English are one language here, and so are the two kinds of Portuguese or Chinese:
     * a film that has either isn't a film without subtitles.
     */
    @OptIn(UnstableApi::class)
    fun sameLanguage(tag: String?, code: String): Boolean {
        if (tag.isNullOrBlank()) return false
        val one = Util.normalizeLanguageCode(tag)
        val other = Util.normalizeLanguageCode(tag(code))
        // Media3 writes a few languages as a kind of another one: Croatian is "hbs-hrv".
        val family = one.substringBefore('-')
        return one == other || (family == other.substringBefore('-') && family !in FAMILIES)
    }

    private val FAMILIES = setOf("hbs", "ms")
}
