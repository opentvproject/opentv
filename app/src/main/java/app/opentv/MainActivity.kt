/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.PictureInPictureParams
import kotlinx.coroutines.launch
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.core.isTelevisionDevice
import app.opentv.data.parser.displayTitle
import app.opentv.ui.MainScreen
import app.opentv.ui.ProfilesViewModel
import app.opentv.ui.SourcesViewModel
import app.opentv.ui.channels.ChannelManagerScreen
import app.opentv.ui.channels.SearchScreen
import app.opentv.ui.VodViewModel
import app.opentv.ui.onboarding.AddSourceScreen
import app.opentv.ui.player.PlayerScreen
import app.opentv.ui.settings.AboutScreen
import app.opentv.ui.settings.AppSettingsScreen
import app.opentv.ui.settings.CategorySettingsScreen
import app.opentv.ui.settings.PrefixFilterScreen
import app.opentv.ui.settings.DiagnosticsScreen
import app.opentv.ui.settings.EpgSettingsScreen
import app.opentv.ui.settings.ParentalControlsScreen
import app.opentv.ui.settings.ProfilesScreen
import app.opentv.ui.settings.ProvidersScreen
import app.opentv.ui.settings.StremioAddonsScreen
import app.opentv.ui.settings.RecordingSettingsScreen
import app.opentv.ui.settings.SyncScreen
import app.opentv.ui.settings.SettingsHubScreen
import app.opentv.ui.settings.WebManagerScreen
import app.opentv.ui.theme.OpenTvTheme
import app.opentv.ui.vod.MovieDetailScreen
import app.opentv.ui.vod.PersonScreen
import app.opentv.ui.vod.SeriesDetailScreen
import app.opentv.ui.vod.VodPlayerScreen
import app.opentv.update.UpdateGate
import app.opentv.BuildConfig

class MainActivity : ComponentActivity() {

    // Apply the chosen UI language before any view or resource is resolved. A language change in
    // settings calls recreate(), which re-runs this with the new tag.
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(app.opentv.core.LocaleUtils.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handlePlayIntent(intent)

        setContent {
            val settings = remember { ServiceLocator.get(this).settings }
            val themeMode by settings.themeMode.collectAsState()
            val colorTheme by settings.colorTheme.collectAsState()
            val uiScale = app.opentv.core.SizePercent.factor(settings.uiScalePercent.collectAsState().value)
            val baseDensity = LocalDensity.current
            // The mode the user chose — television or phone — decides the whole layout. It
            // starts as the device's own opinion and can be changed in Settings, live.
            val appMode by settings.appMode.collectAsState()
            val isTelevision = appMode == AppSettings.AppMode.TV
            val darkTheme = when (themeMode) {
                AppSettings.ThemeMode.DARK -> true
                AppSettings.ThemeMode.LIGHT -> false
                // A living-room screen defaults to dark; a phone/tablet follows the system.
                AppSettings.ThemeMode.SYSTEM -> isTelevision || isSystemInDarkTheme()
            }
            OpenTvTheme(darkTheme = darkTheme, colorTheme = colorTheme) {
                CompositionLocalProvider(
                    LocalDensity provides Density(
                        density = baseDensity.density * uiScale,
                        fontScale = baseDensity.fontScale * uiScale,
                    ),
                ) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        // The wide layout draws edge to edge and pads its own rail. The narrow
                        // (portrait phone) one keeps everything clear of the status bar, the gesture
                        // bar and the keyboard in one place, here.
                        Box(
                            if (app.opentv.ui.isCompactWidth()) {
                                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                            } else {
                                Modifier.fillMaxSize()
                            },
                        ) {
                            OpenTvApp(isTelevision = isTelevision)
                            // A reminder due while the app is on screen: its own Switch alert.
                            app.opentv.ui.reminders.ReminderOverlay()
                        }
                    }
                }
            }
        }
    }

    // While the app is on screen a due reminder is shown as its own alert rather than a
    // notification; the alarm receiver reads this to decide which.
    override fun onStart() {
        super.onStart()
        app.opentv.reminders.ReminderAlerts.appInForeground = true
    }

    override fun onStop() {
        app.opentv.reminders.ReminderAlerts.appInForeground = false
        super.onStop()
    }

    // singleTask: a reminder tapped while the app is already running arrives here, not a fresh
    // onCreate. Either way the requested channel is handed to the nav graph via [PlayRequests].
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePlayIntent(intent)
    }

    private fun handlePlayIntent(intent: Intent?) {
        val id = intent?.getLongExtra(EXTRA_PLAY_CHANNEL, 0L) ?: 0L
        if (id != 0L) app.opentv.core.PlayRequests.request(id)
        // opentv://search?q=… — a voice-search bridge handing over a spoken query.
        if (intent?.action == Intent.ACTION_VIEW) {
            app.opentv.core.DeepLinks.searchQuery(intent.dataString)
                ?.let { app.opentv.core.SearchRequests.request(it) }
        }
        val recId = intent?.getLongExtra(EXTRA_WATCH_RECORDING, 0L) ?: 0L
        if (recId != 0L) {
            app.opentv.core.RecordingSignals.requestWatch(recId, System.currentTimeMillis())
        }
    }

    // ---- Picture-in-picture ------------------------------------------------------------------

    /** Home pressed while a programme is playing → shrink to a floating window instead of stopping. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        maybeEnterPip()
    }

    private fun supportsPip(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    fun maybeEnterPip() {
        if (!app.opentv.core.PipState.eligible || !app.opentv.core.PipState.isPlaying) return
        enterPipNow()
    }

    /** Explicit request from the player's PiP button — no eligibility guard, the user asked. */
    fun enterPipNow() {
        if (!supportsPip()) return
        runCatching {
            enterPictureInPictureMode(
                PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build(),
            )
        }
    }

    fun pipSupported(): Boolean = supportsPip()

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        app.opentv.core.PipState.setInPip(isInPictureInPictureMode)
    }

    companion object {
        /** A reminder notification carries the channel to tune to in this extra. */
        const val EXTRA_PLAY_CHANNEL = "opentv.play_channel"

        /** A recording auto-switch notification carries the recording to watch in this extra. */
        const val EXTRA_WATCH_RECORDING = "opentv.watch_recording"
    }
}

object Routes {
    const val HOME = "home"
    const val ADD_SOURCE = "add-source"
    const val PLAYER = "player/{channelId}"
    const val MULTIVIEW = "multiview"
    // The optional text is what a deep link (opentv://search?q=…) asked to search for; voice=1 is
    // the remote's search key, which opens Search listening.
    const val SEARCH = "search?q={q}&voice={voice}"
    const val EPG_SETTINGS = "epg-settings"
    const val APP_SETTINGS = "app-settings"
    const val SETTINGS_HUB = "settings"
    const val PROVIDERS = "providers"
    const val ADDONS = "addons"
    const val CHANNELS = "channels"
    const val CATEGORIES = "categories"
    const val PREFIX_FILTER = "prefix-filter"
    const val WEB_MANAGER = "web-manager"
    const val PROFILES = "profiles"
    const val PARENTAL = "parental"
    const val SYNC = "sync"
    const val REC_SETTINGS = "recording-settings"
    const val LIVE_TV_SETTINGS = "live-tv-settings"
    const val REMOTE_BUTTONS = "remote-buttons"
    const val BACKUP = "backup"
    const val ABOUT = "about"
    const val DIAGNOSTICS = "diagnostics"
    const val OPTIMISE = "optimise"
    const val SERIES_DETAIL = "series/{seriesId}"
    const val MOVIE_DETAIL = "movie/{movieId}"
    const val EDIT_SOURCE = "edit-source/{sourceId}"

    // A person's name goes in a query arg, URL-encoded, so spaces and punctuation survive the round
    // trip — the same inline-encode/decode approach as the VOD player below.
    const val PERSON = "person?name={name}"

    // VOD plays carry the stream inline; a movie/episode is a one-off URL, not a stored id
    // the player can look up the way a channel is.
    const val VOD_PLAYER = "vod?key={key}&url={url}&title={title}&ua={ua}"

    fun player(channelId: Long) = "player/$channelId"
    fun search(query: String = "", voice: Boolean = false) =
        "search?q=${java.net.URLEncoder.encode(query, "UTF-8")}&voice=${if (voice) 1 else 0}"
    fun seriesDetail(seriesId: Long) = "series/$seriesId"
    fun movieDetail(movieId: Long) = "movie/$movieId"
    fun editSource(sourceId: Long) = "edit-source/$sourceId"
    fun person(name: String) = "person?name=${java.net.URLEncoder.encode(name, "UTF-8")}"
    fun vodPlayer(key: String, url: String, title: String, ua: String): String {
        fun e(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
        return "vod?key=${e(key)}&url=${e(url)}&title=${e(title)}&ua=${e(ua)}"
    }
}

@Composable
private fun OpenTvApp(isTelevision: Boolean) {
    val navController = rememberNavController()
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val sourcesViewModel: SourcesViewModel = viewModel()
    val vodViewModel: VodViewModel = viewModel()
    val profilesViewModel: ProfilesViewModel = viewModel()
    val sourcesUi by sourcesViewModel.ui.collectAsState()
    val profiles by profilesViewModel.profiles.collectAsState()
    val activeProfileId by profilesViewModel.activeProfileId.collectAsState()
    val activeProfileName = profiles.firstOrNull { it.id == activeProfileId }?.name ?: "Me"

    // Until the saved sources have loaded from the database, we cannot tell a first run from a
    // returning user — and guessing "first run" drops a returning user on the setup screen and
    // asks for their provider again. NavHost locks in its start destination on first
    // composition, so wait for that first load before building it.
    if (!sourcesUi.loaded) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    // First run goes straight to setup — an empty channel list with no explanation is the
    // worst possible first impression.
    val start = if (sourcesUi.sources.isEmpty()) Routes.ADD_SOURCE else Routes.HOME

    // Boot to last channel: if enabled and we have one, jump straight into the player on launch.
    // Runs once; backing out returns to the guide and doesn't re-trigger.
    //
    // The player's "Turn off" button leaves a one-shot bookmark behind: the television was
    // switched off on a channel, so switching it on again should find that channel — the way
    // a set-top box does, rather than dropping the viewer on the guide.
    val bootContext = androidx.compose.ui.platform.LocalContext.current
    val bootSettings = remember { ServiceLocator.get(bootContext).settings }
    val appScope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(start) {
        if (start != Routes.HOME || bootSettings.lastChannelId == 0L) return@LaunchedEffect
        val bookmarked = bootSettings.resumeOnNextLaunch
        if (bootSettings.resumeLastChannel.value || bookmarked) {
            navController.navigate(Routes.player(bootSettings.lastChannelId))
        }
        // The bookmark is for this one launch; the standing preference is the user's own.
        if (bookmarked) bootSettings.resumeOnNextLaunch = false
    }

    // A tapped reminder notification asks for a specific channel. Consume it so it fires once and
    // never re-triggers on a later launch.
    val playRequest by app.opentv.core.PlayRequests.channelId.collectAsState()
    LaunchedEffect(playRequest) {
        val id = playRequest
        if (id != null && id != 0L) {
            app.opentv.core.PlayRequests.consume()
            navController.navigate(Routes.player(id))
        }
    }

    // "Add to multiview" from the guide or the player: the channel is already in the stored
    // multiview, this only opens it. Replaces a multiview already open rather than stacking one.
    val multiviewRequest by app.opentv.multiview.MultiviewRequests.open.collectAsState()
    LaunchedEffect(multiviewRequest) {
        if (!multiviewRequest) return@LaunchedEffect
        app.opentv.multiview.MultiviewRequests.consume()
        runCatching {
            navController.navigate(Routes.MULTIVIEW) {
                popUpTo(Routes.MULTIVIEW) { inclusive = true }
            }
        }
    }

    // A search deep link: open Search with the text typed in. Replaces a Search screen that is
    // already open (a second voice query) instead of stacking another on top. Skipped during
    // first-run setup — there is nothing to search until a provider has been added.
    val searchRequest by app.opentv.core.SearchRequests.query.collectAsState()
    LaunchedEffect(searchRequest) {
        val text = searchRequest ?: return@LaunchedEffect
        app.opentv.core.SearchRequests.consume()
        if (start != Routes.HOME) return@LaunchedEffect
        runCatching {
            navController.navigate(Routes.search(text)) {
                popUpTo(Routes.SEARCH) { inclusive = true }
            }
        }
    }

    // Auto-switch: a scheduled recording started, so move the live view onto the recording file
    // (single-connection safe). Ignore a stale request a long-backgrounded app only now sees.
    val watchRequest by app.opentv.core.RecordingSignals.watch.collectAsState()
    LaunchedEffect(watchRequest) {
        val req = watchRequest ?: return@LaunchedEffect
        app.opentv.core.RecordingSignals.consumeWatch()
        // Recording switched off since the request was made: nothing to switch to.
        if (!bootSettings.recordingEnabled.value) return@LaunchedEffect
        val fresh = System.currentTimeMillis() - req.requestedAtMillis < 10 * 60_000L
        if (req.recordingId != 0L && fresh) {
            val rec = runCatching {
                ServiceLocator.get(bootContext).recordingRepository.byId(req.recordingId)
            }.getOrNull() ?: return@LaunchedEffect
            runCatching {
                navController.navigate(
                    Routes.vodPlayer(
                        key = "rec:${rec.id}",
                        url = "optvrec://${rec.id}",
                        title = rec.title,
                        ua = rec.userAgent,
                    ),
                ) {
                    launchSingleTop = true
                    // Drop the live channel we switched away from off the back stack, so Back from
                    // the recording returns to the home screen — never to a live stream. On a single-
                    // connection line, returning to live TV while still recording would open a second
                    // stream and risk the provider banning the account.
                    popUpTo(Routes.PLAYER) { inclusive = true }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        NavHost(navController = navController, startDestination = start) {
            composable(Routes.ADD_SOURCE) {
                AddSourceScreen(
                    viewModel = sourcesViewModel,
                    onFinished = {
                        navController.navigate(Routes.HOME) {
                            popUpTo(Routes.ADD_SOURCE) { inclusive = true }
                        }
                    },
                )
            }

            composable(Routes.EDIT_SOURCE) { entry ->
                val sourceId = entry.arguments?.getString("sourceId")?.toLongOrNull() ?: return@composable
                AddSourceScreen(
                    viewModel = sourcesViewModel,
                    editingSourceId = sourceId,
                    onFinished = { navController.popScreen() },
                )
            }

            composable(
                Routes.HOME,
            ) {
                MainScreen(
                    isCurrentDestination = currentBackStackEntry?.destination?.route == Routes.HOME,
                    isTelevision = isTelevision,
                    hasSources = sourcesUi.sources.isNotEmpty(),
                    isSyncing = sourcesUi.syncing,
                    onPlayChannel = { channel -> navController.navigate(Routes.player(channel.id)) },
                    onOpenMovie = { movie ->
                        navController.navigate(Routes.movieDetail(movie.id)) {
                            launchSingleTop = true
                        }
                    },
                    onOpenSeries = { series ->
                        navController.navigate(Routes.seriesDetail(series.id)) {
                            launchSingleTop = true
                        }
                    },
                    onResume = { key, url, title ->
                        navController.navigate(
                            Routes.vodPlayer(key, url, title, "OpenTV/0.1 (Android)"),
                        )
                    },
                    onPlayDownload = { key, url, title ->
                        navController.navigate(
                            Routes.vodPlayer(key, url, title, "OpenTV/0.1 (Android)"),
                        )
                    },
                    onAddSource = { navController.navigate(Routes.ADD_SOURCE) },
                    onRefresh = sourcesViewModel::refreshAll,
                    onOpenSearch = { navController.navigate(Routes.search()) },
                    onOpenVoiceSearch = {
                        navController.navigate(Routes.search(voice = true)) { launchSingleTop = true }
                    },
                    onOpenSettings = { navController.navigate(Routes.SETTINGS_HUB) },
                    onOpenProfiles = { navController.navigate(Routes.PROFILES) },
                    onPlayRecording = { rec ->
                        // A NAS recording plays straight off its smb:// locator and a USB one off
                        // its content:// document URI (Media3 reads both); an internal one through
                        // a file:// uri. An internal recording that's still capturing plays through
                        // the tail-following optvrec:// source, so it can be watched as it records
                        // with no second connection to the provider. All go through the VOD player.
                        val stillRecording = rec.status == app.opentv.data.model.RecordingStatus.RECORDING
                        // Internal and NAS in-progress recordings are both tail-followable via the
                        // growing source; USB (content://) isn't.
                        val growable = !app.opentv.recording.RecordingStorage.isContent(rec.filePath) &&
                            !app.opentv.recording.RecordingStorage.isUsbPlaceholder(rec.filePath)
                        val url = when {
                            stillRecording && growable -> "optvrec://${rec.id}"
                            app.opentv.recording.SmbClient.isSmb(rec.filePath) -> rec.filePath
                            app.opentv.recording.RecordingStorage.isContent(rec.filePath) -> rec.filePath
                            else -> android.net.Uri.fromFile(java.io.File(rec.filePath)).toString()
                        }
                        // A recording of a PIN-locked channel is as locked as the channel (#126):
                        // it plays once the channel itself has been unlocked with the PIN.
                        appScope.launch {
                            val channel = ServiceLocator.get(bootContext).catalogRepository.channel(rec.channelId)
                            if (channel != null && bootSettings.needsPin(channel)) {
                                android.widget.Toast.makeText(
                                    bootContext, R.string.channel_locked_elsewhere, android.widget.Toast.LENGTH_LONG,
                                ).show()
                                return@launch
                            }
                            navController.navigate(
                                Routes.vodPlayer(
                                    key = "rec:${rec.id}",
                                    url = url,
                                    title = rec.title,
                                    ua = rec.userAgent,
                                ),
                            )
                        }
                    },
                    onPlayCatchup = { key, url, title, ua ->
                        // Catch-up is a seekable archive stream — plays through the VOD player.
                        navController.navigate(Routes.vodPlayer(key, url, title, ua.orEmpty()))
                    },
                    activeProfileName = activeProfileName,
                )
            }

            composable(Routes.PROFILES) {
                ProfilesScreen(
                    viewModel = profilesViewModel,
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.SEARCH) { entry ->
                val initialQuery = entry.arguments?.getString("q")
                    ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                    .orEmpty()
                SearchScreen(
                    initialQuery = initialQuery,
                    startWithVoice = entry.arguments?.getString("voice") == "1",
                    onPlayChannel = { channel -> navController.navigate(Routes.player(channel.id)) },
                    onOpenMovie = { movie -> navController.navigate(Routes.movieDetail(movie.id)) },
                    onOpenSeries = { series -> navController.navigate(Routes.seriesDetail(series.id)) },
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.SETTINGS_HUB) {
                SettingsHubScreen(
                    onOpenProviders = { navController.navigate(Routes.PROVIDERS) },
                    onOpenAddons = { navController.navigate(Routes.ADDONS) },
                    onOpenGuide = { navController.navigate(Routes.EPG_SETTINGS) },
                    onOpenChannels = { navController.navigate(Routes.CHANNELS) },
                    onOpenCategories = { navController.navigate(Routes.CATEGORIES) },
                    onOpenWebManager = { navController.navigate(Routes.WEB_MANAGER) },
                    onOpenDisplay = { navController.navigate(Routes.APP_SETTINGS) },
                    onOpenParental = { navController.navigate(Routes.PARENTAL) },
                    onOpenSync = { navController.navigate(Routes.SYNC) },
                    onOpenRecordings = { navController.navigate(Routes.REC_SETTINGS) },
                    onOpenLiveTv = { navController.navigate(Routes.LIVE_TV_SETTINGS) },
                    onOpenBackup = { navController.navigate(Routes.BACKUP) },
                    onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.SYNC) {
                SyncScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.REC_SETTINGS) {
                RecordingSettingsScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.BACKUP) {
                app.opentv.ui.settings.BackupScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.LIVE_TV_SETTINGS) {
                app.opentv.ui.settings.LiveTvSettingsScreen(
                    onOpenRemoteButtons = { navController.navigate(Routes.REMOTE_BUTTONS) },
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.REMOTE_BUTTONS) {
                app.opentv.ui.settings.RemoteButtonsScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.CHANNELS) {
                ChannelManagerScreen(
                    onBack = { navController.popScreen() },
                    onOpenPrefixFilter = { navController.navigate(Routes.PREFIX_FILTER) },
                )
            }

            composable(Routes.CATEGORIES) {
                CategorySettingsScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.PREFIX_FILTER) {
                PrefixFilterScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.WEB_MANAGER) {
                WebManagerScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.PARENTAL) {
                ParentalControlsScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.PROVIDERS) {
                ProvidersScreen(
                    viewModel = sourcesViewModel,
                    onAddSource = { navController.navigate(Routes.ADD_SOURCE) },
                    onEditSource = { src -> navController.navigate(Routes.editSource(src.id)) },
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.ADDONS) {
                StremioAddonsScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.DIAGNOSTICS) {
                DiagnosticsScreen(
                    onBack = { navController.popScreen() },
                    onOpenOptimise = { navController.navigate(Routes.OPTIMISE) },
                )
            }
            composable(Routes.OPTIMISE) {
                app.opentv.ui.settings.OptimiseScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.ABOUT) {
                AboutScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.EPG_SETTINGS) {
                EpgSettingsScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.APP_SETTINGS) {
                AppSettingsScreen(
                    onBack = { navController.popScreen() },
                    onOpenCategories = { navController.navigate(Routes.CATEGORIES) },
                )
            }

            composable(Routes.PLAYER) { entry ->
                val channelId = entry.arguments?.getString("channelId")?.toLongOrNull()
                PlayerScreen(
                    channelId = channelId,
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.MULTIVIEW) {
                app.opentv.ui.multiview.MultiviewScreen(
                    onOpenChannel = { id ->
                        navController.navigate(Routes.player(id)) {
                            popUpTo(Routes.MULTIVIEW) { inclusive = true }
                        }
                    },
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.SERIES_DETAIL) { entry ->
                val seriesId = entry.arguments?.getString("seriesId")?.toLongOrNull() ?: return@composable
                SeriesDetailScreen(
                    seriesId = seriesId,
                    viewModel = vodViewModel,
                    onPlayEpisode = { key, url, title ->
                        navController.navigate(
                            Routes.vodPlayer(key, url, title, "OpenTV/0.1 (Android)"),
                        )
                    },
                    onStorageSettings = { navController.navigate(Routes.REC_SETTINGS) },
                    onOpenSeries = { series -> navController.navigate(Routes.seriesDetail(series.id)) },
                    onOpenPerson = { name -> navController.navigate(Routes.person(name)) },
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.MOVIE_DETAIL) { entry ->
                val movieId = entry.arguments?.getString("movieId")?.toLongOrNull() ?: return@composable
                MovieDetailScreen(
                    movieId = movieId,
                    viewModel = vodViewModel,
                    onPlay = { movie ->
                        navController.navigate(
                            Routes.vodPlayer(
                                key = "movie:${movie.id}",
                                url = movie.streamUrl,
                                title = movie.displayTitle,
                                ua = "OpenTV/0.1 (Android)",
                            ),
                        )
                    },
                    onPlayUrl = { key, url, title ->
                        navController.navigate(
                            Routes.vodPlayer(key = key, url = url, title = title, ua = "OpenTV/0.1 (Android)"),
                        )
                    },
                    onDownload = { movie, copy -> vodViewModel.downloadMovie(movie, copy) },
                    onStorageSettings = { navController.navigate(Routes.REC_SETTINGS) },
                    onOpenMovie = { movie -> navController.navigate(Routes.movieDetail(movie.id)) },
                    onOpenPerson = { name -> navController.navigate(Routes.person(name)) },
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.PERSON) { entry ->
                val name = entry.arguments?.getString("name")
                    ?.let { java.net.URLDecoder.decode(it, "UTF-8") }.orEmpty()
                PersonScreen(
                    name = name,
                    viewModel = vodViewModel,
                    onOpenMovie = { movie -> navController.navigate(Routes.movieDetail(movie.id)) },
                    onOpenSeries = { series -> navController.navigate(Routes.seriesDetail(series.id)) },
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.VOD_PLAYER) { entry ->
                fun arg(name: String) = entry.arguments?.getString(name)
                    ?.let { java.net.URLDecoder.decode(it, "UTF-8") }.orEmpty()
                VodPlayerScreen(
                    mediaKey = arg("key"),
                    streamUrl = arg("url"),
                    title = arg("title"),
                    userAgent = arg("ua").ifEmpty { "OpenTV/0.1 (Android)" },
                    onPlayNext = { key, url, nextTitle ->
                        navController.navigate(
                            Routes.vodPlayer(key, url, nextTitle, arg("ua").ifEmpty { "OpenTV/0.1 (Android)" }),
                        ) {
                            popUpTo(Routes.VOD_PLAYER) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    onBack = { navController.popScreen() },
                )
            }
        }

        // Sits above the whole nav graph so a found update can prompt from any screen. The Play
        // build is updated by Play itself, so it never looks for one.
        if (!BuildConfig.PLAY_STORE) UpdateGate()

        // "About to switch to a recording" banner — shows 30s before an auto-switch fires. Not at
        // all with recording switched off in Settings → Recordings.
        if (bootSettings.recordingEnabled.collectAsState().value) RecordingSwitchBanner()
    }
}

/**
 * A slim banner shown 30 seconds before a scheduled recording takes over the screen (single-
 * connection auto-switch). It gives the viewer a heads-up and a way out: "Keep watching" suppresses
 * the switch for that booking. It clears itself once the switch would have happened.
 */
@Composable
private fun RecordingSwitchBanner() {
    val imminent by app.opentv.core.RecordingSignals.imminent.collectAsState()
    val current = imminent ?: return

    // Auto-clear a little after the switch instant, in case the switch itself never lands.
    LaunchedEffect(current.recordingId) {
        val wait = (current.startAtMillis + 5_000L) - System.currentTimeMillis()
        kotlinx.coroutines.delay(wait.coerceIn(5_000L, 60_000L))
        if (app.opentv.core.RecordingSignals.imminent.value?.recordingId == current.recordingId) {
            app.opentv.core.RecordingSignals.clearImminent()
        }
    }

    Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.TopCenter) {
        Row(
            Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.primaryContainer)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.FiberManualRecord,
                contentDescription = null,
                tint = Color(0xFFE53935),
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(R.string.rec_switch_banner, current.title, current.channelName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.width(14.dp))
            var focused by remember { mutableStateOf(false) }
            Text(
                stringResource(R.string.rec_switch_keep_watching),
                style = MaterialTheme.typography.labelLarge,
                color = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (focused) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .onFocusChanged { focused = it.isFocused }
                    .focusable()
                    .clickable { app.opentv.core.RecordingSignals.suppress(current.recordingId) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

/**
 * Detects a ten-foot device.
 *
 * Checked at runtime rather than by shipping a separate leanback build: one APK for phone,
 * tablet, Android TV and Fire TV means one thing to release and one thing to test.
 *
 * This is the device's *opinion*; the user can override it in Settings (see
 * [AppSettings.AppMode]) when the box lies about itself. The app's own layout follows the
 * mode, not this.
 */
fun isRunningOnTelevision(context: Context): Boolean = context.isTelevisionDevice()

/**
 * Leave the screen on top, but never the home screen under it. Back on a TV remote can arrive twice
 * in quick succession (a key handler and the system back callback, or a double press during the
 * exit animation); a second plain popBackStack() then removed home as well, leaving a blank app, or
 * closing it without the "Leave OpenTV?" question. Home is the root, so it is never popped here.
 */
internal fun NavController.popScreen() {
    if (previousBackStackEntry == null) return
    popBackStack()
}
