/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.app.Application
import android.content.Context
import app.opentv.BuildConfig
import app.opentv.core.ServiceLocator
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.TruthJUnit.assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** There is no Trakt in a copy of the app built without an id for it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TraktConfigTest {
    private val settings = mutableMapOf<String, String>()

    @Test
    fun `without an id there is nothing, whatever else is set`() {
        settings["debug_trakt_base"] = "http://10.0.0.2:8099"
        assertThat(TraktConfig.of("", settings::get)).isNull()
        assertThat(TraktConfig.of("  ", null)).isNull()
        settings["debug_trakt_client_id"] = " "
        assertThat(TraktConfig.of("", settings::get)).isNull()
    }

    @Test
    fun `with one it is the real Trakt`() {
        val real = TraktConfig("abc", "https://api.trakt.tv", "https://auth.trakt.tv")
        assertThat(TraktConfig.of("abc", null)).isEqualTo(real)
        assertThat(TraktConfig.of("abc", settings::get)).isEqualTo(real)
    }

    @Test
    fun `a debug build can be pointed elsewhere`() {
        settings["debug_trakt_client_id"] = "test"
        assertThat(TraktConfig.of("", settings::get)).isEqualTo(TraktConfig("test"))
        settings["debug_trakt_base"] = "http://10.0.0.2:8099/"
        val pretend = "http://10.0.0.2:8099"
        assertThat(TraktConfig.of("abc", settings::get)).isEqualTo(TraktConfig("test", pretend, pretend))
    }

    @Test
    fun `the app has one only with an id`() {
        assume().that(BuildConfig.TRAKT_CLIENT_ID).isEmpty()
        val app = RuntimeEnvironment.getApplication()
        assertThat(ServiceLocator.Graph(app).trakt).isNull()
        app.getSharedPreferences("opentv_settings", Context.MODE_PRIVATE).edit().putString("debug_trakt_client_id", "test").commit()
        assertThat(ServiceLocator.Graph(app).trakt != null).isEqualTo(BuildConfig.DEBUG)
    }
}
