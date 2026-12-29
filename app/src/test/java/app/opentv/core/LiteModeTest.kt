/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings.AppMode
import app.opentv.multiview.MultiviewCapability
import app.opentv.trakt.forgetOtherTests
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Which devices go into Lite mode by themselves, and what it does to the guide and to Multiview. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class LiteModeTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val stored = app.getSharedPreferences("opentv_settings", Context.MODE_PRIVATE)

    @Before
    fun setUp() = forgetOtherTests()

    @After
    fun tearDown() = forgetOtherTests()

    private fun device(mb: Long, isLowRam: Boolean = false, mode: AppMode = AppMode.TV, updated: Boolean = true) {
        shadowOf(app.getSystemService(ActivityManager::class.java)).run {
            setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = mb * 1024 * 1024 })
            setIsLowRamDevice(isLowRam)
        }
        stored.edit().putString("app_mode", mode.name).commit()
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).run {
            firstInstallTime = 1_000
            lastUpdateTime = if (updated) 2_000 else 1_000
        }
    }

    /** As the next start of the app finds them. */
    private fun settings(): AppSettings {
        forgetOtherTests()
        return AppSettings.get(app)
    }

    @Test
    fun `a television with little memory is in Lite mode from the start, and says so once`() {
        device(mb = 980)
        val first = settings()
        assertThat(first.liteMode.value).isTrue()
        assertThat(first.guideVideo.value).isFalse()
        assertThat(first.liteModeUntold).isTrue()

        first.liteModeUntold = false
        val second = settings()
        assertThat(second.liteMode.value).isTrue()
        assertThat(second.liteModeUntold).isFalse()
    }

    @Test
    fun `what Android calls a small device is one, whatever it says about its memory`() {
        device(mb = 2_900, isLowRam = true)
        assertThat(settings().liteMode.value).isTrue()
    }

    @Test
    fun `one with 2 GB is not, nor one that doesn't say, and that stays as it is`() {
        for (mb in listOf(1_900L, 0L)) {
            stored.edit().clear().commit()
            device(mb)
            val settings = settings()
            assertThat(settings.liteMode.value).isFalse()
            assertThat(settings.guideVideo.value).isTrue()
            assertThat(settings.liteModeUntold).isFalse()
        }
        // Decided at the first start. It isn't to change behind the viewer's back.
        device(mb = 980)
        assertThat(settings().liteMode.value).isFalse()
    }

    @Test
    fun `whoever is new to the app, or never had the moving picture, has nothing to be told`() {
        device(mb = 980, updated = false)
        assertThat(settings().run { liteMode.value to liteModeUntold }).isEqualTo(true to false)

        stored.edit().clear().commit()
        device(mb = 980, mode = AppMode.PHONE)
        assertThat(settings().run { liteMode.value to liteModeUntold }).isEqualTo(true to false)

        stored.edit().clear().putBoolean("guide_preview_video", false).commit()
        device(mb = 980)
        assertThat(settings().run { liteMode.value to liteModeUntold }).isEqualTo(true to false)
    }

    @Test
    fun `whoever has asked for the moving picture keeps it`() {
        stored.edit().putBoolean("guide_preview_video", true).commit()
        device(mb = 980)
        val settings = settings()
        assertThat(settings.liteMode.value).isFalse()
        assertThat(settings.guideVideo.value).isTrue()
    }

    @Test
    fun `the switch takes effect at once and leaves the other choice alone`() {
        device(mb = 3_800)
        val settings = settings()
        assertThat(settings.guideVideo.value).isTrue()
        settings.setLiteMode(true)
        assertThat(settings.guideVideo.value).isFalse()
        assertThat(settings.guidePreviewVideo.value).isTrue()

        // Neither changing sides nor asking for the picture gets around it.
        settings.setAppMode(AppMode.PHONE)
        settings.setAppMode(AppMode.TV)
        settings.setGuidePreviewVideo(true)
        assertThat(settings.guideVideo.value).isFalse()

        settings.setLiteMode(false)
        assertThat(settings.guideVideo.value).isTrue()
        settings.setGuidePreviewVideo(false)
        assertThat(settings.guideVideo.value).isFalse()
        assertThat(settings().liteMode.value).isFalse()
    }

    @Test
    fun `it belongs to the device, so it goes into no backup`() {
        assertThat(AppSettings.DEVICE_ONLY_KEYS).containsAtLeast("lite_mode", "lite_mode_untold")
    }

    @Test
    fun `Multiview stops at two`() {
        device(mb = 7_600)
        val strong = MultiviewCapability.probe(app)
        assertThat(strong.isLite).isFalse()
        assertThat(MultiviewCapability.maxTiles(strong.copy(maxVideoDecoders = null))).isEqualTo(4)
        AppSettings.get(app).setLiteMode(true)
        assertThat(MultiviewCapability.maxTiles(MultiviewCapability.probe(app).copy(maxVideoDecoders = null))).isEqualTo(2)
    }

    @Test
    fun `where little memory ends`() {
        assertThat(DeviceMemory.isShort(isLowRam = false, totalMb = 1_599)).isTrue()
        assertThat(DeviceMemory.isShort(isLowRam = false, totalMb = 1_600)).isFalse()
        assertThat(DeviceMemory.isShort(isLowRam = false, totalMb = 0)).isFalse()
        assertThat(DeviceMemory.isShort(isLowRam = true, totalMb = 0)).isTrue()
    }
}
