/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.antenna.isAntenna
import androidx.lifecycle.lifecycleScope
import app.opentv.data.antenna.Antenna
import app.opentv.data.work.QuietTime
import app.opentv.core.findActivity
import android.app.PictureInPictureParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.opentv.backup.Restores
import app.opentv.core.AppSettings
import app.opentv.core.PlayRequests
import app.opentv.core.ServiceLocator
import app.opentv.core.isTelevisionDevice
import app.opentv.data.model.AddonTitle
import app.opentv.data.model.Channel
import app.opentv.data.model.Recording
import app.opentv.data.model.shownName
import app.opentv.data.parser.displayTitle
import app.opentv.data.repo.Addons
import app.opentv.diagnostics.CrashNotes
import app.opentv.recording.RecordingGuard
import app.opentv.ui.ComesBack
import app.opentv.ui.MainScreen
import app.opentv.ui.ProfilesViewModel
import app.opentv.ui.RecordingQuestion
import app.opentv.ui.SourcesViewModel
import app.opentv.ui.StartNotices
import app.opentv.ui.channels.ChannelManagerScreen
import app.opentv.ui.channels.SearchScreen
import app.opentv.ui.VodViewModel
import app.opentv.ui.onboarding.AddSourceScreen
import app.opentv.ui.player.PlayerScreen
import app.opentv.ui.radio.RadioScreen
import app.opentv.ui.settings.AboutScreen
import app.opentv.ui.settings.AppSettingsScreen
import app.opentv.ui.settings.CategorySettingsScreen
import app.opentv.ui.settings.CrashReportScreen
import app.opentv.ui.settings.PrefixFilterScreen
import app.opentv.ui.settings.DiagnosticsScreen
import app.opentv.ui.settings.EpgSettingsScreen
import app.opentv.ui.settings.LanguageFilterScreen
import app.opentv.ui.settings.ParentalControlsScreen
import app.opentv.ui.settings.ProfilesScreen
import app.opentv.ui.settings.ProvidersScreen
import app.opentv.ui.settings.StremioAddonsScreen
import app.opentv.ui.settings.RecordingSettingsScreen
import app.opentv.ui.settings.RestoreDialogs
import app.opentv.ui.settings.SyncScreen
import app.opentv.ui.settings.SettingsHubScreen
import app.opentv.ui.settings.WebManagerScreen
import app.opentv.ui.theme.OpenTvTheme
import app.opentv.ui.vod.AddonTitleScreen
import app.opentv.ui.vod.MovieDetailScreen
import app.opentv.ui.vod.PersonScreen
import app.opentv.ui.vod.SeriesDetailScreen
import app.opentv.ui.vod.VodPlayerScreen
import app.opentv.update.UpdateGate
import app.opentv.BuildConfig
import app.opentv.player.ExternalPlayer

class MainActivity : ComponentActivity() {
    // Film, series and person details share one activity model. Its first profile emission
    // ranks the library, so leave it alone until a detail page actually opens.
    internal val titleDetails = viewModels<VodViewModel>()


    // Apply the chosen UI language before any view or resource is resolved. A language change in
    // settings calls recreate(), which re-runs this with the new tag.
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(app.opentv.core.LocaleUtils.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Android hands over the old intent once more when it rebuilds the app, or opens it from the list
        // of recent ones. What that asked for has been done.
        val again = savedInstanceState != null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (!again) handlePlayIntent(intent)

        setContent {
            val settings = remember { ServiceLocator.get(this).settings }
            val themeMode by settings.themeMode.collectAsState()
            val colorTheme by settings.colorTheme.collectAsState()
            val pureBlack by settings.pureBlack.collectAsState()
            val uiScale = app.opentv.core.SizePercent.factor(settings.uiScalePercent.collectAsState().value)
            val baseDensity = LocalDensity.current
            // The mode the user chose — television or phone — decides the whole layout. It
            // starts as the device's own opinion and can be changed in Settings, live.
            val appMode by settings.appMode.collectAsState()
            val isTelevision = appMode == AppSettings.AppMode.TV
            // Asked every time, not only where it counts. Inside the choice below, going to or from
            // "Follow system" made Compose build everything after it anew, and whoever had just
            // chosen found themselves back on the first page.
            val systemIsDark = isSystemInDarkTheme()
            val darkTheme = when (themeMode) {
                AppSettings.ThemeMode.DARK -> true
                AppSettings.ThemeMode.LIGHT -> false
                // A living-room screen defaults to dark; a phone/tablet follows the system.
                AppSettings.ThemeMode.SYSTEM -> isTelevision || systemIsDark
            }
            // The system's bars go by the app's theme, not by the phone's: otherwise a dark app on a
            // phone in light mode has a white strip under it, and a light one white icons on white.
            LaunchedEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(TRANSPARENT, TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { darkTheme },
                )
            }
            if (settings.fullScreen.collectAsState().value) app.opentv.ui.HideSystemBars()
            OpenTvTheme(darkTheme = darkTheme, colorTheme = colorTheme, pureBlack = pureBlack) {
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
                            OpenTvApp(isTelevision = isTelevision, titleDetails = titleDetails)
                            // A reminder due while the app is on screen: its own Switch alert.
                            app.opentv.ui.reminders.ReminderOverlay()
                        }
                    }
                }
            }
        }
    }

    internal val idleGuide = app.opentv.data.antenna.IdleGuide(this)

    override fun onUserInteraction() {
        super.onUserInteraction()
        QuietTime.input.record()
        idleGuide.restart()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) idleGuide.restart() else idleGuide.stop()
    }

    override fun onResume() {
        super.onResume()
        idleGuide.restart()
    }

    override fun onPause() {
        idleGuide.stop()
        super.onPause()
    }

    private var antennaRefresh: kotlinx.coroutines.Job? = null

    override fun onStart() {
        super.onStart()
        ExternalPlayer.returned()
        // Foreground reminders are shown in the app instead of in a notification.
        app.opentv.reminders.ReminderAlerts.appInForeground = true
        val graph = ServiceLocator.get(this)
        graph.scope.launch { graph.trakt?.appOpened() }
        antennaRefresh = lifecycleScope.launch {
            launch {
                Antenna.arrivals(applicationContext).collect { Antenna.refresh(applicationContext, graph.database) }
            }
            // The first time as the app opens, also to take the channels away if it may no longer read them.
            // Rebuild confirmed station schedules after a TV Guide sync, switch or removal.
            launch {
                // Keep changes alive when the viewer switches a delayed guide and immediately presses Back.
                var previousDelays: Set<String>? = null
                combine(graph.epgRepository.observeFeeds(), graph.settings.epgOffsets,
                    graph.settings.delayedGuides) { feeds, offsets, delays ->
                    Triple(feeds.filter { it.enabled }.map { it.id to it.lastSyncMillis }, offsets, delays)
                }.distinctUntilChanged().collect { (_, _, delays) ->
                    if (previousDelays != delays || delays.isNotEmpty() ||
                        app.opentv.data.antenna.StationMap.installed(applicationContext)) {
                        Antenna.refresh(applicationContext, graph.database)
                    }
                    previousDelays = delays
                }
            }
            while (true) {
                kotlinx.coroutines.delay(15 * 60_000L)
                if (Antenna.allowed(applicationContext)) {
                    QuietTime.await(graph)
                    Antenna.refresh(applicationContext, graph.database)
                }
            }
        }
    }

    override fun onStop() {
        antennaRefresh?.cancel()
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
        if (id != 0L) PlayRequests.request(id)
        // opentv://search?q=… — a voice-search bridge handing over a spoken query.
        if (intent?.action == Intent.ACTION_VIEW) {
            app.opentv.core.DeepLinks.searchQuery(intent.dataString)
                ?.let { app.opentv.core.SearchRequests.request(it) }
        }
        if (intent?.action == ACTION_OPEN_RADIO) app.opentv.radio.RadioRequests.open()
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

        /** The radio's notification opens the radio's screen with this. */
        const val ACTION_OPEN_RADIO = "app.opentv.action.OPEN_RADIO"

        // What the system itself puts behind the buttons of an app that draws under them.
        private const val TRANSPARENT = android.graphics.Color.TRANSPARENT
        private const val LIGHT_SCRIM = 0xE6FFFFFF.toInt()
        private const val DARK_SCRIM = 0x801B1B1B.toInt()
    }
}

/** Kept with the open player's page: the channel a reminder asks it for, and a stamp, as that may be the same one again. */
private const val ASKED_CHANNEL = "asked-channel"

object Routes {
    const val HOME = "home"
    const val ADD_SOURCE = "add-source"
    const val PLAYER = "player/{channelId}"
    // Where a radio station plays, there being no picture. Without an id it shows the station that is on.
    const val RADIO = "radio?id={id}"
    const val MULTIVIEW = "multiview"
    // The optional text is what a deep link (opentv://search?q=…) asked to search for; voice=1 is
    // the remote's search key, which opens Search listening.
    const val SEARCH = "search?q={q}&voice={voice}"
    const val EPG_SETTINGS = "epg-settings"
    const val APP_SETTINGS = "app-settings"
    const val GUIDE_APPEARANCE = "guide-appearance"
    const val SETTINGS_HUB = "settings"
    const val PROVIDERS = "providers"
    const val ADDONS = "addons"
    const val CHANNELS = "channels"
    const val CATEGORIES = "categories"
    const val PREFIX_FILTER = "prefix-filter"
    const val LANGUAGE_FILTER = "language-filter"
    const val WEB_MANAGER = "web-manager"
    const val PROFILES = "profiles"
    const val PARENTAL = "parental"
    const val SYNC = "sync"

    /** A new device getting everything from another one. */
    const val COPY = "copy"
    const val TRAKT = "trakt"
    const val REC_SETTINGS = "recording-settings"
    const val LIVE_TV_SETTINGS = "live-tv-settings"
    const val REMOTE_BUTTONS = "remote-buttons"
    const val LIVE_TOOLBAR = "live-toolbar"
    const val BACKUP = "backup"
    const val ABOUT = "about"

    /** What was noted down when the app ended unexpectedly. */
    const val CRASH_REPORT = "crash-report"
    const val DIAGNOSTICS = "diagnostics"
    const val OPTIMISE = "optimise"
    const val SERIES_DETAIL = "series/{seriesId}"
    const val MOVIE_DETAIL = "movie/{movieId}"
    const val EDIT_SOURCE = "edit-source/{sourceId}"

    // A title of a Stremio add-on, with what the list it is from says of it.
    const val ADDON_TITLE =
        "addon-title?from={from}&type={type}&id={id}&name={name}&poster={poster}&whole={whole}&years={years}"

    const val PERSON = "person?name={name}"

    // VOD plays carry the stream inline; a movie/episode is a one-off URL, not a stored id
    // the player can look up the way a channel is.
    const val VOD_PLAYER = "vod?key={key}&url={url}&title={title}&ua={ua}&on={on}&locked={locked}"

    fun player(channelId: Long) = "player/$channelId"
    fun radio(channelId: Long? = null) = if (channelId == null) "radio" else "radio?id=$channelId"
    fun search(query: String = "", voice: Boolean = false) =
        "search?q=${part(query)}&voice=${if (voice) 1 else 0}"
    fun seriesDetail(seriesId: Long) = "series/$seriesId"
    fun movieDetail(movieId: Long) = "movie/$movieId"
    fun editSource(sourceId: Long) = "edit-source/$sourceId"
    fun addonTitle(from: String, title: AddonTitle) =
        "addon-title?from=${part(from)}&type=${part(title.type)}&id=${part(title.id)}&name=${part(title.name)}" +
            "&poster=${part(title.poster.orEmpty())}&whole=${title.posterIsWhole}&years=${part(title.years.orEmpty())}"
    fun person(name: String) = "person?name=${part(name)}"

    /**
     * @param goingOn it follows the episode that was on until now.
     * @param locked what the viewer is told who has to give the PIN first. Empty if nobody has to.
     */
    fun vodPlayer(key: String, url: String, title: String, ua: String, goingOn: Boolean = false, locked: String = "") =
        "vod?key=${part(key)}&url=${part(url)}&title=${part(title)}&ua=${part(ua)}&on=$goingOn&locked=${part(locked)}"

    /** [text] as it has to stand in a route. [text] of the entry that the route leads to is the way back. */
    private fun part(text: String): String = android.net.Uri.encode(text)
}

/**
 * What [Routes] put into the route under [name]. The nav graph has decoded it. It must not be done again: up
 * to 0.15.8 it was, which spoilt every address with a "+" or a "%" in it, and "100% Wolf" ended the app.
 */
internal fun NavBackStackEntry.text(name: String): String = arguments?.getString(name).orEmpty()

@Composable
private fun OpenTvApp(isTelevision: Boolean, titleDetails: Lazy<VodViewModel>) {
    val navController = rememberNavController()
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val idleGuide = (androidx.compose.ui.platform.LocalContext.current.findActivity() as? MainActivity)?.idleGuide
    val route = currentBackStackEntry?.destination?.route
    val refreshIdle by ServiceLocator.get(androidx.compose.ui.platform.LocalContext.current).settings.idleAntennaGuide.collectAsState()
    androidx.compose.runtime.DisposableEffect(route, idleGuide, refreshIdle) {
        idleGuide?.menu(refreshIdle && route in setOf(Routes.HOME, Routes.SETTINGS_HUB, Routes.EPG_SETTINGS, Routes.APP_SETTINGS))
        onDispose { idleGuide?.menu(false) }
    }
    val sourcesViewModel: SourcesViewModel = viewModel()
    val vodViewModel by titleDetails
    val profilesViewModel: ProfilesViewModel = viewModel()
    val sourcesUi by sourcesViewModel.ui.collectAsState()
    val added by sourcesViewModel.added.collectAsState()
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

    val bootContext = androidx.compose.ui.platform.LocalContext.current
    val graph = remember { ServiceLocator.get(bootContext) }

    // First run goes straight to setup — an empty channel list with no explanation is the
    // worst possible first impression.
    //
    // It stays as it is while a backup is put back. That adds the providers one after another, and at its
    // end the app starts again with all of them.
    val restore by graph.restores.state.collectAsState()
    val settled = restore !is Restores.State.Running && restore !is Restores.State.Done
    val needsSetup = sourcesUi.sources.isEmpty() && !sourcesUi.hasAntenna
    // Importing tuner rows can finish during the permission dialog or while
    // Android TV setup is in front. Keep the result and guide choices visible.
    var firstTunerSetup by rememberSaveable { mutableStateOf(false) }
    val showSetup = needsSetup || (firstTunerSetup && sourcesUi.sources.isEmpty())
    val start = remember(if (settled) showSetup else null) {
        if (showSetup) Routes.ADD_SOURCE else Routes.HOME
    }

    // Boot to last channel: if enabled and we have one, jump straight into the player on launch.
    // Runs once; backing out returns to the guide and doesn't re-trigger.
    //
    // The player's "Turn off" button leaves a one-shot bookmark behind: the television was
    // switched off on a channel, so switching it on again should find that channel — the way
    // a set-top box does, rather than dropping the viewer on the guide.
    val bootSettings = graph.settings
    val appScope = androidx.compose.runtime.rememberCoroutineScope()

    /**
     * Whether a station is to be heard here, on the radio's screen. While casting it plays on the
     * television instead, like every channel: both at once would take two of the provider's connections.
     */
    fun radioPlaysHere() = graph.castManager.activeDevice == null

    /** The radio's screen, in place of one that is open already: with a station put on, or as it is for null. */
    fun openRadio(channelId: Long? = null) {
        if (channelId != null && !radioPlaysHere()) return navController.navigate(Routes.player(channelId))
        navController.navigate(Routes.radio(channelId)) { popUpTo(Routes.RADIO) { inclusive = true } }
    }

    /**
     * A channel picked in Live TV or Search, or stepped to from another. The player hands over a station
     * it is opened with, for the ways in that only know a channel's id. [replacing] names the screen this
     * one takes the place of.
     */
    fun openChannel(channel: Channel, replacing: String? = null) {
        val listen = channel.radio && radioPlaysHere()
        // Where Live TV comes back to. The player notes it itself.
        if (listen) bootSettings.lastChannelId = channel.id
        navController.navigate(if (listen) Routes.radio(channel.id) else Routes.player(channel.id)) {
            if (replacing != null) popUpTo(replacing) { inclusive = true }
        }
    }

    LaunchedEffect(start) {
        if (start != Routes.HOME || bootSettings.lastChannelId == 0L) return@LaunchedEffect
        val bookmarked = bootSettings.resumeOnNextLaunch
        // The bookmark is for this one launch; the standing preference is the user's own.
        if (bookmarked) bootSettings.resumeOnNextLaunch = false
        // Started by a reminder, or for a recording, the app goes where that leads.
        if (PlayRequests.channelId.value != null) return@LaunchedEffect
        if (app.opentv.core.RecordingSignals.watch.value?.isStale(System.currentTimeMillis()) == false) return@LaunchedEffect
        if (!bookmarked && !bootSettings.resumeLastChannel.value) return@LaunchedEffect
        // Not one from a category behind the PIN, watched while those were being shown.
        val last = graph.catalogRepository.channel(bootSettings.lastChannelId) ?: return@LaunchedEffect
        if (last.isAntenna && !Antenna.allowed(bootContext)) return@LaunchedEffect
        if (graph.catalogRepository.mayList(last.id)) {
            navController.navigate(Routes.player(last.id))
        }
    }

    /**
     * The channel of a reminder. It takes the place of the one that is on, so that Back leads out of it to
     * where the viewer was before. A film stays underneath, and Back goes on with it.
     */
    fun openAsked(channel: Channel) {
        if (!channel.isAntenna && bootSettings.externalPlayerDefault.value) {
            // It turns down a channel that is locked, and then what is on stays on.
            if (!bootSettings.needsPin(channel)) graph.stopLiveVideo()
            appScope.launch { ExternalPlayer.play(bootContext, channel, chooser = false) }
            return
        }
        val here = navController.currentBackStackEntry ?: return
        val page = here.destination.route
        if (page == Routes.PLAYER && !(channel.radio && radioPlaysHere())) {
            // The open player changes over, as it does with the channel keys. A second page on top would share
            // its stream with this one, which closes it when it goes.
            here.savedStateHandle[ASKED_CHANNEL] = longArrayOf(channel.id, System.nanoTime())
        } else {
            openChannel(channel, replacing = page.takeIf { it in setOf(Routes.PLAYER, Routes.RADIO, Routes.MULTIVIEW) })
        }
    }

    // "Switch" in a reminder's alert, or its notification, asks for a channel. Any other app can do the same as
    // the notification, so what Live TV asks before it opens a channel is asked here too: the PIN, for one
    // in a category that is hidden behind it, and whether a recording may be cut short. For a channel that
    // is locked by itself the player asks for the PIN.
    var behindPin by remember { mutableStateOf<Channel?>(null) }
    var cutsShort by remember { mutableStateOf<Pair<Channel, List<Recording>>?>(null) }
    suspend fun askThenOpen(channel: Channel) {
        val recordings = graph.recordingRepository.active()
        val guard = RecordingGuard(recordings.mapTo(HashSet()) { it.sourceId }, graph.sourceRepository.observeAll().first())
        val lost = guard.cutShortBy(channel.sourceId)
        if (lost.isEmpty()) openAsked(channel) else cutsShort = channel to recordings.filter { it.sourceId in lost }
    }
    val playRequest by PlayRequests.channelId.collectAsState()
    LaunchedEffect(playRequest) {
        val id = playRequest ?: return@LaunchedEffect
        behindPin = null
        cutsShort = null
        val channel = graph.catalogRepository.channel(id)
        when {
            channel == null -> Unit
            graph.catalogRepository.isBehindPin(channel) -> behindPin = channel
            else -> askThenOpen(channel)
        }
        // Last, as it ends this effect.
        PlayRequests.done(id)
    }
    behindPin?.let { channel ->
        app.opentv.ui.player.EnterPinDialog(
            // Without the channel's name, which nobody is to learn this way.
            title = stringResource(R.string.parental_enter_pin),
            subtitle = null,
            onSubmit = { pin ->
                bootSettings.verifyPin(pin).also { right ->
                    if (right) {
                        behindPin = null
                        appScope.launch { askThenOpen(channel) }
                    }
                }
            },
            onCancel = { behindPin = null },
        )
    }
    cutsShort?.let { (channel, recordings) ->
        RecordingQuestion(
            text = stringResource(R.string.rec_live_warn_body, recordings.first().title),
            goAhead = stringResource(R.string.rec_live_warn_watch),
            onGoAhead = {
                cutsShort = null
                recordings.forEach { graph.recordingEngine.stop(it.id) }
                openAsked(channel)
            },
            onKeep = { cutsShort = null },
            keepFirst = true,
        )
    }

    /**
     * Whether the player may be put up for channel [id]. Android puts it up again as it was after it has ended
     * the app in the background, and the channel's category may have been shown then, and be hidden behind the
     * PIN again now. The guide takes over in that case.
     */
    @Composable
    fun mayBePutUp(id: Long?): Boolean {
        var wasUp by rememberSaveable { mutableStateOf(false) }
        var may by remember { mutableStateOf(!wasUp) }
        LaunchedEffect(Unit) {
            wasUp = true
            if (may) return@LaunchedEffect
            val channel = id?.let { graph.catalogRepository.channel(it) }
            if (channel != null && graph.catalogRepository.isBehindPin(channel)) navController.popScreen() else may = true
        }
        return may
    }

    // The radio's notification was tapped. It may have gone off since.
    val radioWanted by app.opentv.radio.RadioRequests.wanted.collectAsState()
    LaunchedEffect(radioWanted) {
        if (!radioWanted) return@LaunchedEffect
        app.opentv.radio.RadioRequests.consume()
        if (start == Routes.HOME && graph.radio.state.value != null) openRadio()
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
    // Its notification asks for the same, and so can any other app: see [lockOn].
    val watchRequest by app.opentv.core.RecordingSignals.watch.collectAsState()
    LaunchedEffect(watchRequest) {
        val req = watchRequest ?: return@LaunchedEffect
        // With recording switched off since the request was made there is nothing to switch to.
        val still = !req.isStale(System.currentTimeMillis()) && bootSettings.recordingEnabled.value
        val rec = if (still) graph.recordingRepository.byId(req.recordingId) else null
        if (rec != null) {
            val locked = graph.lockOn(rec, bootContext)
            runCatching {
                navController.navigate(
                    Routes.vodPlayer(
                        key = "rec:${rec.id}",
                        url = "optvrec://${rec.id}",
                        title = rec.title,
                        ua = rec.userAgent,
                        locked = locked,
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
        // Last, as it ends this effect.
        app.opentv.core.RecordingSignals.done(req)
    }

    RestoreDialogs(graph.restores)

    // So that a note about a crash can say where it was, without saying what was on.
    LaunchedEffect(navController) {
        navController.currentBackStackEntryFlow.collect {
            CrashNotes.page = it.destination.route?.substringBefore('?')
            withContext(Dispatchers.IO) { CrashNotes.leaveWord(bootContext) }
        }
    }

    Box(Modifier.fillMaxSize()) {
        NavHost(navController = navController, startDestination = start) {
            page(Routes.ADD_SOURCE) {
                AddSourceScreen(
                    viewModel = sourcesViewModel,
                    onTunerSetup = { active -> firstTunerSetup = active && needsSetup },
                    onCopy = if (sourcesUi.sources.isEmpty()) ({ navController.navigate(Routes.COPY) }) else null,
                    onFinished = {
                        // The first provider of all has opened Home already: [start] changed when it
                        // was saved. For another one go there now, unless the user went elsewhere
                        // while it was loading.
                        if (start == Routes.HOME && navController.currentDestination?.route == Routes.ADD_SOURCE) {
                            navController.navigate(Routes.HOME) {
                                // Not on top of the Home that led here and the settings pages after it.
                                popUpTo(navController.graph.id) { inclusive = true }
                            }
                        }
                    },
                )
            }

            page(Routes.EDIT_SOURCE) { entry ->
                val sourceId = entry.arguments?.getString("sourceId")?.toLongOrNull() ?: return@page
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
                    hasSources = !needsSetup,
                    hasLiveTv = sourcesUi.hasLiveTv,
                    loadError = sourcesUi.loadError,
                    added = added,
                    onAddedShown = sourcesViewModel::addedIsShown,
                    isSyncing = sourcesUi.syncing,
                    onPlayChannel = { channel -> openChannel(channel) },
                    onOpenRadio = { id -> openRadio(id) },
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
                        if (Addons.isKey(key)) {
                            // By way of its page, which finds out what it can be played from today.
                            appScope.launch {
                                ServiceLocator.get(bootContext).addons.watched(key)?.let {
                                    navController.navigate(Routes.addonTitle(it.address, it.title)) { launchSingleTop = true }
                                }
                            }
                        } else {
                            navController.navigate(Routes.vodPlayer(key, url, title, "OpenTV/0.1 (Android)"))
                        }
                    },
                    onOpenAddonTitle = { from, title ->
                        navController.navigate(Routes.addonTitle(from, title)) { launchSingleTop = true }
                    },
                    onPlayDownload = { key, url, title ->
                        navController.navigate(
                            Routes.vodPlayer(key, url, title, "OpenTV/0.1 (Android)"),
                        )
                    },
                    onAddSource = { navController.navigate(Routes.ADD_SOURCE) },
                    onProviderSetup = {
                        // Mostly to put right something that was mistyped, so with one provider
                        // that is where it goes.
                        val only = sourcesUi.sources.singleOrNull()?.takeIf { it.enabled }
                        navController.navigate(if (only != null) Routes.editSource(only.id) else Routes.PROVIDERS)
                    },
                    onRefresh = sourcesViewModel::refreshAll,
                    onOpenSearch = { navController.navigate(Routes.search()) },
                    onOpenVoiceSearch = {
                        navController.navigate(Routes.search(voice = true)) { launchSingleTop = true }
                    },
                    onOpenSettings = { navController.navigate(Routes.SETTINGS_HUB) },
                    onOpenProfiles = { navController.navigate(Routes.PROFILES) },
                    onPlayRecording = { rec ->
                        // A NAS recording plays straight off its locator and a USB one off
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
                            app.opentv.recording.Nas.holds(rec.filePath) -> rec.filePath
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

            page(Routes.PROFILES) {
                ProfilesScreen(
                    viewModel = profilesViewModel,
                    onBack = { navController.popScreen() },
                )
            }

            page(Routes.SEARCH) { entry ->
                SearchScreen(
                    initialQuery = entry.text("q"),
                    startWithVoice = entry.text("voice") == "1",
                    onPlayChannel = { channel -> openChannel(channel) },
                    onOpenMovie = { movie -> navController.navigate(Routes.movieDetail(movie.id)) },
                    onOpenSeries = { series -> navController.navigate(Routes.seriesDetail(series.id)) },
                    onBack = { navController.popScreen() },
                )
            }

            page(Routes.SETTINGS_HUB) {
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
                    onOpenTrakt = { navController.navigate(Routes.TRAKT) }.takeIf { ServiceLocator.get(bootContext).trakt != null },
                    onOpenRecordings = { navController.navigate(Routes.REC_SETTINGS) },
                    onOpenLiveTv = { navController.navigate(Routes.LIVE_TV_SETTINGS) },
                    onOpenBackup = { navController.navigate(Routes.BACKUP) },
                    onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                    onBack = { navController.popScreen() },
                )
            }

            page(Routes.SYNC) {
                SyncScreen(onBack = { navController.popScreen() })
            }

            page(Routes.COPY) {
                SyncScreen(onBack = { navController.popScreen() }, setUp = true)
            }

            page(Routes.TRAKT) {
                app.opentv.ui.settings.TraktScreen(onBack = { navController.popScreen() })
            }

            page(Routes.REC_SETTINGS) {
                RecordingSettingsScreen(onBack = { navController.popScreen() })
            }

            page(Routes.BACKUP) {
                app.opentv.ui.settings.BackupScreen(onBack = { navController.popScreen() })
            }

            page(Routes.LIVE_TV_SETTINGS) {
                ComesBack {
                    app.opentv.ui.settings.LiveTvSettingsScreen(
                        onOpenRemoteButtons = { navController.navigate(Routes.REMOTE_BUTTONS) },
                        onOpenToolbar = { navController.navigate(Routes.LIVE_TOOLBAR) },
                        onBack = { navController.popScreen() },
                    )
                }
            }

            page(Routes.LIVE_TOOLBAR) {
                app.opentv.ui.settings.LiveToolbarEditor(onBack = { navController.popScreen() })
            }

            page(Routes.REMOTE_BUTTONS) {
                app.opentv.ui.settings.RemoteButtonsScreen(onBack = { navController.popScreen() })
            }

            page(Routes.CHANNELS) {
                ChannelManagerScreen(
                    onBack = { navController.popScreen() },
                    onOpenPrefixFilter = { navController.navigate(Routes.PREFIX_FILTER) },
                )
            }

            page(Routes.CATEGORIES) {
                CategorySettingsScreen(
                    onBack = { navController.popScreen() },
                    onOpenLanguages = { navController.navigate(Routes.LANGUAGE_FILTER) },
                )
            }

            page(Routes.PREFIX_FILTER) {
                PrefixFilterScreen(onBack = { navController.popScreen() })
            }

            page(Routes.LANGUAGE_FILTER) {
                LanguageFilterScreen(onBack = { navController.popScreen() })
            }

            page(Routes.WEB_MANAGER) {
                WebManagerScreen(onBack = { navController.popScreen() })
            }

            page(Routes.PARENTAL) {
                ParentalControlsScreen(onBack = { navController.popScreen() })
            }

            page(Routes.PROVIDERS) {
                ProvidersScreen(
                    viewModel = sourcesViewModel,
                    onAddSource = { navController.navigate(Routes.ADD_SOURCE) },
                    onEditSource = { src -> navController.navigate(Routes.editSource(src.id)) },
                    onBack = { navController.popScreen() },
                )
            }

            page(Routes.ADDONS) {
                StremioAddonsScreen(onBack = { navController.popScreen() })
            }

            page(Routes.DIAGNOSTICS) {
                DiagnosticsScreen(
                    onBack = { navController.popScreen() },
                    onOpenOptimise = { navController.navigate(Routes.OPTIMISE) },
                )
            }
            page(Routes.OPTIMISE) {
                app.opentv.ui.settings.OptimiseScreen(onBack = { navController.popScreen() })
            }

            page(Routes.ABOUT) {
                AboutScreen(
                    onBack = { navController.popScreen() },
                    onOpenCrashReport = { navController.navigate(Routes.CRASH_REPORT) },
                )
            }

            page(Routes.CRASH_REPORT) {
                CrashReportScreen(onBack = { navController.popScreen() })
            }

            page(Routes.EPG_SETTINGS) {
                EpgSettingsScreen(onBack = { navController.popScreen() })
            }

            page(Routes.APP_SETTINGS) {
                ComesBack {
                    AppSettingsScreen(
                        onBack = { navController.popScreen() },
                        onOpenCategories = { navController.navigate(Routes.CATEGORIES) },
                        onOpenGuideAppearance = { navController.navigate(Routes.GUIDE_APPEARANCE) },
                    )
                }
            }

            page(Routes.GUIDE_APPEARANCE) {
                app.opentv.ui.settings.GuideAppearanceScreen(onBack = { navController.popScreen() })
            }

            composable(Routes.PLAYER) { entry ->
                val channelId = entry.arguments?.getString("channelId")?.toLongOrNull()
                val asked by remember(entry) { entry.savedStateHandle.getStateFlow<LongArray?>(ASKED_CHANNEL, null) }.collectAsState()
                val toPlay = asked?.first() ?: channelId
                if (!mayBePutUp(toPlay)) return@composable
                PlayerScreen(
                    channelId = toPlay,
                    asked = asked?.last() ?: 0,
                    onOpenStation = { channel ->
                        if (navController.currentBackStackEntry == entry) openChannel(channel, replacing = Routes.PLAYER)
                    },
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.RADIO) { entry ->
                RadioScreen(
                    channelId = entry.arguments?.getString("id")?.toLongOrNull(),
                    onOpenChannel = { channel ->
                        if (navController.currentBackStackEntry == entry) openChannel(channel, replacing = Routes.RADIO)
                    },
                    // It leaves by itself when the radio goes off, which another screen's picture causes too.
                    onBack = { if (navController.currentBackStackEntry == entry) navController.popScreen() },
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

            page(Routes.SERIES_DETAIL, WindowInsetsSides.Bottom) { entry ->
                val seriesId = entry.arguments?.getString("seriesId")?.toLongOrNull() ?: return@page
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

            page(Routes.MOVIE_DETAIL, WindowInsetsSides.Bottom) { entry ->
                val movieId = entry.arguments?.getString("movieId")?.toLongOrNull() ?: return@page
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

            page(Routes.ADDON_TITLE, WindowInsetsSides.Bottom) { entry ->
                AddonTitleScreen(
                    address = entry.text("from"),
                    listed = AddonTitle(
                        type = entry.text("type"),
                        id = entry.text("id"),
                        name = entry.text("name"),
                        poster = entry.text("poster").ifEmpty { null },
                        posterIsWhole = entry.text("whole") == "true",
                        years = entry.text("years").ifEmpty { null },
                    ),
                    onPlay = { key, url, title ->
                        navController.navigate(Routes.vodPlayer(key, url, title, "OpenTV/0.1 (Android)"))
                    },
                    onBack = { navController.popScreen() },
                )
            }

            page(Routes.PERSON, WindowInsetsSides.Bottom) { entry ->
                PersonScreen(
                    name = entry.text("name"),
                    viewModel = vodViewModel,
                    onOpenMovie = { movie -> navController.navigate(Routes.movieDetail(movie.id)) },
                    onOpenSeries = { series -> navController.navigate(Routes.seriesDetail(series.id)) },
                    onBack = { navController.popScreen() },
                )
            }

            composable(Routes.VOD_PLAYER) { entry ->
                val userAgent = entry.text("ua").ifEmpty { "OpenTV/0.1 (Android)" }
                app.opentv.ui.player.PinFirst(
                    lock = entry.text("locked"),
                    key = entry.text("key"),
                    onCancel = { navController.popScreen() },
                ) {
                    VodPlayerScreen(
                        mediaKey = entry.text("key"),
                        streamUrl = entry.text("url"),
                        title = entry.text("title"),
                        userAgent = userAgent,
                        goingOn = entry.text("on") == "true",
                        isCovered = { navController.previousBackStackEntry == entry },
                        onPlayNext = { key, url, nextTitle ->
                            // Not over a channel that a reminder has put on top meanwhile.
                            if (navController.currentBackStackEntry == entry) {
                                navController.navigate(
                                    Routes.vodPlayer(key, url, nextTitle, userAgent, goingOn = true),
                                ) {
                                    popUpTo(Routes.VOD_PLAYER) { inclusive = true }
                                    launchSingleTop = true
                                }
                            }
                        },
                        onBack = { navController.popScreen() },
                    )
                }
            }
        }

        // Sits above the whole nav graph so a found update can prompt from any screen. The Play
        // build is updated by Play itself, so it never looks for one.
        val update: @Composable () -> Unit = { if (!BuildConfig.PLAY_STORE) UpdateGate() }
        if (start == Routes.HOME) {
            StartNotices(
                bootSettings,
                onShowNote = { navController.navigate(Routes.CRASH_REPORT) { launchSingleTop = true } },
                next = update,
            )
        } else {
            update()
        }

        // "About to switch to a recording" banner — shows 30s before an auto-switch fires. Not at
        // all with recording switched off in Settings → Recordings.
        if (bootSettings.recordingEnabled.collectAsState().value) RecordingSwitchBanner()
    }
}

/**
 * What the viewer is told who has to give the PIN before [recording] is shown to them, or nothing if nobody
 * has to: a recording is as locked as the channel it is of. From a category that is hidden behind the PIN it
 * is without the channel's name, which nobody is to learn this way.
 */
private suspend fun ServiceLocator.Graph.lockOn(recording: Recording, context: Context): String {
    val channel = catalogRepository.channel(recording.channelId) ?: return ""
    return when {
        catalogRepository.isBehindPin(channel) -> context.getString(R.string.parental_enter_pin)
        settings.needsPin(channel) -> context.getString(R.string.channel_locked_title, channel.shownName)
        else -> ""
    }
}

/**
 * A page that Android's own bars must not lie over: its last line would be behind them, and in the end
 * whatever a remote is on. Only the wide layout needs it, and only on a device that shows such bars.
 * Players, and the pages behind the tabs, see to it themselves.
 */
private fun NavGraphBuilder.page(
    route: String,
    sides: WindowInsetsSides = WindowInsetsSides.Vertical,
    content: @Composable (NavBackStackEntry) -> Unit,
) = composable(route) { entry ->
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.only(sides))) { content(entry) }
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
