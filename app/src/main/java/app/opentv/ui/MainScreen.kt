/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import app.opentv.R
import app.opentv.core.findActivity
import app.opentv.core.StatusBus
import app.opentv.core.VoiceSearch
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.opentv.data.model.Channel
import app.opentv.data.model.Movie
import app.opentv.data.model.Recording
import app.opentv.data.model.Series
import app.opentv.ui.channels.HomeScreen
import app.opentv.ui.downloads.LibraryScreen
import app.opentv.ui.vod.MoviesScreen
import app.opentv.ui.vod.MyViewScreen
import app.opentv.ui.vod.SeriesScreen

/**
 * The shell: a slim navigation rail down the left over a content area. The rail sits collapsed as
 * an icon strip and expands to show labels the moment focus lands in it — the TiviMate-style side
 * menu people asked for, instead of a top bar that ate a row of the guide. It overlays the content
 * rather than pushing it, so expanding the menu never reflows the guide underneath.
 */
enum class Tab(val labelRes: Int, val icon: ImageVector) {
    LIVE(R.string.nav_live_tv, Icons.Filled.LiveTv),
    MY_VIEW(R.string.nav_my_view, Icons.Filled.History),
    MOVIES(R.string.nav_movies, Icons.Filled.Movie),
    SHOWS(R.string.nav_shows, Icons.Filled.Tv),
    LIBRARY(R.string.nav_library, Icons.Filled.VideoLibrary),
}

/**
 * The tabs to show, in order, for which content types are on screen. Recordings (Library) is
 * always there, so the shell is never empty.
 */
/**
 * Where d-pad RIGHT from the side rail goes, set by the screen beside it. Null (the default) leaves
 * it to Compose's spatial search. Live TV sets it while its category rail is shut, so RIGHT lands
 * on a guide row rather than on whatever the search finds nearest (a preview-pane button).
 */
@Stable
internal class NavRailExit {
    var right: (() -> FocusRequester)? = null
}

internal val LocalNavRailExit = staticCompositionLocalOf { NavRailExit() }

internal fun visibleTabs(live: Boolean, movies: Boolean, series: Boolean): List<Tab> = buildList {
    if (live) add(Tab.LIVE)
    if (movies || series) add(Tab.MY_VIEW)
    if (movies) add(Tab.MOVIES)
    if (series) add(Tab.SHOWS)
    add(Tab.LIBRARY)
}

private val RAIL_COLLAPSED = app.opentv.core.GuideFit.NAV_RAIL_DP.dp
private val RAIL_EXPANDED = 236.dp

/** Below this height (a phone on its side) the rail packs its items closer together. */
private const val SHORT_HEIGHT_DP = 480

@Composable
fun MainScreen(
    isCurrentDestination: Boolean,
    isTelevision: Boolean,
    hasSources: Boolean,
    isSyncing: Boolean,
    onPlayChannel: (Channel) -> Unit,
    onOpenMovie: (Movie) -> Unit,
    onOpenSeries: (Series) -> Unit,
    onResume: (mediaKey: String, url: String, title: String) -> Unit,
    onAddSource: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProfiles: () -> Unit,
    onPlayRecording: (Recording) -> Unit,
    onPlayDownload: (mediaKey: String, url: String, title: String) -> Unit,
    onPlayCatchup: (mediaKey: String, url: String, title: String, ua: String) -> Unit,
    activeProfileName: String,
    onOpenVoiceSearch: () -> Unit = onOpenSearch,
) {
    // Sections (Settings → Content): a tab shows exactly when its section is on. A section that is
    // off is also left out of Search and sync, so there is nothing of it to reach (#106). The last
    // section can't be switched off, and Recordings (Library) is always there, so the shell is
    // never empty.
    val context = LocalContext.current
    val settings = remember { AppSettings.get(context) }
    val liveEnabled by settings.liveEnabled.collectAsState()
    val moviesEnabled by settings.moviesEnabled.collectAsState()
    val seriesEnabled by settings.seriesEnabled.collectAsState()
    val visibleTabs = remember(liveEnabled, moviesEnabled, seriesEnabled) {
        visibleTabs(live = liveEnabled, movies = moviesEnabled, series = seriesEnabled)
    }
    // The default/home tab is the first visible one — Live TV.
    val homeTab = visibleTabs.first()

    // Saveable: this screen is rebuilt when you come back from the player or a detail page, and a plain
    // remember dropped you on the home tab instead of the one you left from.
    var tab by rememberSaveable { mutableStateOf(homeTab) }

    // If the selected tab gets hidden (its type toggled off while it's open), drop back to the
    // home tab so the content area never tries to show a tab that's no longer there.
    LaunchedEffect(visibleTabs) {
        if (tab !in visibleTabs) tab = visibleTabs.first()
    }

    // Back from a non-home tab returns to the home tab rather than dropping out of the app.
    BackHandler(enabled = isCurrentDestination && tab != homeTab) { tab = homeTab }

    // On the home tab, Back would otherwise drop straight out to the TV launcher — one stray press
    // and you've closed the app. Ask first. (A dialog or panel open in a child screen swallows Back
    // before this, so this only fires at the true root.)
    var showExit by remember { mutableStateOf(false) }
    BackHandler(enabled = isCurrentDestination && tab == homeTab) { showExit = true }
    if (showExit) {
        AlertDialog(
            onDismissRequest = { showExit = false },
            title = { Text(stringResource(R.string.exit_title)) },
            text = { Text(stringResource(R.string.exit_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showExit = false
                    // Stop the stream first so no sound outlives the window, then close every
                    // screen of the app, not just this one.
                    ServiceLocator.get(context).livePlaybackSession.stop()
                    context.findActivity()?.finishAffinity()
                }) {
                    Text(stringResource(R.string.exit_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showExit = false }) { Text(stringResource(R.string.exit_cancel)) }
            },
        )
    }

    val tabContent: @Composable () -> Unit = {
            when (tab) {
                Tab.MY_VIEW -> MyViewScreen(
                    onOpenMovie = onOpenMovie,
                    onOpenSeries = onOpenSeries,
                    onResume = onResume,
                )
                Tab.LIVE -> HomeScreen(
                    isTelevision = isTelevision,
                    hasSources = hasSources,
                    isSyncing = isSyncing,
                    onPlayChannel = onPlayChannel,
                    onAddSource = onAddSource,
                    onRefresh = onRefresh,
                    onPlayCatchup = onPlayCatchup,
                )
                Tab.MOVIES -> MoviesScreen(
                    onOpenMovie = onOpenMovie,
                    onResume = onResume,
                    onOpenSearch = onOpenSearch,
                    hasSources = hasSources,
                    isSyncing = isSyncing,
                    isTelevision = isTelevision,
                )
                Tab.SHOWS -> SeriesScreen(
                    onOpenSeries = onOpenSeries,
                    onResume = onResume,
                    onOpenSearch = onOpenSearch,
                    hasSources = hasSources,
                    isSyncing = isSyncing,
                    isTelevision = isTelevision,
                )
                Tab.LIBRARY -> LibraryScreen(onPlay = onPlayDownload, onPlayRecording = onPlayRecording)
            }
    }

    // A phone held upright: no room for a side rail next to the content, so the tabs move to a
    // bar along the bottom and Search / profile / Settings to a slim bar along the top.
    // The remote's Search key (and its mic key, where the system passes it on) opens Search already
    // listening. Taken on release so the press cannot also land on the Search screen. (#32)
    val searchKeys = Modifier.onPreviewKeyEvent { event ->
        if (!isCurrentDestination || !VoiceSearch.isVoiceSearchKey(event.nativeKeyEvent.keyCode)) {
            return@onPreviewKeyEvent false
        }
        if (event.type == KeyEventType.KeyUp) onOpenVoiceSearch()
        true
    }

    if (isCompactWidth()) {
        Column(Modifier.fillMaxSize().then(searchKeys)) {
            CompactTopBar(
                title = stringResource(tab.labelRes),
                activeProfileName = activeProfileName,
                onOpenSearch = onOpenSearch,
                onOpenProfiles = onOpenProfiles,
                onOpenSettings = onOpenSettings,
            )
            Box(Modifier.weight(1f).fillMaxWidth()) { tabContent() }
            StatusBar()
            CompactTabBar(tabs = visibleTabs, current = tab, onSelect = { tab = it })
        }
        return
    }

    // The rail sits beside the content and pushes it, rather than floating over it. The Live TV
    // screen has its own category rail down its left edge, and an overlaying menu would land on top
    // of it and leave a sliver poking out — so they live side by side and never collide.
    // Phones in landscape and tablets draw edge to edge: keep clear of the navigation bar and any
    // camera cutout at the sides and bottom here, and of the status bar above the content below.
    // A TV reports no insets, so nothing moves there.
    val navRailExit = remember { NavRailExit() }
    CompositionLocalProvider(LocalNavRailExit provides navRailExit) {
    Column(Modifier.fillMaxSize().then(searchKeys).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
      Row(Modifier.weight(1f).fillMaxWidth()) {
        NavRail(
            tabs = visibleTabs,
            current = tab,
            onSelect = { tab = it },
            onOpenSearch = onOpenSearch,
            onOpenSettings = onOpenSettings,
            onOpenProfiles = onOpenProfiles,
            activeProfileName = activeProfileName,
        )

        Box(Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) { tabContent() }
      }
      StatusBar()
    }
    }
}

/**
 * A slim line along the bottom that says what the app is doing in the background — loading
 * channels, building the guide, loading movies — so a slow moment on a big provider reads as work
 * in progress, not a frozen screen. Invisible when there's nothing to report.
 */
@Composable
private fun StatusBar() {
    val message by StatusBus.message.collectAsState()
    val progress by StatusBus.progress.collectAsState()
    val text = message ?: return
    val p = progress
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (p == null) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Text(
                    "${(p * 100).toInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (p != null) {
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { p },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** The portrait top bar: which tab you are on, and the three things the rail keeps at its foot. */
@Composable
private fun CompactTopBar(
    title: String,
    activeProfileName: String,
    onOpenSearch: () -> Unit,
    onOpenProfiles: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_opentv_logo),
            contentDescription = "OpenTV",
            modifier = Modifier.size(28.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onOpenSearch) {
            Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.nav_search))
        }
        IconButton(onClick = onOpenProfiles) {
            Icon(Icons.Filled.Person, contentDescription = activeProfileName)
        }
        IconButton(onClick = onOpenSettings) {
            Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.nav_settings))
        }
    }
}

/** The portrait tab bar: the same tabs as the rail, as icon-over-label buttons along the bottom. */
@Composable
private fun CompactTabBar(tabs: List<Tab>, current: Tab, onSelect: (Tab) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        tabs.forEach { t ->
            val selected = t == current
            val tint = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelect(t) }
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(t.icon, contentDescription = null, tint = tint)
                Spacer(Modifier.height(2.dp))
                Text(
                    stringResource(t.labelRes),
                    style = MaterialTheme.typography.labelMedium,
                    color = tint,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun NavRail(
    tabs: List<Tab>,
    current: Tab,
    onSelect: (Tab) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProfiles: () -> Unit,
    activeProfileName: String,
    modifier: Modifier = Modifier,
) {
    // Expand whenever focus is anywhere inside the rail; collapse back to icons when it leaves.
    var expanded by remember { mutableStateOf(false) }
    val width by animateDpAsState(
        targetValue = if (expanded) RAIL_EXPANDED else RAIL_COLLAPSED,
        label = "railWidth",
    )
    val railScroll = rememberScrollState()
    // A phone on its side is only about 360dp tall. At the usual spacing the logo and the three
    // items pinned to the bottom use nearly all of that and the tabs are left a sliver, so on a
    // short screen everything is packed tighter to give the tabs room.
    val short = LocalConfiguration.current.screenHeightDp < SHORT_HEIGHT_DP
    val itemPadding = if (short) 8.dp else 12.dp

    Column(
        modifier
            .width(width)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface)
            .focusGroup()
            .onFocusChanged { expanded = it.hasFocus }
            // Keep the rail clear of the screen edges. The system-bar inset covers phones/tablets;
            // the larger bottom margin covers TV overscan, which the system reports nothing for.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .padding(top = if (short) 4.dp else 16.dp, bottom = if (short) 8.dp else 32.dp)
            // The rail scrolls: with the Library tab added, a short screen, a large system font or
            // TV overscan can push the list past the bottom, and a plain Column just clips whatever
            // overflows — which is exactly how the bottom-pinned Settings item went missing. Scrolling
            // means focusing Settings (d-pad down) always brings it into view.
            .verticalScroll(railScroll),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Brand: the logo mark alone when collapsed, the mark + "OpenTV" wordmark when open. The
        // name stays on purpose — it's what people search for.
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = if (short) 2.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_opentv_logo),
                contentDescription = "OpenTV",
                modifier = Modifier.size(if (short) 28.dp else 34.dp),
            )
            if (expanded) {
                Spacer(Modifier.width(12.dp))
                Text(
                    "OpenTV",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!short) Spacer(Modifier.height(8.dp))

        // The tabs scroll when the screen is short; the actions at the bottom stay put. A
        // phone in landscape is 411dp tall and the rail wants more than that, so without this
        // the last item — Settings — falls off the bottom of the screen. Reaching the
        // settings matters more than seeing every tab at once.
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEach { t ->
                RailItem(t.icon, stringResource(t.labelRes), expanded, current == t, itemPadding) { onSelect(t) }
            }
        }

        // A gap before the utility items. Not weight(1f) — weight can't be measured inside a
        // vertical scroll, and it was the mechanism that let Settings overflow off-screen.
        Spacer(Modifier.height(if (short) 4.dp else 24.dp))

        RailItem(Icons.Filled.Search, stringResource(R.string.nav_search), expanded, false, itemPadding, onOpenSearch)
        RailItem(Icons.Filled.Person, activeProfileName, expanded, false, itemPadding, onOpenProfiles)
        RailItem(Icons.Filled.Settings, stringResource(R.string.nav_settings), expanded, false, itemPadding, onOpenSettings)
    }
}

@Composable
private fun RailItem(
    icon: ImageVector,
    label: String,
    expanded: Boolean,
    selected: Boolean,
    verticalPadding: Dp,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val exit = LocalNavRailExit.current
    // Read when RIGHT is pressed, so it follows whatever the screen beside the rail says then.
    val exitRight = Modifier.focusProperties { exit.right?.let { right = it() } }
    val bg = when {
        focused -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.surfaceVariant
        else -> MaterialTheme.colorScheme.surface
    }
    val tint = if (focused) MaterialTheme.colorScheme.onPrimary
    else if (selected) MaterialTheme.colorScheme.onSurface
    else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            // Focusable, or the rail is decoration on a television: a clickable row is not a
            // focus target, so the arrows walked past every tab and Search and Settings could
            // not be reached at all.
            // On both focus targets: clickable's own, and the explicit focusable below it.
            .then(exitRight)
            .clickable(onClick = onClick)
            .then(exitRight)
            .focusable()
            .padding(horizontal = 14.dp, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = label, tint = tint)
        if (expanded) {
            Spacer(Modifier.width(14.dp))
            Text(
                label,
                style = MaterialTheme.typography.titleMedium,
                color = tint,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
