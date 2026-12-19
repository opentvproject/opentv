/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import app.opentv.backup.BackupFallback
import app.opentv.backup.BackupFallback.Location
import app.opentv.backup.BackupStorage
import app.opentv.core.anyRealActivityHandler
import app.opentv.core.isRealActivityHandler
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment

/** Backing up on TV boxes with no system file picker (#120). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BackupFallbackTest {

    @Test
    fun `the TV framework stub that says no app can handle it is not a picker`() {
        assertThat(isRealActivityHandler("com.android.tv.frameworkpackagestubs", "com.android.tv.frameworkpackagestubs.Stubs\$DocumentsStub")).isFalse()
        assertThat(isRealActivityHandler("com.example.packagestubs", "x.Y")).isFalse()
        assertThat(isRealActivityHandler("com.vendor.tv", "com.vendor.tv.StubActivity")).isFalse()
        assertThat(isRealActivityHandler("com.vendor.tv", "com.vendor.tv.UnsupportedActionActivity")).isFalse()
        assertThat(isRealActivityHandler(null, null)).isFalse()
    }

    @Test
    fun `the system document pickers are pickers`() {
        assertThat(isRealActivityHandler("com.android.documentsui", "com.android.documentsui.picker.PickActivity")).isTrue()
        assertThat(isRealActivityHandler("com.google.android.documentsui", "com.android.documentsui.picker.PickActivity")).isTrue()
    }

    private fun resolved(pkg: String, cls: String) = ResolveInfo().apply {
        activityInfo = ActivityInfo().apply { packageName = pkg; name = cls }
    }

    @Test
    fun `a TV whose only document handler is the Google TV stub has no picker`() {
        val stub = resolved("com.google.android.tv.frameworkpackagestubs", "com.google.android.tv.frameworkpackagestubs.Stubs\$DocumentsStub")
        assertThat(anyRealActivityHandler(listOf(stub))).isFalse()
        assertThat(anyRealActivityHandler(emptyList())).isFalse()
        val real = resolved("com.google.android.documentsui", "com.android.documentsui.picker.PickActivity")
        assertThat(anyRealActivityHandler(listOf(stub, real))).isTrue()
    }

    @Test
    fun `Android 10 and later save to Download, older versions to OpenTV's own folder`() {
        assertThat(BackupFallback.locationFor(36, appFolderAvailable = true)).isEqualTo(Location.DOWNLOADS)
        assertThat(BackupFallback.locationFor(29, appFolderAvailable = false)).isEqualTo(Location.DOWNLOADS)
        assertThat(BackupFallback.locationFor(28, appFolderAvailable = true)).isEqualTo(Location.APP_FOLDER)
        assertThat(BackupFallback.locationFor(26, appFolderAvailable = true)).isEqualTo(Location.APP_FOLDER)
        assertThat(BackupFallback.locationFor(23, appFolderAvailable = true)).isEqualTo(Location.APP_FOLDER)
        assertThat(BackupFallback.locationFor(26, appFolderAvailable = false)).isEqualTo(Location.PRIVATE)
    }

    @Test
    fun `backup file names carry the date, whatever the device language`() {
        val previous = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        try {
            val millis = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(2026, Calendar.DECEMBER, 19, 15, 30) }.timeInMillis
            assertThat(BackupFallback.fileName(millis)).isEqualTo("opentv-backup-2026-12-19.json")
        } finally {
            TimeZone.setDefault(previous)
        }
    }

    @Test
    fun `a second backup on the same day gets a number instead of replacing the first`() {
        val name = "opentv-backup-2026-12-19.json"
        assertThat(BackupFallback.uniqueName(name, emptySet())).isEqualTo(name)
        assertThat(BackupFallback.uniqueName(name, setOf(name))).isEqualTo("opentv-backup-2026-12-19-2.json")
        assertThat(BackupFallback.uniqueName(name, setOf("OPENTV-BACKUP-2026-12-19.JSON", "opentv-backup-2026-12-19-2.json")))
            .isEqualTo("opentv-backup-2026-12-19-3.json")
    }

    @Test
    fun `restore lists OpenTV backups and nothing else`() {
        assertThat(BackupFallback.isBackupName("opentv-backup-2026-12-19.json")).isTrue()
        assertThat(BackupFallback.isBackupName("opentv-backup-2026-12-19 (1).json")).isTrue()
        assertThat(BackupFallback.isBackupName("OpenTV-Backup-2026-12-19-2.JSON")).isTrue()
        assertThat(BackupFallback.isBackupName("opentv-backup-2026-12-19.json.partial")).isFalse()
        assertThat(BackupFallback.isBackupName("holiday.json")).isFalse()
        assertThat(BackupFallback.isBackupName("opentv-backup.txt")).isFalse()
    }

    @Test
    fun `on Android 8 a save lands in OpenTV's own folder and restore finds it`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED)
        context.getExternalFilesDir("Backups")?.let { ShadowEnvironment.setExternalStorageState(it, Environment.MEDIA_MOUNTED) }
        val storage = BackupStorage(context, sdkInt = 26)
        val bytes = """{"format":"opentv-backup"}""".toByteArray()

        val first = storage.save("opentv-backup-2026-12-19.json", bytes)
        val second = storage.save("opentv-backup-2026-12-19.json", bytes)

        assertThat(first.location).isEqualTo(Location.APP_FOLDER)
        assertThat(first.where).isEqualTo(File(context.getExternalFilesDir("Backups"), "opentv-backup-2026-12-19.json").absolutePath)
        assertThat(second.name).isEqualTo("opentv-backup-2026-12-19-2.json")
        assertThat(File(first.where).readBytes()).isEqualTo(bytes)

        val found = storage.list()
        assertThat(found.map { it.name }).containsExactly("opentv-backup-2026-12-19.json", "opentv-backup-2026-12-19-2.json")
        assertThat(context.contentResolver.openInputStream(found.first().uri)!!.use { it.readBytes() }).isEqualTo(bytes)

        assertThat(storage.delete(found.first())).isTrue()
        assertThat(storage.list()).hasSize(1)
    }
}
