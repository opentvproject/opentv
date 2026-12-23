/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.LocaleUtils
import app.opentv.ui.settings.OpenTvLanguages
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.Locale
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A language that can be chosen in Settings is also shown. Up to 0.16.0 Indonesian was in a folder
 * that Android doesn't look in, so the app stayed in English.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class LanguageChoiceTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val before = Locale.getDefault()

    @After
    fun tearDown() = Locale.setDefault(before)

    @Test
    fun `every language on offer is shown in its own words`() {
        val english = app.getString(R.string.search_start_hint)
        val stillEnglish = OpenTvLanguages.map { it.first }
            .filter { it != "en" && LocaleUtils.wrap(app, it).getString(R.string.search_start_hint) == english }
        assertThat(stillEnglish).isEmpty()
    }

    @Test
    fun `every translation is on offer`() {
        val translations = File("src/main/res").listFiles { f -> f.name.startsWith("values-") && File(f, "strings.xml").isFile }
        // English is the one without a folder of its own.
        assertThat(OpenTvLanguages).hasSize(translations.orEmpty().size + 1)
    }
}
