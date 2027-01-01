/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.work

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.opentv.core.ServiceLocator
import app.opentv.core.StartOfApp
import app.opentv.data.repo.CatalogRepository
import app.opentv.diagnostics.CrashNotes
import java.util.concurrent.TimeUnit

/**
 * Background refresh of the catalogue and the guide.
 *
 * Runs on WorkManager rather than a foreground timer so it survives the app being killed,
 * which on a TV box happens constantly. Failures return [Result.retry] with WorkManager's
 * exponential backoff — the app never hammers a provider that is already struggling.
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    // A partial failure is still a retry — but the user keeps everything already on disk.
    override suspend fun doWork(): Result {
        // Android may well have started the app for this alone.
        StartOfApp.isOver()
        return when {
            hadBetterWait(ServiceLocator.get(applicationContext), runAttemptCount, inputData) -> Result.retry()
            noted { refreshAll(applicationContext) } -> Result.success()
            else -> Result.retry()
        }
    }

    /** It is the most that the app does at once, so if the app ends unexpectedly it should be known. */
    private inline fun noted(refresh: () -> Boolean): Boolean {
        CrashNotes.refreshing = true
        CrashNotes.leaveWord(applicationContext)
        try {
            return refresh()
        } finally {
            CrashNotes.refreshing = false
            CrashNotes.leaveWord(applicationContext)
        }
    }

    companion object {
        private const val TAG = "SyncWorker"
        private const val WORK_NAME = "opentv-periodic-sync"
        private const val ONE_SHOT_WORK_NAME = "opentv-manual-sync"

        /** Somebody has asked for it, and is waiting. */
        internal const val KEY_BY_HAND = "by-hand"

        /**
         * Whether to try again later, see [QuietTime]. Every wait is twice as long as the one before. After
         * four of them nearly four hours have gone by.
         */
        internal suspend fun hadBetterWait(
            graph: ServiceLocator.Graph,
            attempts: Int,
            input: Data,
            recent: RecentInput = QuietTime.input,
        ): Boolean {
            if (input.getBoolean(KEY_BY_HAND, false)) return false
            if (graph.settings.liteMode.value) return attempts < 4 && QuietTime.isBusy(graph)
            recent.await(graph)
            return false
        }

        /**
         * Refreshes everything there is. False when it is worth another go before the next one is due:
         * a provider or a guide couldn't be had.
         *
         * The user's own server or tuner doesn't count for that. It is out of reach whenever a phone is
         * away from home, and every new go downloads everything else again as well.
         */
        internal suspend fun refreshAll(context: Context, now: Long = System.currentTimeMillis()): Boolean {
            val graph = ServiceLocator.get(context)
            val sources = graph.sourceRepository.enabled()
            if (sources.isEmpty()) return true

            var anyFailed = false

            for (source in sources) {
                when (val result = graph.catalogRepository.sync(source, now)) {
                    is CatalogRepository.SyncResult.Success ->
                        Log.i(TAG, "Catalogue for ${source.name}: ${result.channelCount} channels")
                    is CatalogRepository.SyncResult.Failed -> {
                        if (!source.kind.isOwn) anyFailed = true
                        Log.w(TAG, "Catalogue for ${source.name} failed: ${result.reason}")
                    }
                }

            }

            // Live TV hides from a received sync bundle wait here for categories to exist; apply them now.
            graph.catalogRepository.applyPendingLiveHides()

            // Guides sync as one pass across every enabled feed — provider guides, built-in
            // free sources and user URLs merge into a single guide, then the matcher runs.
            // The guide is part of Live TV: with that section switched off it isn't downloaded.
            if (graph.settings.liveEnabled.value) {
                val summary = graph.guideUpdates.updateAll(now)
                if (summary.feedsFailed > summary.ownFeedsFailed) anyFailed = true
                Log.i(
                    TAG,
                    "Guide: ${summary.programmesWritten} programmes from ${summary.feedsSucceeded} " +
                        "feed(s), ${summary.channelsMatched}/${summary.channelsTotal} channels matched",
                )
            }

            // A restored backup's channel choices wait for their provider's channels; apply what can be.
            runCatching { app.opentv.backup.BackupManager.from(context).applyPending(now) }
                .onFailure { Log.w(TAG, "Applying restored choices failed: ${it.message}") }

            // Book any newly-revealed series-link airings from this fresh guide.
            runCatching { graph.recordingEngine.rescanSeriesRules() }

            return !anyFailed
        }

        /**
         * Kick a single catalogue + guide refresh now, off the UI. Runs the same [doWork] as the
         * periodic job — so it honours the content-type toggles — but as one-time work, which means
         * it survives the user navigating away from the screen that triggered it (unlike a refresh
         * tied to a screen's ViewModel scope). REPLACE so repeated taps coalesce into one run.
         */
        fun refreshNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInputData(workDataOf(KEY_BY_HAND to true))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_SHOT_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        /**
         * Keeps the periodic refresh running at the viewer's chosen interval. [intervalChanged]
         * is true only when that interval has just been changed: the existing schedule is then
         * replaced, where an ordinary launch keeps it (and its place in the queue) as it is.
         */
        fun schedule(context: Context, intervalChanged: Boolean = false) {
            val hours = app.opentv.core.AppSettings.get(context).epgRefreshHours.value.toLong()
            val request = PeriodicWorkRequestBuilder<SyncWorker>(hours, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .setBackoffCriteria(
                    androidx.work.BackoffPolicy.EXPONENTIAL,
                    15,
                    TimeUnit.MINUTES,
                )
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                if (intervalChanged) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
