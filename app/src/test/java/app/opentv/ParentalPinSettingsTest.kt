/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import app.opentv.core.AppSettings
import app.opentv.core.PinHasher
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The parental PIN as [AppSettings] stores and checks it: new PINs are PBKDF2, a PIN stored
 * by an older version still works once and is upgraded in place, and a stored value that has
 * gone wrong is a "no", never an open door.
 *
 * One scenario per class, and the [AppSettings] singleton is reset before each: Robolectric
 * hands every test a fresh application (and with it a fresh preferences store), while the
 * singleton keeps the store of whichever application created it first — so without the reset,
 * a scenario would read and write a different store from the one it set up, depending on
 * what ran before it. [PlaybackSettingsTest] sidesteps the same trap by only ever reading
 * stored values through the context-taking companion readers; the PIN has none, so the
 * singleton itself is reset instead.
 */
private fun resetAppSettingsSingleton() {
    // The companion's @Volatile instance compiles to a static field on AppSettings itself.
    val instanceField = AppSettings::class.java.getDeclaredField("instance")
    instanceField.isAccessible = true
    instanceField.set(null, null)
}

private fun pinTestContext(): Context = RuntimeEnvironment.getApplication()

private fun pinTestStored(context: Context): SharedPreferences =
    context.getSharedPreferences("opentv_settings", Context.MODE_PRIVATE)

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ParentalPinSetTest {

    private val context: Context get() = pinTestContext()

    @Before
    fun clearPreferences() {
        resetAppSettingsSingleton()
        pinTestStored(context).edit().clear().commit()
    }

    @Test
    fun `a newly set pin is stored as pbkdf2 and verifies`() {
        val settings = AppSettings.get(context)

        settings.setPin("1234")
        ShadowLooper.idleMainLooper()

        assertThat(pinTestStored(context).getString("parental_pin_hash", null))
            .startsWith("pbkdf2-sha256\$")
        assertThat(settings.verifyPin("1234")).isTrue()
        assertThat(settings.verifyPin("4321")).isFalse()
    }
}

/** A PIN stored by the pre-PBKDF2 code: bare SHA-256 hex under the same preference key. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ParentalPinLegacyUpgradeTest {

    private val context: Context get() = pinTestContext()

    @Before
    fun clearPreferences() {
        resetAppSettingsSingleton()
        pinTestStored(context).edit().clear().commit()
    }

    @Test
    fun `a legacy hash verifies once and is upgraded to pbkdf2`() {
        pinTestStored(context).edit()
            .putString("parental_pin_hash", PinHasher.legacyHash("1234")).commit()
        val settings = AppSettings.get(context)

        assertThat(settings.verifyPin("1234")).isTrue()
        ShadowLooper.idleMainLooper()
        assertThat(pinTestStored(context).getString("parental_pin_hash", null))
            .startsWith("pbkdf2-sha256\$")

        // The upgraded value keeps working, and still only for the right PIN.
        assertThat(settings.verifyPin("1234")).isTrue()
        assertThat(settings.verifyPin("9999")).isFalse()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ParentalPinLegacyWrongPinTest {

    private val context: Context get() = pinTestContext()

    @Before
    fun clearPreferences() {
        resetAppSettingsSingleton()
        pinTestStored(context).edit().clear().commit()
    }

    @Test
    fun `a wrong pin against a legacy hash leaves it untouched`() {
        val legacy = PinHasher.legacyHash("1234")
        pinTestStored(context).edit().putString("parental_pin_hash", legacy).commit()

        assertThat(AppSettings.get(context).verifyPin("9999")).isFalse()
        assertThat(pinTestStored(context).getString("parental_pin_hash", null)).isEqualTo(legacy)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ParentalPinCorruptTest {

    private val context: Context get() = pinTestContext()

    @Before
    fun clearPreferences() {
        resetAppSettingsSingleton()
        pinTestStored(context).edit().clear().commit()
    }

    @Test
    fun `corrupted stored data fails closed`() {
        // The corrupt value is written before the settings object is created each time, so
        // the check reads the value this test actually stored rather than an empty store
        // happening to answer "no" as well.
        pinTestStored(context).edit().putString("parental_pin_hash", "not-a-real-hash").commit()
        assertThat(AppSettings.get(context).verifyPin("1234")).isFalse()

        resetAppSettingsSingleton()
        pinTestStored(context).edit()
            .putString("parental_pin_hash", "pbkdf2-sha256\$garbage").commit()
        assertThat(AppSettings.get(context).verifyPin("1234")).isFalse()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ParentalPinMissingTest {

    private val context: Context get() = pinTestContext()

    @Before
    fun clearPreferences() {
        resetAppSettingsSingleton()
        pinTestStored(context).edit().clear().commit()
    }

    @Test
    fun `missing stored data fails closed`() {
        // Nothing stored at all: the parental screen only asks when a PIN is set, so a
        // missing value here means the stored state went wrong, not "no check needed".
        assertThat(AppSettings.get(context).verifyPin("1234")).isFalse()
    }
}
