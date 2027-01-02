/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import android.os.Build
import androidx.compose.animation.core.animateDpAsState
import app.opentv.data.antenna.isAntenna
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import app.opentv.ui.isCompactWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import android.content.Intent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.ui.window.Dialog
import app.opentv.R
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import app.opentv.core.AppSettings
import app.opentv.core.GuideFit
import app.opentv.core.ServiceLocator
import app.opentv.core.SizePercent
import app.opentv.core.findActivity
import app.opentv.core.requestIgnoreBatteryOptimizations
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.shownName
import app.opentv.player.ExternalPlayer
import app.opentv.reminders.Reminders
import app.opentv.sports.SportEvent
import app.opentv.sports.SportShowing
import app.opentv.ui.reminders.rememberNotificationPermissionAsker
import app.opentv.player.PlaybackQueue
import app.opentv.recording.RecordingGuard
import app.opentv.player.LivePlaybackSession
import app.opentv.player.liveRequest
import app.opentv.ui.ChannelsViewModel
import app.opentv.ui.RecordingBackgroundDialog
import app.opentv.ui.RecordingBackgroundPrompt
import app.opentv.ui.KeepInView
import app.opentv.ui.LazyListDpadFocus
import app.opentv.ui.LocalNavRailNeighbour
import app.opentv.ui.isTowardsStart
import app.opentv.ui.ownedDpadItem
import app.opentv.ui.ownedDpadSteps
import app.opentv.ui.sports.SportsPage
import app.opentv.ui.sports.playerQueue
import app.opentv.ui.theme.OwnHighlight
import coil3.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * What is open on top of the guide: its boxes, its menus and its questions. One object for all of them, and
 * not a variable each: [HomeScreen] is long, and a debug build of a function that needs more than 256
 * registers crashes as the app starts.
 */
@Stable
private class OnTopOfTheGuide {
    /** The programme the user pressed OK on in the grid — drives the per-programme record menu. */
    var recordTarget by mutableStateOf<ProgrammeTarget?>(null)

    /** The event that menu is open for, if the Sports page has opened it. */
    var sportsEvent by mutableStateOf<SportEvent?>(null)

    /** The channel whose OK menu (Watch / Record / Schedule) is open. */
    var channelMenu by mutableStateOf<ChannelsViewModel.Row?>(null)

    /**
     * A held Select opens the dialog before release. While true, the dialog consumes that same
     * press's repeats and key-up so its initially focused Watch action cannot activate itself.
     */
    var guardChannelMenuSelectUntilRelease by mutableStateOf(false)
    var channelMenuReleaseJob: Job? = null

    /** Guide corrections opened from that menu: move the channel's guide times, or pick its guide. */
    var offsetDialogChannel by mutableStateOf<Channel?>(null)
    var mappingDialogChannel by mutableStateOf<Channel?>(null)

    /** A channel that would cut a recording short, until somebody has said what matters more. */
    var pendingLiveChannel by mutableStateOf<Channel?>(null)
    var pendingInApp = false

    /**
     * First time the user records or schedules while OpenTV isn't exempt from battery optimisation,
     * offer the exemption so the capture survives standby. Once per session; never blocks recording.
     */
    var showBackgroundPrompt by mutableStateOf(false)

    /** A favourite, or a channel being recorded, is hidden only after this asks first. */
    var hideConfirm by mutableStateOf<ChannelsViewModel.Row?>(null)
}

/**
 * Live TV: a category rail on the left, the channel list on the right.
 *
 * The rail is vertical because provider category lists run to dozens of entries and a
 * horizontal chip row hides all but the first few — on a d-pad, anything you cannot see
 * you cannot reach. Favourites and All are pinned at the top.
 *
 * The list shows what is on *now* and *next* against every channel. That doubles as a
 * permanent, glanceable health indicator for the guide: when the EPG stops updating, these
 * lines say so honestly instead of going quietly stale.
 */
@Composable
fun HomeScreen(
    isTelevision: Boolean,
    hasSources: Boolean,
    isSyncing: Boolean,
    onPlayChannel: (Channel) -> Unit,
    onAddSource: () -> Unit,
    onProviderSetup: () -> Unit,
    onRefresh: () -> Unit,
    onPlayCatchup: (mediaKey: String, url: String, title: String, ua: String) -> Unit = { _, _, _, _ -> },
    loadError: String? = null,
    viewModel: ChannelsViewModel = viewModel(),
) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val settings = remember { graph.settings }
    val previewSetting by settings.guideVideo.collectAsState()
    // A phone held upright gets a single-column layout: categories as a strip of chips, channels
    // as a list, tap to watch. No preview pane there — it has nowhere to go, and a preview is a
    // second stream a phone on mobile data should not be opening unasked.
    val compact = isCompactWidth()
    val previewEnabled = previewSetting && !compact
    val liveSession = remember { graph.livePlaybackSession }
    // Reached by Back from full screen: Back here then leaves the app rather than going
    // straight back to full screen, which made the two an endless loop on a remote (#108).
    val cameBackFromPlayer = remember { liveSession.consumeBackedOutOfPlayer() }
    val previewMode by settings.guidePreviewMode.collectAsState()
    val channelLayout by settings.channelLayout.collectAsState()
    val guideIndicators by settings.guideIndicators.collectAsState()
    val descriptionFirst by settings.guideDescriptionFirst.collectAsState()
    // Not to be mixed up with [compact]: this is for wide screens, and a phone held upright stays as it is.
    val compactGuide = settings.compactGuide.collectAsState().value && !compact

    val categories by viewModel.visibleCategoryGroups.collectAsState()
    val rows by viewModel.rows.collectAsState()
    val selectedCategory by viewModel.selectedCategory.collectAsState()
    val favouritesOnly by viewModel.favouritesOnly.collectAsState()
    val allSources by viewModel.sources.collectAsState()
    // A provider without a place here gets no chip: one that is switched off, or a server without channels.
    val sources by viewModel.liveSources.collectAsState()
    val selectedSource by viewModel.selectedSource.collectAsState()
    val windowStart by viewModel.windowStartMillis.collectAsState()
    // How many days ahead the guide is scrolled (0 = live now). Drives the ‹ Today › nav.
    val guideDayOffset by viewModel.guideDayOffset.collectAsState()
    val channelsPresent = channelPresence(selectedSource, isSyncing, viewModel::channelsPresent)
    val nothingHere by viewModel.nothingHere.collectAsState()

    // The highlight is where the d-pad is in the grid. The preview stream is selected separately:
    // by default it remains on the last full-screen channel, with focus-following available as a
    // setting for viewers who prefer the old browse-to-preview behaviour.
    var highlightedRow by remember { mutableStateOf<ChannelsViewModel.Row?>(null) }
    // The programme block the d-pad is on, so the detail pane follows it along the row (#105).
    // Null while focus is on a channel cell: the pane then shows what is on now.
    var focusedProgramme by remember { mutableStateOf<GuideInfoPolicy.FocusedProgramme?>(null) }
    var currentChannelId by remember { mutableLongStateOf(settings.lastChannelId) }
    var pendingGuideReturnSelection by remember { mutableStateOf(true) }
    // Starts spent: nothing has been watched yet, so the opening list is not to be reset.
    var returnFilterResetAttempted by remember { mutableStateOf(true) }
    var guideFocusTargetKey by remember { mutableStateOf<Any?>(null) }
    var guideFocusRequestId by remember { mutableIntStateOf(0) }
    // The screen's clock, for drawing: the real time at each tick, and it only ticks on the minute
    // boundary (and on resume). It is the only clock the guide reads, so rows given a time that
    // only moves once a minute can be skipped on every d-pad press in between (issue #2).
    // Decisions that need the time to the second (what can be recorded now, what is still to
    // come) read the wall clock themselves.
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Recording from the guide: what's capturing now, and a scope to kick a capture off.
    // Null until the database has said.
    val recordingsUnderWay by graph.recordingRepository.observeActive().collectAsState(initial = null)
    val activeRecordings = recordingsUnderWay.orEmpty()
    // Settings → Recordings can switch the whole feature off; every Record action below asks.
    val recordingEnabled by settings.recordingEnabled.collectAsState()
    val recordScope = rememberCoroutineScope()
    val onTop = remember { OnTopOfTheGuide() }
    // On a phone, with "Show the description first": the channel whose row is open. Another list opens with none.
    var openRowKey by remember(selectedCategory, favouritesOnly, selectedSource) { mutableStateOf<Any?>(null) }
    // Booking a reminder is when to ask for notifications: the viewer has just said they want one.
    val askNotifications = rememberNotificationPermissionAsker()
    fun armChannelMenuSelectGuard() {
        onTop.channelMenuReleaseJob?.cancel()
        onTop.channelMenuReleaseJob = null
        onTop.guardChannelMenuSelectUntilRelease = true
    }
    fun releaseChannelMenuSelectGuardAfterEventTail() {
        onTop.channelMenuReleaseJob?.cancel()
        onTop.channelMenuReleaseJob = recordScope.launch {
            // Compose can synthesize the focused row's click immediately after key-up. Keep every
            // menu action inert until that tail of the original held press has drained.
            delay(CHANNEL_MENU_RELEASE_TAIL_MILLIS)
            onTop.guardChannelMenuSelectUntilRelease = false
            onTop.channelMenuReleaseJob = null
        }
    }
    fun clearChannelMenuSelectGuard() {
        onTop.channelMenuReleaseJob?.cancel()
        onTop.channelMenuReleaseJob = null
        onTop.guardChannelMenuSelectUntilRelease = false
    }

    // The Sports page is an entry of the category rail that takes the guide's place. It is there as long
    // as the guide has any sport.
    val sportsOffered by graph.sports.offered.collectAsState()
    var sportsOpen by rememberSaveable { mutableStateOf(false) }
    // Back from the player, the remote goes straight to the page. Opened from the rail, the page waits
    // for RIGHT, as the guide does.
    var sportsTakesFocus by remember { mutableStateOf(sportsOpen) }
    // What the page had on now when something was opened.
    var sportsOnNow by remember { mutableStateOf<List<SportEvent>>(emptyList()) }

    // Moves the highlight off the row first: once it has left the list the guide would fall back to
    // its first row, and the viewer would lose their place.
    fun hideRow(row: ChannelsViewModel.Row) {
        val neighbour = rowToFocusAfterHide(rows.map { it.key }, row.key)
            ?.let { key -> rows.firstOrNull { it.key == key } }
        if (neighbour != null) {
            highlightedRow = neighbour
            guideFocusTargetKey = neighbour.key
            guideFocusRequestId++
        }
        viewModel.setRowHidden(row, true)
        val name = row.primary.shownName
        // The rail's own label, so the message names the category the viewer can see there: the
        // provider's raw name (e.g. "4K UHD 3840P" shown as "3840P") would not match anything on
        // screen. Source and id together, because two providers can reuse a category id.
        val categoryKey = AppSettings.categoryKey(row.primary.sourceId, row.primary.categoryId)
        val railLabel = categories.firstOrNull { categoryKey in it.categoryKeys }?.label
        recordScope.launch {
            val category = railLabel ?: graph.catalogRepository.liveCategories()
                .firstOrNull { it.sourceId == row.primary.sourceId && it.id == row.primary.categoryId }
                ?.name
            val message = when {
                // From Android 12 on, only two lines of a message are shown, and where to find the channel stands last.
                neighbour == null || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    context.getString(R.string.guide_channel_hidden_last, name)
                category == null -> context.getString(R.string.guide_channel_hidden_no_category, name, neighbour.primary.shownName)
                else -> context.getString(R.string.guide_channel_hidden, name, category, neighbour.primary.shownName)
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    fun promptBackgroundIfNeeded() {
        if (RecordingBackgroundPrompt.shouldShow(context)) {
            RecordingBackgroundPrompt.markShown()
            onTop.showBackgroundPrompt = true
        }
    }

    // ---- Category rail collapse (Change 2) ---------------------------------------------------
    // The rail is full-width while focus is on it, then slides shut once focus moves into the
    // guide (onFocusRow) so the grid gets the whole width. Pressing d-pad LEFT from the guide's
    // leftmost (channel) column slides it back and drops focus on the selected category.
    var railExpanded by remember { mutableStateOf(!sportsOpen) }
    // Only a remote can bring a collapsed rail back (LEFT from the guide). On a touch screen there's
    // nothing to tap, so there the rail always stays open.
    val railWidth by animateDpAsState(
        targetValue = if (railExpanded || !isTelevision) GuideFit.CATEGORY_RAIL_DP.dp else 0.dp,
        label = "railWidth",
    )
    val railFocusRequester = remember { FocusRequester() }
    val railListState = rememberLazyListState()
    // The rail moves its own focus on UP/DOWN (see ownedDpadSteps): a big provider has hundreds of
    // categories, and Compose's own search could lay out every one of them inside one key press.
    val railDpad = remember { LazyListDpadFocus() }
    val railScope = rememberCoroutineScope()
    var railHasFocus by remember { mutableStateOf(false) }
    // Set when LEFT reopens the rail. It remains true until the rail confirms that one of its
    // entries owns focus, so another LEFT cannot escape to the app-wide navigation rail while the
    // width animation or a busy guide frame is still in progress.
    var pendingRailFocus by remember { mutableStateOf(false) }
    val railFocusCategoryKey = remember(selectedCategory, categories) {
        selectedCategory?.takeIf { selected -> categories.any { it.key == selected } }
    }
    val selectedRailIndex = remember(sources, favouritesOnly, railFocusCategoryKey, categories, sportsOpen, sportsOffered) {
        val providerPrefix = if (sources.size > 1) sources.size + 3 else 0
        val allChannels = providerPrefix + if (sportsOffered) 2 else 1
        when {
            sportsOpen -> providerPrefix + 1
            favouritesOnly -> providerPrefix
            railFocusCategoryKey == null -> allChannels
            else -> {
                val categoryIndex = categories.indexOfFirst { it.key == railFocusCategoryKey }
                allChannels + 1 + categoryIndex
            }
        }
    }
    LaunchedEffect(pendingRailFocus, selectedRailIndex) {
        while (pendingRailFocus && !railHasFocus) {
            // The selected category can be outside the lazy rail's composed viewport. Bring it
            // into composition first, then retry focus after layout until the rail confirms it.
            runCatching { railListState.scrollToItem(selectedRailIndex) }
            delay(RAIL_FOCUS_RETRY_MILLIS)
            runCatching { railFocusRequester.requestFocus() }
            delay(RAIL_FOCUS_RETRY_MILLIS)
        }
        if (railHasFocus) pendingRailFocus = false
    }

    val directionRepeatGate = remember { GuideDirectionRepeatGate() }
    val layoutDirection = LocalLayoutDirection.current

    // ---- Explicit d-pad routes into the guide ------------------------------------------------
    // Left to Compose's spatial search, RIGHT from the category rail and DOWN from the preview
    // pane's buttons went to whatever was nearest on screen: the day arrows (where OK then jumped
    // the guide to Tomorrow), the Watch card, or the side rail's Movies. These routes send them to
    // the highlighted channel's row instead, or the first row on screen (GuideEntryPolicy).
    val guideEntry = remember { GuideEntryFocus() }
    val previewTopBar = remember { FocusRequester() }
    // On every category-rail entry. While the rail is shut (width 0) its entries are not
    // focusable either, so LEFT from the preview pane reaches the side rail instead of an entry
    // nobody can see; LEFT from the guide's channel column reopens the rail first, as before.
    val railRightIntoGuide = Modifier.focusProperties {
        end = guideEntry.target()
        canFocus = railExpanded || !isTelevision
    }
    val previewDownIntoGuide = Modifier.focusProperties { down = guideEntry.target() }
    // The app's side rail is beside the guide whenever the category rail is shut: RIGHT from it
    // goes to the guide too. With the category rail open, RIGHT reaches the category rail as before.
    val navRail = LocalNavRailNeighbour.current
    val categoryRailShowing by rememberUpdatedState(!compact && (railExpanded || !isTelevision))
    DisposableEffect(navRail, guideEntry) {
        val right: () -> FocusRequester = {
            if (categoryRailShowing) FocusRequester.Default else guideEntry.target()
        }
        navRail.right = right
        onDispose { if (navRail.right === right) navRail.right = null }
    }
    // In the compact guide the side rail comes and goes with the category rail. That one always stays
    // on a touch screen, where a button on it has the side rail come and go.
    var navRailAsked by remember { mutableStateOf(false) }
    val navRailHidden = compactGuide && !(if (isTelevision) railExpanded else navRailAsked)
    DisposableEffect(navRail, navRailHidden) {
        navRail.hidden = navRailHidden
        onDispose { navRail.hidden = false }
    }

    // If the currently selected category gets hidden in settings, return to All Channels.
    LaunchedEffect(categories, selectedCategory) {
        if (selectedCategory != null && categories.isNotEmpty() && categories.none { it.key == selectedCategory }) {
            viewModel.selectCategory(null)
        }
    }

    // Returning from full-screen playback selects and focuses the row that contains the channel
    // just watched. If a category/provider filter hides it, return once to All channels so the
    // promised target is actually available. Later EPG refreshes preserve normal browsing focus.
    LaunchedEffect(
        rows,
        pendingGuideReturnSelection,
        currentChannelId,
        selectedSource,
        selectedCategory,
        favouritesOnly,
        sportsOpen,
    ) {
        if (rows.isEmpty() || sportsOpen) return@LaunchedEffect
        if (pendingGuideReturnSelection) {
            val currentIndex = GuidePreviewPolicy.returningRowIndex(
                currentChannelId = currentChannelId,
                // Another copy may have stepped in, out of another category: then the one it was chosen by.
                chosenChannelId = settings.lastChosenId,
                rowChannelIds = rows.map { row ->
                    buildSet {
                        add(row.primary.id)
                        row.variants.forEach { add(it.id) }
                    }
                },
            )
            val filterActive = selectedSource != null || selectedCategory != null || favouritesOnly
            if (currentChannelId > 0L && currentIndex == null && filterActive && !returnFilterResetAttempted) {
                returnFilterResetAttempted = true
                viewModel.selectSource(null, preferredChannel = currentChannelId)
                return@LaunchedEffect
            }
            val target = currentIndex?.let(rows::get)
                ?: rows.firstOrNull { it.key == highlightedRow?.key }
                ?: rows.firstOrNull()
            highlightedRow = target
            pendingGuideReturnSelection = false
            // A slow first load must not take the remote back from somebody on the way to Settings.
            // OK on Live TV in the menu does lead in here.
            if (!cameBackFromPlayer && navRail.leadsAway) return@LaunchedEffect
            target?.let {
                railExpanded = false
                guideFocusTargetKey = it.key
                guideFocusRequestId++
            }
        } else {
            highlightedRow = rows.firstOrNull { it.key == highlightedRow?.key } ?: rows.firstOrNull()
        }
    }

    /** Back to the guide as it was left: with the remote [intoGuide], or where it is in the rail. */
    fun closeSports(intoGuide: Boolean) {
        if (!sportsOpen) return
        sportsOpen = false
        // The guide keeps its category, even if the channel watched last isn't in it.
        returnFilterResetAttempted = true
        pendingGuideReturnSelection = intoGuide
    }
    LaunchedEffect(sportsOffered) { if (!sportsOffered) closeSports(intoGuide = true) }
    BackHandler(enabled = sportsOpen) { closeSports(intoGuide = true) }

    // The highlighted row is what the info pane, the channel menu and "Record what's on now" read:
    // keep its programmes loaded even when a long guide has scrolled it out of the loaded pages.
    LaunchedEffect(highlightedRow?.key) { viewModel.setGuidePinnedRow(highlightedRow?.key) }

    // ---- Live preview player -----------------------------------------------------------------
    // The guide and full-screen destination share this controller. Only the PlayerView changes,
    // so returning to the current channel can retain its decoder, media item and buffered data.
    val previewController = liveSession.controller
    // Turning a phone on its side rebuilds this screen in its wide layout, and opening a channel
    // turns the phone: the guide is then rebuilt behind the player. Where nobody can see it, it has
    // to leave the shared player alone, or it stops the channel that has just been opened.
    val lifecycleOwner = LocalLifecycleOwner.current
    var screenResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(Unit) {
        if (screenResumed) {
            liveSession.attach(LivePlaybackSession.Surface.GUIDE)
            previewController.disableText()
        }
        onDispose {
            liveSession.detach(LivePlaybackSession.Surface.GUIDE)
        }
    }

    // Watching a live channel while a recording runs on the same line opens a second stream on it,
    // which cuts the recording and can get a single-connection account banned. So every jump to
    // full-screen live is funnelled through [requestLive]: where that would happen it asks first.
    val recordedSources = remember(recordingsUnderWay) { recordingsUnderWay?.mapTo(HashSet()) { it.sourceId } }
    val recordingGuard = remember(recordedSources, allSources) { RecordingGuard(recordedSources.orEmpty(), allSources) }
    val externalDefault by settings.externalPlayerDefault.collectAsState()
    // inApp = true forces OpenTV's own player even when the "external player" setting is on (the
    // menu's "Watch in OpenTV"). Otherwise the setting decides.
    fun startLive(channel: Channel, inApp: Boolean = false) {
        if (externalDefault && !inApp && !channel.isAntenna) {
            liveSession.stop()
            recordScope.launch { ExternalPlayer.play(context, channel, chooser = false) }
            return
        }
        PlaybackQueue.items = if (sportsOpen) {
            playerQueue(sportsOnNow, channel, System.currentTimeMillis())
        } else {
            rows.map { PlaybackQueue.Item(it.primary.id, it.shownName, it.primary.logoUrl, it.primary.channelNumber, it.primary.isAntenna) }
        }
        // Chosen in this list, even if it has been on already after another choice.
        if (PlaybackQueue.indexOf(PlaybackQueue.items, channel.id) >= 0) settings.lastChosenId = channel.id
        // A station opens on the radio's screen, with a stream of its own.
        if (!channel.radio) liveSession.prepareHandoff(LivePlaybackSession.Surface.PLAYER)
        onPlayChannel(channel)
    }
    fun requestLive(channel: Channel, inApp: Boolean = false) {
        onTop.pendingInApp = inApp
        if (recordingGuard.cutShortBy(channel.sourceId).isNotEmpty()) onTop.pendingLiveChannel = channel else startLive(channel, inApp)
    }

    /** The programme dialog for [event] as [showing] has it, which the Sports page opens where the guide would. */
    fun askAboutEvent(event: SportEvent, showing: SportShowing) {
        recordScope.launch {
            val programmes = graph.epgRepository.upcoming(showing.guideId, System.currentTimeMillis(), limit = 500)
            val programme = programmes.firstOrNull { it.startUtcMillis == showing.startMillis }
                // The guide may have been replaced since the page was read, or the event may be weeks away.
                ?: Programme(
                    feedId = 0,
                    epgChannelId = showing.guideId,
                    startUtcMillis = showing.startMillis,
                    endUtcMillis = showing.endMillis,
                    title = event.title,
                    description = event.about,
                )
            onTop.sportsEvent = event
            onTop.recordTarget = ProgrammeTarget(ChannelsViewModel.Row(showing.channel, showing.copies, null, null, programmes), programme)
        }
    }

    // Bumped on every resume. A pause and resume can land in the same frame (another app's window
    // flashing over the guide), which leaves screenResumed looking unchanged — but the pause has
    // already stopped the shared player, so the preview must be started again.
    var resumeCount by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    liveSession.attach(LivePlaybackSession.Surface.GUIDE)
                    previewController.disableText()
                    // PlayerScreen writes this before playback begins. Re-read it every time the
                    // guide returns so Back restores that channel in both the preview and focus.
                    // Only a channel watched since the guide was last on screen may reset the
                    // filter to reveal it. At launch, or back from Settings, the list the guide is
                    // on (Favourites, a category) stays put.
                    returnFilterResetAttempted = settings.lastChannelId == currentChannelId
                    currentChannelId = settings.lastChannelId
                    pendingGuideReturnSelection = true
                    screenResumed = true
                    resumeCount++
                }
                Lifecycle.Event.ON_PAUSE -> {
                    screenResumed = false
                    liveSession.detach(LivePlaybackSession.Surface.GUIDE)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Advance "now" on each minute boundary so progress bars and the live block move without
    // leaving the screen. Restarted on every resume, so coming back from the player, another app
    // or standby shows the right time at once instead of up to a minute late.
    LaunchedEffect(resumeCount) {
        while (true) {
            val wall = System.currentTimeMillis()
            nowMillis = wall
            viewModel.tick()
            delay(GuideClock.millisUntilNextMinute(wall))
        }
    }

    // The radio plays on behind the guide, and a preview would be a second stream and end it.
    val radioOn by remember { graph.radio.state.map { it != null } }
        .collectAsState(initial = graph.radio.state.value != null)

    // While the picture is on a television, a preview would be a second stream from a provider that may
    // allow only one, and with sound it would stop the music on this device.
    val casting by remember { graph.castManager.state.map { graph.castManager.activeDevice != null } }
        .collectAsState(initial = graph.castManager.activeDevice != null)

    // Hold the screen awake while the guide's live preview is playing — otherwise the box's
    // screensaver fires while you're browsing with a channel running in the preview pane.
    app.opentv.core.KeepScreenAwake(enabled = previewEnabled && screenResumed && !radioOn && !casting && !sportsOpen)

    // By default the preview returns to the channel that was playing full-screen and stays there
    // while focus moves through the guide. The alternate setting follows the highlighted channel;
    // only that mode is debounced so holding a direction doesn't re-tune every step.
    // While a recording runs on the channel's own line there is no preview: even muted it is a
    // second stream, which fights the recording and risks a provider ban.
    var previewGivesWay by remember { mutableStateOf(false) }
    val highlightedChannel = highlightedRow?.primary
    // The channel last on was a radio station. With no picture to come back to, the preview follows
    // the highlight until something has been watched again.
    var currentIsStation by remember(currentChannelId) { mutableStateOf(false) }
    val previewFollows = if (currentIsStation) AppSettings.GuidePreviewMode.HIGHLIGHTED_CHANNEL else previewMode
    val previewChannelId = GuidePreviewPolicy.channelId(
        mode = previewFollows,
        currentChannelId = currentChannelId,
        highlightedChannelId = highlightedChannel?.id,
    )
    // A radio station has no picture to preview: the pane shows its logo.
    var antennaPreview by remember { mutableStateOf<Channel?>(null) }
    var stationInPreview by remember { mutableStateOf(false) }
    val previewVisible = previewEnabled && !previewGivesWay && !radioOn && !casting && !stationInPreview
    LaunchedEffect(
        currentChannelId,
        previewChannelId,
        previewEnabled,
        screenResumed,
        resumeCount,
        recordedSources,
        radioOn,
        casting,
        sportsOpen,
    ) {
        antennaPreview = null
        if (!screenResumed) return@LaunchedEffect
        // The Sports page has no preview pane.
        val noPreview = !previewEnabled || radioOn || casting || sportsOpen
        // At once, before anything is looked up: the account may allow one stream, and something else wants it.
        if (noPreview || previewChannelId == null) liveSession.stop()
        // The channel that was last on may be in a category that has been hidden behind the PIN again since.
        // Then it is as if nothing had been watched yet.
        val current = if (settings.pinIsSet.value) graph.catalogRepository.channel(currentChannelId) else null
        if (current != null && graph.catalogRepository.isBehindPin(current)) {
            liveSession.stop()
            currentChannelId = 0L
            return@LaunchedEffect
        }
        if (noPreview || previewChannelId == null) return@LaunchedEffect
        // Back from a recording that is still under way, a preview now would cut it before anything is known of it.
        if (recordedSources == null) return@LaunchedEffect
        val channel = if (previewChannelId == highlightedChannel?.id) {
            highlightedChannel
        } else {
            graph.catalogRepository.channel(previewChannelId)
        } ?: highlightedChannel ?: run {
            liveSession.stop()
            return@LaunchedEffect
        }
        previewGivesWay = recordingGuard.sharedWith(channel.sourceId).isNotEmpty()
        stationInPreview = channel.radio
        if (channel.radio && previewChannelId == currentChannelId) currentIsStation = true
        if (previewGivesWay || channel.radio) {
            liveSession.stop()
            return@LaunchedEffect
        }
        // A PIN-locked channel (issue #126) is not previewed; previewing another locks the last
        // unlocked one again, as tuning it in the player would.
        settings.noteTuned(channel.id)
        if (settings.needsPin(channel)) {
            liveSession.stop()
            return@LaunchedEffect
        }
        if (channel.isAntenna) {
            liveSession.stop()
            if (previewFollows == AppSettings.GuidePreviewMode.HIGHLIGHTED_CHANNEL) {
                delay(settings.previewDelayMillis.value.toLong())
            }
            antennaPreview = channel
            return@LaunchedEffect
        }
        val source = graph.sourceRepository.byId(channel.sourceId)
        // Following the highlight waits for it to rest — the viewer's own preview delay — so
        // scrolling past twenty channels opens one stream, not twenty.
        val followHighlight = previewFollows == AppSettings.GuidePreviewMode.HIGHLIGHTED_CHANNEL
        liveSession.play(
            graph.catalogRepository.liveRequest(channel, source, title = channel.shownName, decoder = settings.decoderFor(channel)),
            debounce = followHighlight,
            debounceMillis = if (followHighlight) settings.previewDelayMillis.value.toLong() else null,
        )
    }

    // Not while the radio is on: Back would put it off for a picture nobody asked for.
    val guideBackEnabled = !radioOn && GuideBackPolicy.resumesChannel(
        currentChannelId = currentChannelId,
        overlayOpen = onTop.channelMenu != null ||
            onTop.recordTarget != null ||
            onTop.pendingLiveChannel != null ||
            onTop.showBackgroundPrompt,
        cameBackFromPlayer = cameBackFromPlayer,
    )
    fun returnToCurrentChannel() {
        val visibleChannel = rows.asSequence()
            .flatMap { sequenceOf(it.primary) + it.variants.asSequence() }
            .firstOrNull { it.id == currentChannelId }
        if (visibleChannel != null) {
            requestLive(visibleChannel)
        } else {
            recordScope.launch {
                graph.catalogRepository.channel(currentChannelId)
                    ?.takeUnless { graph.catalogRepository.isBehindPin(it) }
                    ?.let(::requestLive)
            }
        }
    }

    Row(
        Modifier
            .fillMaxSize()
            // The app shell normally treats Back on Live TV as an exit request. Consume both
            // event halves here and navigate on key-up so guide Back resumes the last watched
            // channel without leaking into either MainScreen or the newly-opened PlayerScreen.
            .onPreviewKeyEvent { event ->
                val verticalDirection = when (event.key) {
                    Key.DirectionUp -> GuideDirectionRepeatGate.Direction.UP
                    Key.DirectionDown -> GuideDirectionRepeatGate.Direction.DOWN
                    else -> null
                }
                when {
                    // Consume both halves of LEFT while the inner rail is taking focus. This is
                    // the containment boundary that prevents fallback focus search from reaching
                    // MainScreen's OpenTV / Live TV / Recordings rail.
                    pendingRailFocus && event.key.isTowardsStart(layoutDirection) -> true
                    sportsOpen && (event.key == Key.Back || event.key == Key.Escape) -> {
                        if (event.type == KeyEventType.KeyUp) closeSports(intoGuide = true)
                        true
                    }
                    guideBackEnabled && (event.key == Key.Back || event.key == Key.Escape) -> {
                        if (event.type == KeyEventType.KeyUp) returnToCurrentChannel()
                        true
                    }
                    event.type == KeyEventType.KeyDown && verticalDirection != null &&
                        directionRepeatGate.shouldConsume(
                            direction = verticalDirection,
                            eventTimeMillis = event.nativeKeyEvent.eventTime,
                        ) -> true
                    // A release ends this run of repeats. The next tap can arrive within
                    // the repeat interval on remotes that send short presses.
                    event.type == KeyEventType.KeyUp && verticalDirection != null -> {
                        directionRepeatGate.reset()
                        false
                    }
                    event.type == KeyEventType.KeyDown && verticalDirection == null -> {
                        directionRepeatGate.reset()
                        false
                    }
                    else -> false
                }
            },
    ) {

        // ---- Category rail -----------------------------------------------------------------
        // Width animates to 0 while focus is in the guide (see onFocusRow) so the grid gets the
        // whole screen; d-pad LEFT from the guide's channel column slides it back (onExitLeft…).
        if (!compact) Column(
            Modifier
                .width(railWidth)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.surface)
                // Always as wide as it gets inside: on its way out of sight it slides past the edge, as the
                // side menu does. In no width at all the heading took a line for every letter. In a language
                // where it is long that was the whole height, and a list without any room crashes as soon as
                // something in it takes the focus.
                .clipToBounds()
                .wrapContentWidth(Alignment.End, unbounded = true)
                .width(GuideFit.CATEGORY_RAIL_DP.dp)
                .focusGroup()
                .onFocusChanged {
                    railHasFocus = it.hasFocus
                    if (it.hasFocus) pendingRailFocus = false
                }
                .padding(vertical = 16.dp),
        ) {
            RailHeading(onSideMenu = if (compactGuide && !isTelevision) ({ navRailAsked = !navRailAsked }) else null)
            Spacer(Modifier.height(12.dp))
            // The top "Search channels" bar was removed — Search now lives in the global nav rail.

            // Item indices, for the rail's own d-pad steps. With more than one provider the list
            // opens with a header (0), "All" (1), one entry per provider and a spacer; the header
            // and spacer never take focus. Then Favourites, Sports if there is any, All channels, and
            // the categories.
            val providerPrefix = if (sources.size > 1) sources.size + 3 else 0
            val allChannelsIndex = providerPrefix + if (sportsOffered) 2 else 1
            LazyColumn(
                state = railListState,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.ownedDpadSteps(railListState, railDpad, railScope) { index ->
                    providerPrefix == 0 || (index != 0 && index != providerPrefix - 1)
                },
            ) {
                // Provider switch — only when there's more than one source. Lets the user keep
                // several playlists and flip between them (cardiodoc's request); "All" folds them.
                if (sources.size > 1) {
                    item(key = "provider-header") {
                        Text(
                            stringResource(R.string.channels_manager_source_header),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                    item(key = "provider-all") {
                        RailEntry(
                            label = stringResource(R.string.channels_manager_all_sources),
                            selected = selectedSource == null,
                            onClick = {
                                closeSports(intoGuide = false)
                                viewModel.selectSource(null)
                            },
                            modifier = Modifier
                                .containRailVerticalFocus(blockUp = true)
                                .ownedDpadItem(railDpad, 1)
                                .then(railRightIntoGuide),
                        )
                    }
                    itemsIndexed(sources, key = { _, source -> "src-${source.id}" }) { index, source ->
                        RailEntry(
                            label = source.name,
                            selected = selectedSource == source.id,
                            onClick = {
                                closeSports(intoGuide = false)
                                viewModel.selectSource(source.id)
                            },
                            modifier = Modifier.ownedDpadItem(railDpad, 2 + index).then(railRightIntoGuide),
                        )
                    }
                    item(key = "provider-divider") { Spacer(Modifier.height(10.dp)) }
                }
                // The currently-selected entry carries the rail's FocusRequester, so reopening the
                // rail (d-pad LEFT in the guide) lands focus straight back on the current category.
                item(key = FAVOURITES_KEY) {
                    val favouritesSelected = favouritesOnly && !sportsOpen
                    RailEntry(
                        label = stringResource(R.string.guide_favourites),
                        selected = favouritesSelected,
                        onClick = {
                            closeSports(intoGuide = false)
                            viewModel.selectFavourites()
                        },
                        modifier = Modifier
                            .containRailVerticalFocus(blockUp = sources.size <= 1)
                            .ownedDpadItem(railDpad, providerPrefix)
                            .then(railRightIntoGuide)
                            .then(
                                if (favouritesSelected) Modifier.focusRequester(railFocusRequester)
                                else Modifier,
                            ),
                    )
                }
                if (sportsOffered) item(key = SPORTS_KEY) {
                    RailEntry(
                        label = stringResource(R.string.sports_title),
                        selected = sportsOpen,
                        icon = Icons.Filled.EmojiEvents,
                        onClick = { sportsOpen = true },
                        modifier = Modifier
                            .ownedDpadItem(railDpad, providerPrefix + 1)
                            .then(railRightIntoGuide)
                            .then(
                                if (sportsOpen) Modifier.focusRequester(railFocusRequester)
                                else Modifier,
                            ),
                    )
                }
                item(key = ALL_CHANNELS_KEY) {
                    val allSelected = !favouritesOnly && !sportsOpen && selectedCategory == null
                    val allReceivesFocus = !favouritesOnly && !sportsOpen && railFocusCategoryKey == null
                    RailEntry(
                        label = stringResource(R.string.guide_all_channels),
                        selected = allSelected,
                        onClick = {
                            closeSports(intoGuide = false)
                            viewModel.selectCategory(null)
                        },
                        modifier = Modifier
                            .containRailVerticalFocus(blockDown = categories.isEmpty())
                            .ownedDpadItem(railDpad, allChannelsIndex)
                            .then(railRightIntoGuide)
                            .then(
                                if (allReceivesFocus) Modifier.focusRequester(railFocusRequester)
                                else Modifier,
                            ),
                    )
                }
                itemsIndexed(categories, key = { _, group -> group.key }) { index, group ->
                    val groupSelected = !favouritesOnly && !sportsOpen && selectedCategory == group.key
                    RailEntry(
                        label = group.label,
                        selected = groupSelected,
                        onClick = {
                            closeSports(intoGuide = false)
                            viewModel.selectCategory(group.key)
                        },
                        // Long-press (hold OK on a remote) switches the whole category off, to
                        // declutter ones you never watch. Back on via Channel manager or the phone.
                        onLongClick = {
                            viewModel.setCategoryOff(group, true)
                            // The focused entry is about to disappear; keep focus in the rail.
                            pendingRailFocus = true
                            Toast.makeText(
                                context,
                                context.getString(R.string.guide_category_hidden_toast, group.label),
                                Toast.LENGTH_LONG,
                            ).show()
                        },
                        modifier = Modifier
                            .containRailVerticalFocus(blockDown = group.key == categories.lastOrNull()?.key)
                            .ownedDpadItem(railDpad, allChannelsIndex + 1 + index)
                            .then(railRightIntoGuide)
                            .then(
                                if (!favouritesOnly && !sportsOpen && group.key == railFocusCategoryKey) {
                                    Modifier.focusRequester(railFocusRequester)
                                } else {
                                    Modifier
                                },
                            ),
                    )
                }
            }
        }

        // LEFT from the leftmost element of the guide or the Sports page reopens the rail (consumed
        // only when it was hidden).
        val onExitLeftChannel: () -> Boolean = {
            if (!railHasFocus) {
                railExpanded = true
                pendingRailFocus = true
                true
            } else {
                false
            }
        }

        // ---- Preview + guide ---------------------------------------------------------------
        Column(Modifier.weight(1f)) {
            if (compact) {
                CompactCategoryBar(
                    sources = sources,
                    selectedSource = selectedSource,
                    onSelectSource = {
                        closeSports(intoGuide = false)
                        viewModel.selectSource(it)
                    },
                    categories = categories,
                    favouritesOnly = favouritesOnly,
                    selectedCategory = selectedCategory,
                    onFavourites = {
                        closeSports(intoGuide = false)
                        viewModel.selectFavourites()
                    },
                    onCategory = {
                        closeSports(intoGuide = false)
                        viewModel.selectCategory(it)
                    },
                    sportsOffered = sportsOffered,
                    sportsOpen = sportsOpen,
                    onSports = { sportsOpen = true },
                )
            }
            if (sportsOpen) {
                SportsPage(
                    sourceId = selectedSource,
                    nowMillis = nowMillis,
                    compact = compact,
                    isTelevision = isTelevision,
                    takesFocus = sportsTakesFocus,
                    entryFocus = guideEntry,
                    onFocus = {
                        railExpanded = false
                        pendingRailFocus = false
                        sportsTakesFocus = false
                    },
                    onExitLeft = onExitLeftChannel,
                    onWatch = { channel, onNow ->
                        sportsOnNow = onNow
                        requestLive(channel)
                    },
                    onAsk = { event, showing, onNow ->
                        sportsOnNow = onNow
                        askAboutEvent(event, showing)
                    },
                )
            } else if (rows.isEmpty()) {
                when {
                    favouritesOnly -> NoFavouritesState()
                    // There are channels, only none in what is selected.
                    nothingHere && channelsPresent == true && !isSyncing -> NoChannelsHere()
                    // Work genuinely in progress: a sync is running, the catalogue check hasn't
                    // returned yet, or channels ARE on disk and the guide is still building. A
                    // large provider takes a while, and showing "No channels" during it reads as
                    // failure — which is how someone concludes an app is broken thirty seconds
                    // after installing it.
                    isSyncing || channelsPresent == null || channelsPresent == true -> LoadingState(isSyncing)
                    // Nothing is syncing and the catalogue is confirmed empty. With a provider
                    // configured, the last load failed or returned nothing — surface a clear error
                    // with Retry and a way back to setup instead of spinning forever.
                    // Every provider has been switched off in Settings → Providers: say so, rather than
                    // reporting a failed load.
                    hasSources && allSources.isNotEmpty() && allSources.none { it.enabled } -> ChannelsErrorState(
                        onRetry = onRefresh,
                        onEditProvider = onProviderSetup,
                        allSwitchedOff = true,
                    )
                    hasSources -> ChannelsErrorState(onRetry = onRefresh, onEditProvider = onProviderSetup, reason = loadError)
                    else -> EmptyState(onAddSource)
                }
            } else {
                // Hand the player the list you're browsing so it can zap channel up/down.
                fun goFullscreen(channel: Channel) = requestLive(channel)

                // Record the highlighted channel's now-programme (bounded to its end), or stop it
                // if it's already recording. Powers the preview pane's quick record dot.
                fun recordSelected() {
                    val row = highlightedRow ?: return
                    val active = activeRecordings.firstOrNull { it.channelId == row.primary.id }
                    if (active != null) {
                        graph.recordingEngine.stop(active.id)
                        Toast.makeText(context, context.getString(R.string.rec_recording_stopped), Toast.LENGTH_SHORT).show()
                    } else {
                        recordScope.launch { graph.recordingEngine.startChannel(row.primary, row.now) }
                        Toast.makeText(context, context.getString(R.string.rec_recording_started_see_tab, row.primary.shownName), Toast.LENGTH_LONG).show()
                        promptBackgroundIfNeeded()
                    }
                }

                val dayLabel = when (guideDayOffset) {
                    0 -> stringResource(R.string.guide_today)
                    1 -> stringResource(R.string.guide_tomorrow)
                    else -> remember(windowStart) {
                        SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(windowStart))
                    }
                }
                if (!compact) GuidePreview(
                    row = highlightedRow,
                    nowMillis = nowMillis,
                    onWatch = {
                        recordScope.launch {
                            val channel = if (previewVisible && previewChannelId != null) {
                                graph.catalogRepository.channel(previewChannelId)
                                    ?.takeUnless { graph.catalogRepository.isBehindPin(it) }
                            } else {
                                highlightedChannel
                            }
                            (channel ?: highlightedChannel)?.let(::goFullscreen)
                        }
                    },
                    onRefresh = onRefresh,
                    onAddSource = onAddSource,
                    antennaPreview = antennaPreview.takeIf { previewVisible && screenResumed },
                    previewPlayer = if (previewVisible && screenResumed) previewController.player else null,
                    isRecording = highlightedRow?.primary?.id?.let { id ->
                        activeRecordings.any { it.channelId == id }
                    } == true,
                    recordingEnabled = recordingEnabled && highlightedChannel?.isAntenna != true,
                    onRecord = { recordSelected() },
                    dayLabel = dayLabel,
                    canGoPrevDay = guideDayOffset > 0,
                    onPrevDay = { viewModel.nudgeGuideDay(-1) },
                    onNextDay = { viewModel.nudgeGuideDay(1) },
                    focusedProgramme = focusedProgramme,
                    controlModifier = previewDownIntoGuide,
                    topBarFocusRequester = previewTopBar,
                    compactGuide = compactGuide,
                )
                // Shared by both layouts: focus follows the highlight and collapses the rail.
                val onFocusChannel: (ChannelsViewModel.Row) -> Unit = {
                    highlightedRow = it
                    focusedProgramme = null
                    railExpanded = false
                    pendingRailFocus = false
                }
                // A short OK watches immediately, and so does a tap, unless the viewer wants the description first.
                val onOkChannel: (ChannelsViewModel.Row) -> Unit = { row ->
                    val programme = GuideInfoPolicy.atTheMoment(row, System.currentTimeMillis()).shown
                    val action = GuideChoicePolicy.ok(
                        descriptionFirst = descriptionFirst,
                        boxOpen = onTop.recordTarget != null,
                        knowsProgramme = programme != null,
                    )
                    if (action == GuideChoicePolicy.Action.DESCRIBE && programme != null) {
                        onTop.recordTarget = ProgrammeTarget(row, programme, watchFirst = true)
                    } else {
                        onTop.recordTarget = null
                        requestLive(row.primary)
                    }
                }
                val onTapChannel: (ChannelsViewModel.Row) -> Unit = { row ->
                    val described = highlightedRow?.key == row.key && focusedProgramme == null
                    when (GuideChoicePolicy.tap(descriptionFirst, described)) {
                        GuideChoicePolicy.Action.PLAY -> requestLive(row.primary)
                        // The pane goes by the highlight, which a finger doesn't move by itself.
                        GuideChoicePolicy.Action.DESCRIBE -> {
                            highlightedRow = row
                            focusedProgramme = null
                        }
                    }
                }
                val onOpenChannelMenu: (ChannelsViewModel.Row) -> Unit = { row ->
                    // Not on top of a dialog: that one has the end of this press, and it was a short one.
                    if (onTop.recordTarget == null) {
                        armChannelMenuSelectGuard()
                        onTop.channelMenu = row
                    }
                }
                // The guide has its own size on top of the interface size. Applied as density so
                // rows, cells and text all move together.
                val guideScale = SizePercent.factor(settings.guideScalePercent.collectAsState().value)
                val outerDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(
                        density = outerDensity.density * guideScale,
                        fontScale = outerDensity.fontScale,
                    ),
                ) {
                    val appearance by settings.guideAppearance.collectAsState()
                    val channelNumbers by settings.channelNumbers.collectAsState()
                    val guideGoesRound by settings.guideGoesRound.collectAsState()
                    // With the remote's Menu key, OK isn't being held: there is nothing for the menu to wait
                    // out, and waiting for OK to be let go of would leave it shut to the remote (issue #173).
                    val onMenuKeyChannel: (ChannelsViewModel.Row) -> Unit = { row ->
                        if (onTop.recordTarget == null) onTop.channelMenu = row
                    }
                    if (compact) {
                        // Touch: a tap watches, a long press opens the same menu OK does on a remote. There is no
                        // pane here for a description, so that opens in the channel's own row.
                        ChannelList(
                            rows = rows,
                            selectedKey = null,
                            openKey = openRowKey,
                            onSelectRow = { row ->
                                when (GuideChoicePolicy.tap(descriptionFirst, described = openRowKey == row.key)) {
                                    GuideChoicePolicy.Action.PLAY -> goFullscreen(row.primary)
                                    GuideChoicePolicy.Action.DESCRIBE -> openRowKey = row.key
                                }
                            },
                            onLongPressRow = { row -> onTop.channelMenu = row },
                            onOpenRowOptions = { row -> onTop.channelMenu = row },
                            onRowOptionsRelease = {},
                            showNumbers = channelNumbers,
                            onFocusRow = {
                                highlightedRow = it
                                focusedProgramme = null
                            },
                            nowMillis = nowMillis,
                            showIndicators = guideIndicators,
                            appearance = appearance,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                            onViewport = viewModel::setGuideViewport,
                        )
                    } else if (channelLayout == AppSettings.ChannelLayout.LIST) {
                        ChannelList(
                            rows = rows,
                            selectedKey = highlightedRow?.key,
                            focusRequestKey = guideFocusTargetKey,
                            focusRequestId = guideFocusRequestId,
                            onSelectRow = onOkChannel,
                            onTapRow = onTapChannel,
                            onOpenRowOptions = onOpenChannelMenu,
                            onMenuKeyRow = onMenuKeyChannel,
                            showNumbers = channelNumbers,
                            goesRound = guideGoesRound,
                            onRowOptionsRelease = {
                                releaseChannelMenuSelectGuardAfterEventTail()
                            },
                            onFocusRow = onFocusChannel,
                            nowMillis = nowMillis,
                            onExitLeftFromChannel = onExitLeftChannel,
                            showIndicators = guideIndicators,
                            appearance = appearance,
                            compactGuide = compactGuide,
                            modifier = Modifier.weight(1f).padding(start = 12.dp, end = 12.dp),
                            entryFocus = guideEntry,
                            upExit = previewTopBar,
                            onViewport = viewModel::setGuideViewport,
                        )
                    } else {
                        GuideGrid(
                            rows = rows,
                            windowStartMillis = windowStart,
                            nowMillis = nowMillis,
                            dayOffset = guideDayOffset,
                            selectedKey = highlightedRow?.key,
                            focusRequestKey = guideFocusTargetKey,
                            focusRequestId = guideFocusRequestId,
                            // Hold OK for Watch/external/record options. Programme blocks keep their
                            // separate record/schedule action dialog.
                            onSelectRow = onOkChannel,
                            onTapRow = onTapChannel,
                            onOpenRowOptions = onOpenChannelMenu,
                            onMenuKeyRow = onMenuKeyChannel,
                            showNumbers = channelNumbers,
                            goesRound = guideGoesRound,
                            onRowOptionsRelease = {
                                releaseChannelMenuSelectGuardAfterEventTail()
                            },
                            onFocusRow = onFocusChannel,
                            onProgramme = { row, programme -> onTop.recordTarget = ProgrammeTarget(row, programme) },
                            // A programme block is in its channel's row: the row is highlighted (the
                            // preview follows it in that mode) and the pane describes the programme.
                            onFocusProgramme = { row, programme ->
                                onFocusChannel(row)
                                focusedProgramme = GuideInfoPolicy.FocusedProgramme(row.key, programme.startUtcMillis)
                            },
                            onExitLeftFromChannel = onExitLeftChannel,
                            showIndicators = guideIndicators,
                            appearance = appearance,
                            compactGuide = compactGuide,
                            entryFocus = guideEntry,
                            upExit = previewTopBar,
                            modifier = Modifier.weight(1f).padding(start = 12.dp, end = 12.dp),
                            onViewport = viewModel::setGuideViewport,
                        )
                    }
                }
            }
        }
    }

    // The record menu for a programme picked in the grid.
    onTop.recordTarget?.let { (targetRow, programme, watchFirst) ->
        val channel = targetRow.primary
        val canRecord = recordingEnabled && !channel.isAntenna
        // Which quality actually gets recorded. Defaults to the best variant, but the user can pick
        // (Sky Q's "record HD or SD"). Each variant channel carries its own stream URL, so the pick
        // flows straight through to the capture. Only surfaced when the channel has more than one.
        var chosenVariant by remember(targetRow.primary.id) { mutableStateOf(targetRow.primary) }
        // Which provider records it, when this channel exists on more than one. Recording from a
        // second provider's account is what lets you keep watching on the first — the only real way
        // around a single-connection provider (something even TiviMate can't do).
        var sourceOptions by remember(channel.id) { mutableStateOf<List<Channel>>(emptyList()) }
        LaunchedEffect(channel.id) { sourceOptions = graph.catalogRepository.recordSourceOptions(channel) }
        val multiSource = sourceOptions.size > 1
        LaunchedEffect(sourceOptions) {
            if (sourceOptions.size > 1) {
                chosenVariant = sourceOptions.firstOrNull { it.sourceId == channel.sourceId } ?: sourceOptions.first()
            }
        }
        // The real time, not the drawing clock: a programme that began seconds ago is live now.
        // Re-read when the dialog opens and on each tick, so it stays right while it is open.
        val decisionNow = remember(programme, nowMillis) { System.currentTimeMillis() }
        val liveNow = decisionNow in programme.startUtcMillis until programme.endUtcMillis
        val recordingThis = activeRecordings.firstOrNull { it.channelId == channel.id }
        Dialog(onDismissRequest = { onTop.recordTarget = null }) {
            ProgrammeBox(
                title = programme.title,
                line = "${formatTime(programme.startUtcMillis)}–${formatTime(programme.endUtcMillis)}   ${channel.shownName}",
                description = programme.description,
            ) {
                val watchChannel = @Composable {
                    RecordActionRow(stringResource(R.string.guide_watch_channel), primary = watchFirst) {
                        onTop.recordTarget = null
                        requestLive(channel)
                    }
                }
                if (watchFirst) watchChannel()

                // From the Sports page: one event can be on several channels.
                val showings = if (sportsOpen) onTop.sportsEvent?.showings.orEmpty() else emptyList()
                if (showings.size > 1) {
                    Text(
                        stringResource(R.string.sports_channel),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        showings.forEach { showing ->
                            QualityChip(
                                label = showing.name,
                                selected = showing.channel.id == channel.id,
                                onClick = { onTop.sportsEvent?.let { askAboutEvent(it, showing) } },
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }

                // The provider and quality pickers only steer a recording, so they go with it.
                if (canRecord && multiSource) {
                    // Record from which provider — keeps the other account free to watch on.
                    Text(
                        stringResource(R.string.rec_record_from),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    ProgrammeBoxChoices {
                        sourceOptions.forEach { opt ->
                            QualityChip(
                                label = sources.firstOrNull { it.id == opt.sourceId }?.name
                                    ?: stringResource(R.string.rec_source_unknown),
                                selected = opt.id == chosenVariant.id,
                                onClick = { chosenVariant = opt },
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                } else if (canRecord && targetRow.variants.size > 1) {
                    Text(
                        stringResource(R.string.rec_quality_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    ProgrammeBoxChoices {
                        targetRow.variants.forEach { variant ->
                            QualityChip(
                                label = variant.qualityLabel.ifBlank { stringResource(R.string.rec_quality_sd) },
                                selected = variant.id == chosenVariant.id,
                                onClick = { chosenVariant = variant },
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }

                val isPast = programme.endUtcMillis <= decisionNow
                val action = RecordActionPolicy.programmeAction(
                    recordingEnabled = canRecord,
                    liveNow = liveNow,
                    recordingThis = recordingThis != null,
                    isPast = isPast,
                    hasCatchup = channel.tvArchive,
                )
                when (action) {
                    RecordActionPolicy.ProgrammeAction.STOP_RECORDING -> RecordActionRow(stringResource(R.string.rec_stop_recording), primary = !watchFirst) {
                        recordingThis?.let { graph.recordingEngine.stop(it.id) }
                        Toast.makeText(context, context.getString(R.string.rec_recording_stopped), Toast.LENGTH_SHORT).show()
                        onTop.recordTarget = null
                    }
                    RecordActionPolicy.ProgrammeAction.RECORD_NOW -> RecordActionRow(stringResource(R.string.rec_record_now), primary = !watchFirst) {
                        recordScope.launch { graph.recordingEngine.startChannel(chosenVariant, programme) }
                        Toast.makeText(context, context.getString(R.string.rec_recording_channel, channel.shownName), Toast.LENGTH_LONG).show()
                        promptBackgroundIfNeeded()
                        onTop.recordTarget = null
                    }
                    // A finished programme on a catch-up channel plays back from the archive.
                    RecordActionPolicy.ProgrammeAction.WATCH_FROM_START -> RecordActionRow(stringResource(R.string.guide_watch_from_start), primary = true) {
                        recordScope.launch {
                            // The archive of a PIN-locked channel is as locked as the channel (#126).
                            if (settings.needsPin(channel)) {
                                Toast.makeText(context, context.getString(R.string.channel_locked_elsewhere), Toast.LENGTH_LONG).show()
                                return@launch
                            }
                            val source = graph.sourceRepository.byId(channel.sourceId)
                            // Xtream builds the timeshift path from the login; an M3U playlist that
                            // describes its own catch-up supplies a template (see M3uCatchup).
                            val url = source?.let {
                                app.opentv.ui.catchupUrl(it, channel, programme, System.currentTimeMillis(), graph.xtreamApi)
                            }
                            if (source == null || url == null) {
                                Toast.makeText(context, context.getString(R.string.guide_catchup_link_failed), Toast.LENGTH_SHORT).show()
                            } else {
                                onPlayCatchup(
                                    "catchup:${channel.id}:${programme.startUtcMillis}",
                                    url,
                                    "${channel.shownName} — ${programme.title}",
                                    source.userAgent,
                                )
                            }
                        }
                        onTop.recordTarget = null
                    }
                    RecordActionPolicy.ProgrammeAction.SCHEDULE_RECORDING -> RecordActionRow(stringResource(R.string.rec_schedule_recording), primary = true) {
                        recordScope.launch { graph.recordingEngine.scheduleProgramme(chosenVariant, programme) }
                        Toast.makeText(context, context.getString(R.string.rec_scheduled_title, programme.title), Toast.LENGTH_LONG).show()
                        promptBackgroundIfNeeded()
                        onTop.recordTarget = null
                    }
                    null -> Unit
                }

                // Reminders — only for something that hasn't started yet.
                if (decisionNow < programme.startUtcMillis) {
                    var reminderSet by remember(channel.id, programme.startUtcMillis) {
                        mutableStateOf<Boolean?>(null)
                    }
                    LaunchedEffect(channel.id, programme.startUtcMillis) {
                        reminderSet =
                            graph.reminderRepository.forProgramme(channel.id, programme.startUtcMillis) != null
                    }
                    if (reminderSet == true) {
                        RecordActionRow(stringResource(R.string.guide_cancel_reminder)) {
                            recordScope.launch {
                                graph.reminderRepository.forProgramme(channel.id, programme.startUtcMillis)?.let {
                                    Reminders.cancel(context, it)
                                }
                            }
                            Toast.makeText(context, context.getString(R.string.guide_reminder_removed), Toast.LENGTH_SHORT).show()
                            onTop.recordTarget = null
                        }
                    } else {
                        RecordActionRow(stringResource(R.string.guide_remind_me)) {
                            recordScope.launch { Reminders.book(context, channel, programme, autoTune = false) }
                            askNotifications()
                            Toast.makeText(context, context.getString(R.string.guide_reminder_set, programme.title), Toast.LENGTH_LONG).show()
                            onTop.recordTarget = null
                        }
                        RecordActionRow(stringResource(R.string.guide_auto_switch)) {
                            recordScope.launch { Reminders.book(context, channel, programme, autoTune = true) }
                            askNotifications()
                            Toast.makeText(context, context.getString(R.string.guide_will_switch, channel.shownName), Toast.LENGTH_LONG).show()
                            onTop.recordTarget = null
                        }
                    }
                }
                if (RecordActionPolicy.offersSeriesLink(canRecord)) {
                    RecordActionRow(stringResource(R.string.rec_record_series)) {
                        recordScope.launch {
                            graph.recordingEngine.recordSeries(channel, programme, targetRow.programmes)
                        }
                        Toast.makeText(context, context.getString(R.string.rec_series_recording_set, programme.title), Toast.LENGTH_LONG).show()
                        promptBackgroundIfNeeded()
                        onTop.recordTarget = null
                    }
                    // The same time every day or week, whatever the guide calls it.
                    listOf(false to R.string.rec_record_daily, true to R.string.rec_record_weekly).forEach { (weekly, label) ->
                        RecordActionRow(stringResource(label)) {
                            recordScope.launch {
                                graph.recordingEngine.recordSlot(channel, programme, weekly, targetRow.programmes)
                            }
                            Toast.makeText(
                                context,
                                context.getString(if (weekly) R.string.rec_slot_set_weekly else R.string.rec_slot_set_daily, channel.shownName),
                                Toast.LENGTH_LONG,
                            ).show()
                            promptBackgroundIfNeeded()
                            onTop.recordTarget = null
                        }
                    }
                }
                if (!watchFirst) watchChannel()
                RecordActionRow(stringResource(R.string.common_cancel)) { onTop.recordTarget = null }
            }
        }
    }

    // Single-connection guard: confirm before opening a live stream that would fight a recording.
    onTop.pendingLiveChannel?.let { liveChannel ->
        val cutShort = recordingGuard.cutShortBy(liveChannel.sourceId)
        val recTitle = activeRecordings.firstOrNull { it.sourceId in cutShort }?.title.orEmpty()
        Dialog(onDismissRequest = { onTop.pendingLiveChannel = null }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 480.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(20.dp),
            ) {
                Text(
                    stringResource(R.string.rec_live_warn_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.rec_live_warn_body, recTitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                RecordActionRow(stringResource(R.string.rec_live_warn_watch)) {
                    onTop.pendingLiveChannel = null
                    activeRecordings.filter { it.sourceId in cutShort }.forEach { graph.recordingEngine.stop(it.id) }
                    startLive(liveChannel, onTop.pendingInApp)
                }
                RecordActionRow(stringResource(R.string.rec_live_warn_keep)) { onTop.pendingLiveChannel = null }
            }
        }
    }

    // The channel menu — opened by pressing OK on a channel. Watch, record what's on now, schedule
    // a later programme, or record the whole series. A plain vertical list, so it's reliable on any
    // remote — no fiddly timeline navigation needed.
    onTop.channelMenu?.let { menuRow ->
        val channel = menuRow.primary
        val canRecord = recordingEnabled && !channel.isAntenna
        val nowProg = menuRow.now
        val recordingThis = activeRecordings.firstOrNull { it.channelId == channel.id }
        // The real time, as in the record dialog: what has already started is not "upcoming".
        val menuNow = remember(menuRow, nowMillis) { System.currentTimeMillis() }
        val upcoming = menuRow.programmes.filter { it.startUtcMillis > menuNow }.take(8)
        val heldPressFocusRequester = remember(menuRow.key) { FocusRequester() }
        Dialog(
            onDismissRequest = {
                clearChannelMenuSelectGuard()
                onTop.channelMenu = null
            },
        ) {
            // The remote is on the first entry, as soon as the entries can be chosen: at once, or a moment
            // after a held OK has opened the menu. A finger needs no highlight, and gets none.
            val firstEntryFocusRequester = remember(menuRow.key) { FocusRequester() }
            LaunchedEffect(menuRow.key, onTop.guardChannelMenuSelectUntilRelease) {
                val target = if (onTop.guardChannelMenuSelectUntilRelease) heldPressFocusRequester else firstEntryFocusRequester
                runCatching { target.requestFocus() }
            }
            // Only a press of OK that begins in here chooses anything. The one that has opened the menu may
            // well go on: Android tells the guide that OK was let go of as soon as the menu is in front, and
            // sends the menu the rest of the press.
            var pressIsOurs by remember(menuRow.key) { mutableStateOf(false) }
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 480.dp)
                    .onPreviewKeyEvent { event ->
                        if (!event.key.isChannelMenuSelectKey()) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                            pressIsOurs = !onTop.guardChannelMenuSelectUntilRelease
                        }
                        val ours = pressIsOurs
                        if (event.type == KeyEventType.KeyUp) {
                            pressIsOurs = false
                            if (onTop.guardChannelMenuSelectUntilRelease) releaseChannelMenuSelectGuardAfterEventTail()
                        }
                        !ours
                    }
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(20.dp),
            ) {
                // Own the remainder of the held press. Action rows stay disabled until the release
                // guard drains. After that there is nothing here for the remote to get to.
                Box(
                    Modifier
                        .size(1.dp)
                        .focusRequester(heldPressFocusRequester)
                        .focusable(enabled = onTop.guardChannelMenuSelectUntilRelease),
                )
                Text(
                    channel.shownName,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                nowProg?.let {
                    Text(
                        stringResource(R.string.guide_now_title, it.title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // In Favourites the menu can reorder the list. It stays open while moving, so the
                // place is shown here: the list itself is behind the menu.
                val favouritePosition = if (favouritesOnly) rows.indexOfFirst { it.key == menuRow.key } else -1
                val canReorder = favouritePosition >= 0 && rows.size > 1
                if (canReorder) {
                    Text(
                        stringResource(R.string.guide_favourite_position, favouritePosition + 1, rows.size),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(14.dp))

                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    RecordActionRow(
                        stringResource(if (externalDefault) R.string.guide_watch_in_app else R.string.guide_watch),
                        Modifier.focusRequester(firstEntryFocusRequester),
                        blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                    ) {
                        onTop.channelMenu = null
                        requestLive(channel, inApp = true)
                    }
                    RecordActionRow(
                        stringResource(
                            if (channel.favourite) {
                                R.string.common_remove_favourite
                            } else {
                                R.string.common_favourite
                            },
                        ),
                        blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                    ) {
                        viewModel.toggleFavourite(menuRow)
                        onTop.channelMenu = null
                    }
                    if (canReorder) {
                        RecordActionRow(
                            stringResource(R.string.guide_favourite_move_up),
                            blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                        ) { viewModel.moveFavourite(menuRow, -1) }
                        RecordActionRow(
                            stringResource(R.string.guide_favourite_move_down),
                            blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                        ) { viewModel.moveFavourite(menuRow, 1) }
                        RecordActionRow(
                            stringResource(R.string.guide_favourite_move_top),
                            blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                        ) { viewModel.moveFavourite(menuRow, 0, toTop = true) }
                    }
                    if (!channel.isAntenna) RecordActionRow(
                        stringResource(R.string.guide_open_external),
                        blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                    ) {
                        onTop.channelMenu = null
                        recordScope.launch { ExternalPlayer.play(context, channel, chooser = true) }
                    }
                    RecordActionRow(
                        stringResource(R.string.guide_menu_offset),
                        blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                    ) {
                        onTop.channelMenu = null
                        onTop.offsetDialogChannel = channel
                    }
                    RecordActionRow(
                        stringResource(R.string.guide_menu_mapping),
                        blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                    ) {
                        onTop.channelMenu = null
                        onTop.mappingDialogChannel = channel
                    }
                    // Several channels at once. Not offered on a device that can only play one.
                    if (!channel.isAntenna && remember { app.opentv.multiview.MultiviewCapability.maxTiles(context) >= 2 }) {
                        RecordActionRow(
                            stringResource(R.string.mv_add_to_multiview),
                            blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                        ) {
                            onTop.channelMenu = null
                            app.opentv.multiview.MultiviewRequests.add(context, channel.id)
                        }
                    }
                    when (RecordActionPolicy.channelAction(canRecord, recordingThis != null)) {
                        RecordActionPolicy.ChannelAction.STOP_RECORDING -> RecordActionRow(
                            stringResource(R.string.rec_stop_recording),
                            blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                        ) {
                            recordingThis?.let { graph.recordingEngine.stop(it.id) }
                            Toast.makeText(context, context.getString(R.string.rec_recording_stopped), Toast.LENGTH_SHORT).show()
                            onTop.channelMenu = null
                        }
                        RecordActionPolicy.ChannelAction.RECORD_NOW -> RecordActionRow(
                            stringResource(R.string.guide_record_now_playing),
                            blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                        ) {
                            recordScope.launch { graph.recordingEngine.startChannel(channel, nowProg) }
                            Toast.makeText(context, context.getString(R.string.rec_recording_started_see_tab, channel.shownName), Toast.LENGTH_LONG).show()
                            promptBackgroundIfNeeded()
                            onTop.channelMenu = null
                        }
                        null -> Unit
                    }
                    if (nowProg != null && RecordActionPolicy.offersSeriesLink(canRecord)) {
                        RecordActionRow(
                            stringResource(R.string.rec_record_series_named, nowProg.title),
                            blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                        ) {
                            recordScope.launch {
                                graph.recordingEngine.recordSeries(channel, nowProg, menuRow.programmes)
                            }
                            Toast.makeText(context, context.getString(R.string.rec_series_recording_set, nowProg.title), Toast.LENGTH_LONG).show()
                            promptBackgroundIfNeeded()
                            onTop.channelMenu = null
                        }
                    }
                    RecordActionRow(
                        stringResource(R.string.guide_hide_channel),
                        blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                    ) {
                        onTop.channelMenu = null
                        if (channel.favourite || recordingThis != null) onTop.hideConfirm = menuRow else hideRow(menuRow)
                    }
                    if (upcoming.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            stringResource(R.string.guide_later_header),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        upcoming.forEach { programme ->
                            RecordActionRow(
                                "${formatTime(programme.startUtcMillis)}   ${programme.title}",
                                blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                            ) {
                                // Open the programme dialog so the choice is record, remind or auto-switch —
                                // not a surprise one-tap recording.
                                onTop.channelMenu = null
                                onTop.recordTarget = ProgrammeTarget(menuRow, programme)
                            }
                        }
                    }
                    RecordActionRow(
                        stringResource(R.string.common_cancel),
                        blockActivation = onTop.guardChannelMenuSelectUntilRelease,
                    ) { onTop.channelMenu = null }
                }
            }
        }
    }

    onTop.offsetDialogChannel?.let { GuideOffsetDialog(it) { onTop.offsetDialogChannel = null } }
    onTop.mappingDialogChannel?.let { GuideMappingDialog(it) { onTop.mappingDialogChannel = null } }
    onTop.hideConfirm?.let { row ->
        val channel = row.primary
        val recordingIt = activeRecordings.any { it.channelId == channel.id }
        val startFocus = remember(row.key) { FocusRequester() }
        Dialog(onDismissRequest = { onTop.hideConfirm = null }) {
            LaunchedEffect(row.key) { runCatching { startFocus.requestFocus() } }
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 440.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(20.dp),
            ) {
                // Focus starts on this inert box, not on an action, so a stray OK confirms nothing.
                Box(Modifier.size(1.dp).focusRequester(startFocus).focusable())
                Text(
                    stringResource(R.string.guide_hide_confirm_title, channel.shownName),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                if (channel.favourite) {
                    Text(
                        stringResource(R.string.guide_hide_confirm_favourite),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (recordingIt) {
                    Text(
                        stringResource(R.string.guide_hide_confirm_recording),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(14.dp))
                RecordActionRow(stringResource(R.string.common_cancel), primary = true) { onTop.hideConfirm = null }
                RecordActionRow(stringResource(R.string.guide_hide_confirm_action)) {
                    onTop.hideConfirm = null
                    hideRow(row)
                }
            }
        }
    }

    if (onTop.showBackgroundPrompt) {
        RecordingBackgroundDialog(
            onAllow = {
                onTop.showBackgroundPrompt = false
                context.requestIgnoreBatteryOptimizations()
            },
            onDismiss = { onTop.showBackgroundPrompt = false },
        )
    }
}

/** The page's name above the categories, with a button beside it where the side menu comes and goes by touch. */
@Composable
private fun RailHeading(onSideMenu: (() -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (onSideMenu != null) {
            IconButton(onClick = onSideMenu, Modifier.padding(start = 8.dp).size(40.dp)) {
                Icon(Icons.Filled.Menu, contentDescription = stringResource(R.string.guide_cd_side_menu))
            }
        }
        Text(
            stringResource(R.string.nav_live_tv),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = if (onSideMenu != null) 8.dp else 20.dp),
        )
    }
}

/** What the programme dialog is open for. [watchFirst]: by choosing the channel, so OK again plays it. */
private data class ProgrammeTarget(
    val row: ChannelsViewModel.Row,
    val programme: Programme,
    val watchFirst: Boolean = false,
)

private fun Key.isChannelMenuSelectKey(): Boolean =
    this == Key.DirectionCenter || this == Key.Enter || this == Key.NumPadEnter

private fun Modifier.containRailVerticalFocus(
    blockUp: Boolean = false,
    blockDown: Boolean = false,
): Modifier = onPreviewKeyEvent { event ->
    val direction = when (event.key) {
        Key.DirectionUp -> GuideDirectionRepeatGate.Direction.UP
        Key.DirectionDown -> GuideDirectionRepeatGate.Direction.DOWN
        else -> null
    }
    event.type == KeyEventType.KeyDown && direction != null &&
        GuideVerticalFocusBoundary.shouldConsume(blockUp, blockDown, direction)
}

/**
 * The category rail, laid on its side for a narrow screen: provider chips (only with more than
 * one provider) over a strip of Favourites / All channels / each category.
 */
@Composable
private fun CompactCategoryBar(
    sources: List<ChannelsViewModel.LiveSource>,
    selectedSource: Long?,
    onSelectSource: (Long?) -> Unit,
    categories: List<ChannelsViewModel.CategoryGroup>,
    favouritesOnly: Boolean,
    selectedCategory: String?,
    onFavourites: () -> Unit,
    onCategory: (String?) -> Unit,
    sportsOffered: Boolean,
    sportsOpen: Boolean,
    onSports: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        if (sources.size > 1) {
            val providers = rememberLazyListState()
            KeepInView(providers, if (selectedSource == null) 0 else sources.indexOfFirst { it.id == selectedSource } + 1)
            LazyRow(
                state = providers,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "src-all") {
                    QualityChip(stringResource(R.string.channels_manager_all_sources), selectedSource == null) {
                        onSelectSource(null)
                    }
                }
                items(sources, key = { "src-${it.id}" }) { source ->
                    QualityChip(source.name, selectedSource == source.id) { onSelectSource(source.id) }
                }
            }
        }
        val groups = rememberLazyListState()
        val allChannels = if (sportsOffered) 2 else 1
        KeepInView(
            groups,
            when {
                sportsOpen -> 1
                favouritesOnly -> 0
                selectedCategory == null -> allChannels
                else -> categories.indexOfFirst { it.key == selectedCategory }.let { if (it < 0) it else allChannels + 1 + it }
            },
        )
        LazyRow(
            state = groups,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = FAVOURITES_KEY) {
                QualityChip(stringResource(R.string.guide_favourites), favouritesOnly && !sportsOpen, onClick = onFavourites)
            }
            if (sportsOffered) item(key = SPORTS_KEY) {
                QualityChip(stringResource(R.string.sports_title), sportsOpen, icon = Icons.Filled.EmojiEvents, onClick = onSports)
            }
            item(key = ALL_CHANNELS_KEY) {
                val selected = !favouritesOnly && !sportsOpen && selectedCategory == null
                QualityChip(stringResource(R.string.guide_all_channels), selected) { onCategory(null) }
            }
            items(categories, key = { it.key }) { group ->
                val selected = !favouritesOnly && !sportsOpen && selectedCategory == group.key
                QualityChip(group.label, selected) { onCategory(group.key) }
            }
        }
    }
}

@Composable
internal fun RecordActionRow(
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    blockActivation: Boolean = false,
    onClick: () -> Unit,
) = OwnHighlight {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> MaterialTheme.colorScheme.primary
        primary -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val fg = when {
        focused -> MaterialTheme.colorScheme.onPrimary
        primary -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Text(
        label,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal,
        color = fg,
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(
                enabled = !blockActivation,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

/** A small focusable quality pill (FHD / HD / SD…) for the record dialog's "record HD or SD" choice. */
@Composable
internal fun QualityChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val fg = when {
        focused -> MaterialTheme.colorScheme.onPrimary
        selected -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) EntryIcon(icon, fg)
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = fg,
        )
    }
}

/** Tells an entry of the app's own from a provider's category of the same name. */
@Composable
private fun EntryIcon(icon: ImageVector, colour: Color) {
    Icon(icon, contentDescription = null, tint = colour, modifier = Modifier.padding(end = 6.dp).size(18.dp))
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun RailEntry(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    icon: ImageVector? = null,
) {
    val colour = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
    else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface,
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) EntryIcon(icon, colour)
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = colour,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ChannelRow(
    row: ChannelsViewModel.Row,
    isSelected: Boolean,
    onClick: () -> Unit,
    onToggleFavourite: () -> Unit,
) {
    val now = System.currentTimeMillis()
    val background =
        if (isSelected) MaterialTheme.colorScheme.surfaceVariant
        else MaterialTheme.colorScheme.background

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = row.primary.logoUrl,
            contentDescription = null,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(6.dp)),
        )
        Spacer(Modifier.width(14.dp))

        Column(Modifier.weight(1f)) {
            // Logo, name, guide — and nothing else. Quality is a playback decision;
            // its switch lives in the player, not as clutter on every row.
            Text(
                row.primary.shownName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = row.now?.let { "${formatTime(it.startUtcMillis)}  ${it.title}" }
                    // Honest rather than blank. A user who sees this on every channel knows
                    // the guide is the problem, not their provider.
                    ?: stringResource(R.string.guide_no_info),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            row.now?.let { programme ->
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { programme.progressAt(now) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                )
            }
            row.next?.let { next ->
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.guide_next_prefix, formatTime(next.startUtcMillis), next.title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        IconButton(onClick = onToggleFavourite) {
            Icon(
                imageVector = if (row.primary.favourite) Icons.Default.Star
                else Icons.Outlined.StarOutline,
                contentDescription = if (row.primary.favourite) stringResource(R.string.common_remove_favourite) else stringResource(R.string.common_favourite),
            )
        }
    }
}

// A pre-sync "empty" result can outlive the write. Discard the collector and its answer
// during sync and on provider changes. Null means the current query has yet to answer.
@Composable
internal fun channelPresence(source: Long?, syncing: Boolean, observe: (Long?) -> Flow<Boolean>): Boolean? {
    if (syncing) return null
    return key(source) {
        remember { observe(source) }.collectAsState(initial = null).value
    }
}

@Composable
private fun LoadingState(isSyncing: Boolean) {
    val s by app.opentv.core.StatusBus.message.collectAsState()
    val p by app.opentv.core.StatusBus.progress.collectAsState()
    val status = s
    val progress = p
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.widthIn(max = 460.dp),
        ) {
            if (progress == null) {
                CircularProgressIndicator()
            } else {
                Text(
                    "${(progress * 100).toInt()}%",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(20.dp))
            Text(stringResource(R.string.guide_loading_channels), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                when {
                    // Actively assembling — this is work in progress, not a failure.
                    status != null -> status
                    isSyncing -> stringResource(R.string.guide_fetching_desc)
                    // Channels are already on the device; the guide is being built from them.
                    // A big provider takes a moment (longer on this debug build) — not a failure.
                    else -> stringResource(R.string.guide_building_desc)
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (progress != null) {
                Spacer(Modifier.height(20.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                )
            }
        }
    }
}

@Composable
private fun NoFavouritesState() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.guide_no_favourites_title), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.guide_no_favourites_desc),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NoChannelsHere() {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(
            stringResource(R.string.channels_manager_empty_category),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Shown when a provider is configured but there are no channels to display and nothing is
 * syncing — i.e. the last catalogue load failed or came back empty. Replaces the endless
 * "Loading your channels" spinner with something the user can act on.
 */
@Composable
private fun ChannelsErrorState(
    onRetry: () -> Unit,
    onEditProvider: () -> Unit,
    allSwitchedOff: Boolean = false,
    reason: String? = null,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.widthIn(max = 460.dp),
        ) {
            Text(
                stringResource(if (allSwitchedOff) R.string.guide_providers_off_title else R.string.guide_load_failed_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(if (allSwitchedOff) R.string.guide_providers_off_desc else R.string.guide_load_failed_desc),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (reason != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    reason,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!allSwitchedOff) androidx.compose.material3.Button(onClick = onRetry) {
                    Text(stringResource(R.string.common_try_again))
                }
                androidx.compose.material3.OutlinedButton(onClick = onEditProvider) {
                    Text(stringResource(R.string.guide_edit_provider))
                }
            }
        }
    }
}

@Composable
private fun EmptyState(onAddSource: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.guide_no_channels_title), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.guide_add_provider_desc),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            androidx.compose.material3.Button(onClick = onAddSource) { Text(stringResource(R.string.guide_add_provider_button)) }
        }
    }
}

/** UTC in the database, device zone on screen. Converted here and nowhere else. */
private const val CHANNEL_MENU_RELEASE_TAIL_MILLIS = 300L
private const val RAIL_FOCUS_RETRY_MILLIS = 16L

// The fixed entries' places in the category list. A category's own key can be any word, "all" included.
private const val FAVOURITES_KEY = "opentv:favourites"
private const val SPORTS_KEY = "opentv:sports"
private const val ALL_CHANNELS_KEY = "opentv:all"

private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

private fun formatTime(utcMillis: Long): String = timeFormat.format(Date(utcMillis))
