/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.DownloadStatus
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.StalkerApi
import app.opentv.recording.RecordingStorage
import kotlinx.coroutines.delay
import okhttp3.Request

/**
 * Downloads one VOD movie or episode for offline viewing.
 *
 * A VOD stream is an ordinary file over HTTP (unlike a live `.ts`, which serves a rolling window),
 * so this is a single read-to-EOF into a [RecordingStorage] sink — the same storage the recorder
 * writes to, so a download lands on whichever target the user chose (internal / USB / NAS) and plays
 * back through the same player. Runs as a foreground worker so a big film survives the app being
 * killed mid-transfer; progress is written to the row so the Downloads list shows a live bar.
 */
class DownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_ID, -1L)
        if (id < 0) return Result.success()
        val graph = ServiceLocator.get(applicationContext)
        val repo = graph.downloadRepository
        val download = repo.byId(id) ?: return Result.success()

        runCatching { setForeground(foregroundInfo(download.title, 0)) }
        repo.setStatus(id, DownloadStatus.DOWNLOADING)

        var total = 0L
        var sink: RecordingStorage.Sink? = null
        try {
            // This row was mid-transfer when the app was closed or updated: carry on from what is
            // already on the drive instead of fetching those gigabytes a second time.
            val begun = download.status == DownloadStatus.DOWNLOADING
            val resumed = if (begun && download.downloadedBytes > 0) {
                runCatching {
                    RecordingStorage.openSinkToResume(applicationContext, graph.settings, download.filePath) { !isStopped }
                }.onFailure { Log.w(TAG, "Download $id can't reopen its part-saved file, starting over", it) }
                    .getOrNull()
            } else {
                null
            }
            // The address was saved when the download was queued; if the provider's login has been
            // edited since, fetch with the login as it is now rather than the one that was replaced.
            val source = graph.sourceRepository.byId(download.sourceId)
            suspend fun address(): String = when {
                source?.kind == SourceKind.XTREAM -> {
                    val servers = graph.xtreamApi.servers
                    servers.check(source)
                    servers.at(source, DownloadSizes.withCurrentLogin(download.streamUrl, source.url, source.username, source.password))
                }
                source?.kind?.isMediaServer == true ->
                    graph.mediaServers.api(source.kind).downloadUrl(source, download.streamUrl)
                // Good for one connection, so a portal is asked again for each.
                source?.kind == SourceKind.STALKER -> try {
                    graph.catalogRepository.playable(download.streamUrl)
                } catch (e: StalkerApi.StalkerException) {
                    throw e.network?.let { java.io.IOException(e.message, it) } ?: e
                }
                else -> download.streamUrl
            }

            // A portal says what sort of file it is only with the link.
            var link = if (resumed == null && source?.kind == SourceKind.STALKER) address() else null
            val file = when {
                link == null || RecordingStorage.isContent(download.filePath) -> download.filePath
                else -> Downloads.withEndingOf(link, download.filePath)
            }

            // Bytes carried over from an earlier run that the provider has yet to agree to continue.
            var unconfirmed = resumed?.existingBytes ?: 0L
            total = unconfirmed
            if (resumed != null) Log.i(TAG, "Download $id carrying on from $total bytes already saved")
            sink = resumed?.sink
                ?: RecordingStorage.openSink(applicationContext, graph.settings, file, replace = begun) { !isStopped }
            // A USB (SAF) sink only learns its real content:// URI once the document is created, and
            // the name may have been taken — persist it so the finished download plays back and deletes
            // correctly.
            (sink?.resolvedLocator ?: file).let { actual ->
                if (actual != download.filePath) repo.setFilePath(id, actual)
            }

            val buffer = ByteArray(BUFFER_BYTES)
            var contentLength = if (total > 0) download.totalBytes.takeIf { it > 0 } ?: -1L else -1L
            var lastReport = total
            var failures = 0
            var totalAtLastFailure = -1L
            // Providers drop long transfers part-way all the time ("unexpected end of stream"). Rather
            // than bin gigabytes already on the drive, carry on from the byte we reached.
            while (true) {
                try {
                    val spec = app.opentv.player.StreamSpec.parse(link ?: address())
                    link = null
                    val request = Request.Builder()
                        .url(spec.url)
                        .apply { spec.requestHeaders(download.userAgent).forEach { (k, v) -> header(k, v) } }
                        .apply { if (total > 0) header("Range", "bytes=$total-") }
                        .build()
                    var startOver = false
                    var alreadyComplete = false
                    graph.streamingHttpClient.newCall(request).execute().use { response ->
                        if (source?.kind?.isMediaServer == true && (response.code == 400 || response.code == 403)) {
                            throw Unrecoverable("${source.name} doesn't let you download this.")
                        }
                        val range = response.header("Content-Range")
                        // Another server of the same provider may have another file under this number.
                        val whole = DownloadSizes.contentRangeTotal(range)
                        val otherFile = source?.otherUrls != null && contentLength > 0 && whole != null && whole != contentLength
                        if (total > 0 && (otherFile || !DownloadSizes.resumesAt(response.code, range, total))) {
                            when {
                                otherFile -> startOver = true
                                // Nothing left to ask for: the file was whole when the app went away.
                                response.code == 416 && DownloadSizes.contentRangeTotal(range) == total ->
                                    alreadyComplete = true
                                // The provider won't continue a file from an earlier run. Nothing
                                // new has been fetched this run, so starting over loses nothing.
                                unconfirmed > 0 && response.code != 401 && response.code != 403 -> startOver = true
                                else -> throw Unrecoverable("The provider dropped the connection and can't resume a download.")
                            }
                            return@use
                        }
                        if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
                        val body = response.body ?: throw java.io.IOException("Empty response")
                        unconfirmed = 0L
                        if (total > 0 && contentLength <= 0) {
                            contentLength = DownloadSizes.contentRangeTotal(range) ?: -1L
                        }
                        if (total == 0L) {
                            contentLength = body.contentLength()
                            if (contentLength > 0) repo.setProgress(id, 0, contentLength)
                        }
                        val input = body.byteStream()
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            sink!!.write(buffer, 0, read)
                            total += read
                            if (total - lastReport >= REPORT_BYTES) {
                                lastReport = total
                                // Deleted from the Library mid-transfer: stop, rather than fill the drive
                                // with a file nothing points at any more.
                                if (repo.byId(id) == null) throw Unrecoverable("Download removed")
                                repo.setProgress(id, total, maxOf(contentLength, total))
                                val pct = if (contentLength > 0) ((total * 100L) / contentLength).toInt() else 0
                                runCatching { setForeground(foregroundInfo(download.title, pct)) }
                            }
                        }
                    }
                    if (startOver) {
                        Log.w(TAG, "Download $id can't be carried on from $total bytes, starting over")
                        runCatching { sink?.close() }
                        sink = RecordingStorage.openSink(applicationContext, graph.settings, repo.byId(id)?.filePath ?: file, replace = true) { !isStopped }
                        total = 0L
                        unconfirmed = 0L
                        lastReport = 0L
                        contentLength = -1L
                        continue
                    }
                    if (alreadyComplete) Log.i(TAG, "Download $id was already complete at $total bytes")
                    break
                } catch (e: java.io.IOException) {
                    // Nothing saved yet: fail as before, there is nothing to protect.
                    if (total <= 0L) throw e
                    failures = if (total > totalAtLastFailure) 1 else failures + 1
                    totalAtLastFailure = total
                    if (failures > MAX_RESUMES || repo.byId(id) == null) throw e
                    Log.w(TAG, "Download $id interrupted at $total bytes, resuming (try $failures)", e)
                    delay(RESUME_DELAY_MILLIS * failures)
                }
            }
            sink?.flush()
        } catch (t: kotlinx.coroutines.CancellationException) {
            // Stopped by the system (network lost, app updated), not failed: keep what is saved so
            // the next run carries on from it.
            runCatching { sink?.close() }
            throw t
        } catch (t: Throwable) {
            runCatching { sink?.close() }
            // The same, while it was waiting for the NAS.
            if (isStopped) throw kotlinx.coroutines.CancellationException("Stopped", t)
            // Bin the partial file so a failed download doesn't leave junk on the drive.
            val locator = repo.byId(id)?.filePath ?: download.filePath
            runCatching { RecordingStorage.delete(applicationContext, graph.settings, locator) }
            Log.w(TAG, "Download $id failed", t)
            repo.setFailed(id, t.message ?: t.javaClass.simpleName)
            return Result.success()
        }
        runCatching { sink?.close() }
        if (total <= 0L) {
            repo.setFailed(id, "The provider returned an empty file.")
            return Result.success()
        }
        repo.setProgress(id, total, total)
        // Save the poster locally too, so the Library shows artwork even fully offline.
        runCatching {
            val poster = download.posterUrl
            if (!poster.isNullOrBlank()) {
                val dir = java.io.File(applicationContext.filesDir, "download-posters").apply { mkdirs() }
                val out = java.io.File(dir, "$id.jpg")
                graph.httpClient.newCall(Request.Builder().url(poster).build()).execute().use { resp ->
                    if (resp.isSuccessful) out.outputStream().use { fo -> resp.body?.byteStream()?.copyTo(fo) }
                }
                if (out.length() > 0) repo.setPosterPath(id, out.absolutePath)
            }
        }
        repo.setStatus(id, DownloadStatus.COMPLETED)
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(null, 0)

    private fun foregroundInfo(title: String?, pct: Int): ForegroundInfo {
        val ctx = applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = ctx.getSystemService(NotificationManager::class.java)
            if (mgr != null && mgr.getNotificationChannel(CHANNEL_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        ctx.getString(R.string.dl_channel_name),
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply { description = ctx.getString(R.string.dl_channel_desc) },
                )
            }
        }
        val notif = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setContentTitle(ctx.getString(R.string.dl_notification_title))
            .setContentText(title ?: ctx.getString(R.string.dl_notification_title))
            .setSmallIcon(R.drawable.ic_opentv_logo)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, pct.coerceIn(0, 100), pct <= 0)
            .build()
        return if (Build.VERSION.SDK_INT >= 34) {
            ForegroundInfo(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIF_ID, notif)
        }
    }

    /** A failure that asking the provider again can't fix — a plain exception so the resume loop lets it through. */
    private class Unrecoverable(message: String) : Exception(message)

    companion object {
        private const val TAG = "DownloadWorker"
        const val KEY_ID = "downloadId"
        private const val CHANNEL_ID = "downloads"
        private const val NOTIF_ID = 4310
        private const val BUFFER_BYTES = 64 * 1024

        /** Resumes allowed in a row without a single new byte arriving before giving up. */
        private const val MAX_RESUMES = 5
        private const val RESUME_DELAY_MILLIS = 3_000L
        private const val QUEUE_NAME = "opentv-downloads"
        private const val REPORT_BYTES = 2L * 1024 * 1024

        /**
         * Enqueue the transfer for [downloadId] behind any already waiting. One at a time on purpose:
         * a whole season queued at once would otherwise open a connection per episode, and most
         * providers allow one or two. A re-tap can't double up — [Downloads.start] is idempotent.
         */
        fun enqueue(context: Context, downloadId: Long) {
            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(KEY_ID to downloadId))
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                QUEUE_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request,
            )
        }
    }
}
