/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import app.opentv.core.LocaleUtils
import app.opentv.core.ServiceLocator
import app.opentv.core.StartOfApp
import app.opentv.data.repo.CatalogRepository
import app.opentv.data.repo.CategoryLocks
import app.opentv.data.work.QuietTime
import app.opentv.data.work.SyncWorker
import app.opentv.diagnostics.CrashNotes
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ConnectivityChecker
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.serviceLoaderEnabled
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath

class OpenTvApp : Application(), SingletonImageLoader.Factory {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * The app-wide Coil loader, tuned for a poster-and-logo heavy UI on a low-end TV box. The
     * default loader keeps a small memory cache and no disk cache, so scrolling back through a
     * shelf — or reopening Movies — re-downloads and re-decodes every image. Here:
     *  - a generous memory cache and a 256 MB disk cache mean art you've already seen paints from
     *    cache, instantly, instead of hitting the network;
     *  - no crossfade — an immediate swap reads as snappier on a d-pad grid than a fade, and skips
     *    a frame of blending per image;
     *  - RGB_565 for opaque art (posters/backdrops) halves the memory per bitmap, so more fits in
     *    cache; Coil keeps ARGB_8888 for anything with transparency, so channel logos are untouched;
     *  - always worth a try: a box can have a working network that Android calls offline.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(this)
            .serviceLoaderEnabled(false)
            .components {
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = { ServiceLocator.get(this@OpenTvApp).imageHttpClient },
                        connectivityChecker = { ConnectivityChecker.ONLINE },
                    ),
                )
            }
            .memoryCache {
                MemoryCache.Builder()
                    // In Lite mode, the picture that plays has more use for the memory.
                    .maxSizePercent(this, if (ServiceLocator.get(this@OpenTvApp).settings.liteMode.value) 0.10 else 0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("pictures").toOkioPath())
                    .maxSizeBytes(256L * 1024 * 1024)
                    .build()
            }
            .crossfade(false)
            .allowRgb565(true)
            .build()

    // So notifications and any app-context resources use the chosen language too, not just the UI.
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleUtils.wrap(base))
    }

    /** Runs [block] now, if there is a network, and whenever this device joins another one. */
    private fun whenNetworkChanges(block: suspend () -> Unit) {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var pending: Job? = null

            override fun onAvailable(network: Network) {
                // Wi-Fi and the mobile network can come up together. Once is enough.
                pending?.cancel()
                pending = appScope.launch {
                    delay(1_000)
                    runCatching { block() }
                }
            }
        }
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        // Android allows an app only so many of these, and answers one too many with an exception.
        runCatching { manager.registerNetworkCallback(request, callback) }
    }

    override fun onCreate() {
        super.onCreate()
        StartOfApp.at = SystemClock.elapsedRealtime()
        // Before anything else, so that nothing goes wrong unseen.
        CrashNotes.of(this).watch(this)
        val graph = ServiceLocator.get(this)
        SyncWorker.schedule(this)
        runCatching { app.opentv.data.work.OptimiseWorker.syncNightly(this) }

        // Pictures saved by Coil 2 (up to 0.15.8). Coil 3 can't read them, so they are only taking up space.
        appScope.launch(Dispatchers.IO) { runCatching { cacheDir.resolve("image_cache").deleteRecursively() } }

        // Live TV categories hidden from Settings → Categories used to live in their own list. Move them
        // into the one switched-off set the rail, the channel managers and the sync share. Runs once: the
        // old list is cleared after the move, so later launches find nothing to do.
        appScope.launch {
            runCatching {
                app.opentv.data.repo.migrateLiveHiddenCategories(graph.settings, graph.catalogRepository.liveCategories())
            }
        }

        appScope.launch { runCatching { graph.catalogRepository.removeDoubledFavourites() } }

        // When the normaliser has moved on since the catalogue was last processed, re-clean
        // the stored channels and re-run the guide matcher — locally, no re-download. This
        // is why a name-cleanup fix shows up on the next launch rather than the next 6-hour
        // sync, and it costs nothing when the version has not changed.
        // Cold-start reconciliation: a recording still marked "in progress" that no capture owns is
        // an orphan from a killed capture, and while it stays that way the guide keeps its preview
        // off and asks to "stop recording" before every live channel. Close it here, on every
        // process start — NOT when the Recordings screen opens. A capture that a due alarm starts
        // in this same process is claimed by the service first, so it is never mistaken for one.
        appScope.launch { runCatching { graph.recordingEngine.reconcileOrphans() } }
        appScope.launch { runCatching { graph.mediaServers.closeLeftOpen() } }
        whenNetworkChanges { graph.mediaServers.networkChanged() }

        // Re-arm scheduled recordings on every launch, for the same reason as the reminders below:
        // a force-stop or app update drops their exact alarms and only a reboot is covered by the
        // boot receiver. Re-setting the same alarm is idempotent, so this quietly keeps bookings alive.
        appScope.launch { runCatching { graph.recordingEngine.rearmScheduled() } }

        // Re-arm programme reminders on every launch. Alarms are lost on a force-stop or app
        // update (not just a reboot, which the boot receiver already covers), and re-setting an
        // exact alarm for the same reminder is idempotent — so this quietly keeps bells alive.
        appScope.launch {
            runCatching {
                val now = System.currentTimeMillis()
                graph.reminderRepository.deleteEndedBefore(now)
                app.opentv.reminders.Reminders.rearmAll(this@OpenTvApp, now)
            }
        }

        // Free, server-less "cloud" sync through the user's own NAS, if they've opted in. Writes
        // this device's bundle to the shared folder and merges in every other device's — favourites,
        // watch history and NAS recordings. Fire-and-forget and fully guarded: a blank or unreachable
        // NAS returns a result rather than throwing, so a bad launch never costs the user anything.
        if (graph.settings.nasAutoSync.value) {
            appScope.launch { runCatching { app.opentv.sync.NasSync(graph).sync() } }
        }

        appScope.launch {
            val prefs = getSharedPreferences("opentv", MODE_PRIVATE)
            val seen = prefs.getInt("normalizer_version", 0)
            if (seen < CatalogRepository.NORMALIZER_VERSION) {
                StartOfApp.isOver()
                graph.catalogRepository.renormalizeAll()
                // Up to 0.15.8, which had 4.
                if (seen < 5) CategoryLocks.nameTheNumbered(graph.settings, graph.catalogRepository.everyLiveCategory())
                prefs.edit().putInt("normalizer_version", CatalogRepository.NORMALIZER_VERSION).apply()
            }
            graph.catalogRepository.lockEveryCopy()
            // A channel that opens with the app gets a head start over a large guide. A new viewer's
            // first guide, and an update asked for by hand, start at once.
            if (graph.settings.resumeLastChannel.value && graph.settings.lastChannelId > 0) delay(30_000)
            StartOfApp.isOver()
            // Runs on every launch. It is cheap when nothing is stale (feeds within their
            // refresh window are skipped), but it is what makes the free regional guide turn
            // itself on and download the first time — without waiting for the user to find
            // the refresh button. ensureFeeds + auto-enable-by-region + matcher all live here.
            // Not with Live TV switched off in Settings → Content: the guide is part of it.
            if (graph.settings.liveEnabled.value) {
                QuietTime.await(graph)
                graph.guideUpdates.updateAll(System.currentTimeMillis())
            }
        }
    }
}
