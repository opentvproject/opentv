/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.update

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission.GROUP_EXECUTE
import java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE
import java.nio.file.attribute.PosixFilePermission.OTHERS_READ
import java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE
import java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE
import java.nio.file.attribute.PosixFilePermission.OWNER_READ
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The installer of Android 6 knows other addresses than those after it (#301). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ApkInstallerTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** As Android leaves them: open to nobody else. */
    private val apk = File(app.cacheDir, "updates/opentv-update.apk").apply {
        parentFile!!.mkdirs()
        writeBytes(byteArrayOf(1))
        Files.setPosixFilePermissions(parentFile!!.toPath(), setOf(OWNER_READ, OWNER_WRITE, OWNER_EXECUTE))
        Files.setPosixFilePermissions(toPath(), setOf(OWNER_READ, OWNER_WRITE))
    }

    @Test
    fun `Android 6 gets the file itself, and can read it`() {
        val intent = installerIntent(app, apk, sdk = 23)
        assertThat(intent.action).isEqualTo(Intent.ACTION_INSTALL_PACKAGE)
        assertThat(intent.type).isEqualTo("application/vnd.android.package-archive")
        assertThat(intent.data!!.scheme).isEqualTo("file")
        assertThat(intent.data!!.path).isEqualTo(apk.path)
        val file = Files.getPosixFilePermissions(apk.toPath())
        assertThat(file).contains(OTHERS_READ)
        assertThat(file).doesNotContain(OTHERS_WRITE)
        val folder = Files.getPosixFilePermissions(apk.parentFile!!.toPath())
        assertThat(folder).containsAtLeast(GROUP_EXECUTE, OTHERS_EXECUTE)
        // It can be gone through, but not looked into or written to.
        assertThat(folder).containsNoneOf(OTHERS_READ, OTHERS_WRITE)
    }

    @Test
    fun `later versions get an address that is ours to give, and the file stays closed`() {
        val intent = installerIntent(app, apk, sdk = 24)
        assertThat(intent.data!!.scheme).isEqualTo("content")
        assertThat(intent.data!!.authority).isEqualTo("${app.packageName}.fileprovider")
        assertThat(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        assertThat(Files.getPosixFilePermissions(apk.toPath())).doesNotContain(OTHERS_READ)
    }
}
