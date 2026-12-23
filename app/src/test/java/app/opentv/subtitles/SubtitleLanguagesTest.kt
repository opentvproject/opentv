/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SubtitleLanguagesTest {

    @Test fun `every language has a name of its own`() {
        val names = SubtitleLanguages.ALL.map { SubtitleLanguages.name(it, Locale.ENGLISH) }
        assertThat(names).containsNoDuplicates()
        for ((code, name) in SubtitleLanguages.ALL.zip(names)) {
            assertWithMessage(code).that(name.length).isAtLeast(3)
            assertWithMessage(code).that(name.first().isUpperCase()).isTrue()
        }
        assertThat(SubtitleLanguages.name("at", Locale.ENGLISH)).isEqualTo("Asturian")
        assertThat(SubtitleLanguages.name("ma", Locale.ENGLISH)).isEqualTo("Manipuri")
        assertThat(SubtitleLanguages.name("me", Locale.ENGLISH)).isEqualTo("Montenegrin")
        assertThat(SubtitleLanguages.name("pt-br", Locale.ENGLISH)).isEqualTo("Portuguese (Brazil)")
        assertThat(SubtitleLanguages.name("de", Locale.GERMAN)).isEqualTo("Deutsch")
    }

    @Test fun `the language the app is in`() {
        val expected = mapOf(
            "en-GB" to "en", "de-AT" to "de", "nb-NO" to "no", "nn" to "no", "no" to "no",
            "pt" to "pt-pt", "pt-PT" to "pt-pt", "pt-BR" to "pt-br", "pt-AO" to "pt-pt",
            "zh-CN" to "zh-cn", "zh-TW" to "zh-tw", "zh-HK" to "zh-tw", "zh-Hant-SG" to "zh-tw", "zh-Hans-HK" to "zh-cn",
            "he" to "he", "id" to "id", "fil" to "tl", "sr-Latn" to "sr", "ast" to "at",
            // Their "ma" is another language, and they have nothing in these.
            "cy" to "en", "mi" to "en", "" to "en",
        )
        for ((tag, code) in expected) {
            assertWithMessage(tag).that(SubtitleLanguages.codeFor(Locale.forLanguageTag(tag))).isEqualTo(code)
        }
        // What Java used to call Hebrew and Indonesian.
        assertThat(SubtitleLanguages.codeFor(Locale("iw"))).isEqualTo("he")
        assertThat(SubtitleLanguages.codeFor(Locale("in"))).isEqualTo("id")
    }

    @Test fun `every language OpenTV is in can be looked for`() {
        for (code in listOf("de", "es", "fr", "it", "nl", "pl", "pt", "ru", "tr", "uk", "ar", "he", "hi", "id", "ja", "ko", "sv", "da", "fi", "nb", "cs", "el", "hu", "ro", "bg", "hr", "sk", "sr", "th", "vi")) {
            assertWithMessage(code).that(SubtitleLanguages.codeFor(Locale.forLanguageTag(code))).isNotEqualTo("en")
        }
    }

    @Test fun `a film's own track in the same language`() {
        for ((tag, code) in listOf("eng" to "en", "en-US" to "en", "ger" to "de", "deu" to "de", "de_DE" to "de", "por" to "pt-br", "zh-Hant" to "zh-cn", "nob" to "no", "nor" to "no", "hrv" to "hr", "hr" to "hr", "srp" to "sr", "heb" to "he", "ind" to "id", "may" to "ms", "fil" to "tl")) {
            assertWithMessage("$tag/$code").that(SubtitleLanguages.sameLanguage(tag, code)).isTrue()
        }
        for ((tag, code) in listOf("eng" to "de", null to "en", "" to "en", "und" to "en", "hrv" to "sr", "ind" to "ms", "spa" to "gl", "mar" to "ma", "mac" to "ma")) {
            assertWithMessage("$tag/$code").that(SubtitleLanguages.sameLanguage(tag, code)).isFalse()
        }
    }
}
