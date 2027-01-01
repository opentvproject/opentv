/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Downloads an update APK and hands it to the system installer.
 *
 * The download lands in the app's own cache (no storage permission, cleaned up by the OS
 * under pressure) and is handed to `ACTION_INSTALL_PACKAGE` (see [installerIntent]). The system
 * then shows its own install screen; if the user has not yet allowed OpenTV to install unknown
 * apps, Android walks them through that first. We never install silently.
 */
class ApkInstaller(private val http: OkHttpClient) {

    /** Progress as a 0f..1f fraction, or -1f when the total size is unknown. */
    fun interface Progress {
        fun onProgress(fraction: Float)
    }

    /**
     * Downloads [url] and launches the installer. Returns true once the installer intent has
     * been fired; throws on a download failure so the caller can show a retry.
     */
    suspend fun downloadAndInstall(
        context: Context,
        url: String,
        expectedBytes: Long,
        progress: Progress,
    ): Boolean {
        val apk = download(context, url, expectedBytes, progress)
        context.startActivity(installerIntent(context, apk))
        return true
    }

    private suspend fun download(
        context: Context,
        url: String,
        expectedBytes: Long,
        progress: Progress,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        // A fixed name means each download overwrites the last rather than piling up copies.
        val out = File(dir, "opentv-update.apk")

        val request = Request.Builder().url(url).header("User-Agent", "OpenTV").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Download failed: HTTP ${response.code}")
            val bodyStream = response.body?.byteStream() ?: error("Empty download")
            val total = if (expectedBytes > 0) expectedBytes else (response.body?.contentLength() ?: -1L)

            out.outputStream().use { sink ->
                val buffer = ByteArray(64 * 1024)
                var read: Int
                var written = 0L
                while (bodyStream.read(buffer).also { read = it } != -1) {
                    sink.write(buffer, 0, read)
                    written += read
                    progress.onProgress(if (total > 0) (written.toFloat() / total) else -1f)
                }
            }
        }
        // A truncated download must never reach the installer: if the caller told us the
        // size, the file on disk has to match it exactly.
        if (expectedBytes > 0 && out.length() != expectedBytes) {
            error("Download incomplete: expected $expectedBytes bytes, got ${out.length()}")
        }
        out
    }
}

/**
 * What opens the system's installer on [apk].
 *
 * From Android 7 on that takes an address we give out through the [FileProvider], and a raw `file://` one throws
 * `FileUriExposedException`. Up to Android 6 it takes only `file://`, and opens the file by itself (#301). So there the
 * file has to be readable for others, and the folder it is in open to them. All there is in it is this download.
 */
@SuppressLint("SetWorldReadable")
internal fun installerIntent(context: Context, apk: File, sdk: Int = Build.VERSION.SDK_INT): Intent {
    val uri: Uri = if (sdk >= Build.VERSION_CODES.N) {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
    } else {
        apk.parentFile?.setExecutable(true, false)
        apk.setReadable(true, false)
        Uri.fromFile(apk)
    }
    return Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
        putExtra(Intent.EXTRA_RETURN_RESULT, true)
    }
}
