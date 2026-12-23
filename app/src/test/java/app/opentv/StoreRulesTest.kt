/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.content.pm.FeatureInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What Google Play goes by when it decides which devices may have the app. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class StoreRulesTest {

    @Test
    fun `no device is left out for something that the app can do without`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val app = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_CONFIGURATIONS or PackageManager.GET_PERMISSIONS)
        val features = app.reqFeatures.orEmpty().filter { it.name != null }.associate { it.name to (it.flags and FeatureInfo.FLAG_REQUIRED != 0) }
        // Unless the manifest says otherwise, asking for one of these permissions means that the device has to have the thing.
        val implied = app.requestedPermissions.orEmpty().mapNotNull { asked ->
            when (asked.substringAfterLast('.')) {
                "ACCESS_WIFI_STATE", "CHANGE_WIFI_STATE", "CHANGE_WIFI_MULTICAST_STATE" -> PackageManager.FEATURE_WIFI
                "BLUETOOTH", "BLUETOOTH_ADMIN", "BLUETOOTH_CONNECT", "BLUETOOTH_SCAN" -> PackageManager.FEATURE_BLUETOOTH
                "RECORD_AUDIO" -> PackageManager.FEATURE_MICROPHONE
                "CAMERA" -> PackageManager.FEATURE_CAMERA
                "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION" -> PackageManager.FEATURE_LOCATION
                else -> null
            }
        }
        // This one is asked of every device unless the manifest says otherwise.
        for (feature in implied.toSet() + PackageManager.FEATURE_TOUCHSCREEN + PackageManager.FEATURE_LEANBACK) {
            assertWithMessage(feature).that(features[feature]).isEqualTo(false)
        }
    }

    @Test
    fun `the sound decoder can be loaded on phones with memory pages of 16 KB`() {
        val folder = File("../ffmpeg-audio/jniLibs")
        for (kind in listOf("arm64-v8a", "x86_64")) {
            val parts = loadedParts(File(folder, "$kind/libffmpegJNI.so").readBytes())
            assertWithMessage(kind).that(parts).isNotEmpty()
            for (alignment in parts) assertWithMessage(kind).that(alignment % (16 * 1024)).isEqualTo(0L)
        }
        assertThat(folder.list()!!.toSet()).isEqualTo(setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
    }

    /** What each part of a 64-bit library that goes into memory is aligned to. */
    private fun loadedParts(library: ByteArray): List<Long> {
        val b = ByteBuffer.wrap(library).order(ByteOrder.LITTLE_ENDIAN)
        assertThat(b.getInt(0)).isEqualTo(0x464C457F)
        val table = b.getLong(32).toInt()
        val size = b.getShort(54).toInt()
        return (0 until b.getShort(56)).map { table + it * size }.filter { b.getInt(it) == 1 }.map { b.getLong(it + 48) }
    }
}
