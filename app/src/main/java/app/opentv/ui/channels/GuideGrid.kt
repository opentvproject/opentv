/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
@file:OptIn(ExperimentalFoundationApi::class)

package app.opentv.ui.channels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.SettingsInputAntenna
import app.opentv.data.antenna.isAntenna
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.core.GuideAppearance
import app.opentv.core.GuideFit
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.shownName
import app.opentv.diagnostics.DiagnosticsRepository
import app.opentv.diagnostics.StreamStrength
import app.opentv.diagnostics.StrengthGrade
import app.opentv.diagnostics.score
import app.opentv.ui.ChannelsViewModel
import app.opentv.ui.LazyListDpadFocus
import app.opentv.ui.boundedDpadSteps
import app.opentv.ui.isTowardsEnd
import app.opentv.ui.isTowardsStart
import app.opentv.ui.player.ZapPolicy
import app.opentv.ui.theme.OwnHighlight
import app.opentv.ui.ownedDpadItem
import coil3.compose.AsyncImage
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The programme guide: channels down the left, a scrolling time-line to the right, with
 * each programme drawn as a block whose width is its duration. This is the "grid" a TV guide
 * is supposed to be — you can see what is on now, what is next, and read across the evening.
 *
 * ## How it lays out without a custom Layout
 *
 * Every row and the time header share one [horizontalScroll] state, so scrolling any of them
 * scrolls all of them in lock-step and the columns stay time-aligned. Within a row, each block
 * sits at its own pixel offset from the window's start, at the chosen scale, inside a strip
 * as wide as the whole window; the offsets come from [GuideStrip.layout]. No measuring pass —
 * just fixed sizes and offsets, which is cheap enough for a lazy list of hundreds of channels
 * on a weak TV box — and blocks well off screen are not composed at all
 * ([GuideStrip.toCompose]).
 *
 * ## What makes a d-pad press cheap
 *
 * A press moves the highlight, which recomposes this grid; every row whose inputs did not change
 * is then skipped. So everything a row is given must be stable between presses: the time comes
 * in as [nowMillis] from the screen's minute clock (never read here), the strip span only changes
 * every quarter-screen of horizontal scroll (or when focus moves along that row), and each
 * row's strength is remembered.
 */
@Composable
fun GuideGrid(
    rows: List<ChannelsViewModel.Row>,
    windowStartMillis: Long,
    /** The time at the screen's last [GuideClock] tick: changes once a minute, on the minute. */
    nowMillis: Long,
    selectedKey: Any?,
    focusRequestKey: Any? = null,
    focusRequestId: Int = 0,
    onSelectRow: (ChannelsViewModel.Row) -> Unit,
    /** A tap on a channel, where that isn't the same as a remote's OK. */
    onTapRow: (ChannelsViewModel.Row) -> Unit = onSelectRow,
    onOpenRowOptions: (ChannelsViewModel.Row) -> Unit,
    /** The remote's Menu or Info key on a channel. Unlike a held OK, it leaves no press for the menu to wait out. */
    onMenuKeyRow: (ChannelsViewModel.Row) -> Unit = onOpenRowOptions,
    onRowOptionsRelease: () -> Unit,
    onFocusRow: (ChannelsViewModel.Row) -> Unit,
    onProgramme: (ChannelsViewModel.Row, Programme) -> Unit = { _, _ -> },
    /**
     * The d-pad landed on a programme block. The host shows that programme in the detail pane
     * (issue #105) and treats its row as the highlighted channel, as focusing the channel cell
     * does ([onFocusRow]).
     */
    onFocusProgramme: (ChannelsViewModel.Row, Programme) -> Unit = { _, _ -> },
    // Returns true if it handled the key (rail was hidden, so consume it); false to let normal
    // left-navigation carry focus into the already-visible rail.
    onExitLeftFromChannel: () -> Boolean = { false },
    dayOffset: Int = 0,
    /** Progress bars and strength marks; off in Settings for a lighter guide (issue #72). */
    showIndicators: Boolean = true,
    /** "Compact guide": lower rows with the text as big as ever. */
    compactGuide: Boolean = false,
    /** The time across the grid, and what of it is drawn. */
    appearance: GuideAppearance = GuideAppearance(),
    /** "Channel numbers": each channel's own, or its place in the list. See [ZapPolicy.label]. */
    showNumbers: Boolean = true,
    /** "Jump from the last channel to the first", and the other way round. See [wayRound]. */
    goesRound: Boolean = false,
    /** The way in from the rails and the preview pane: see [GuideEntryFocus]. */
    entryFocus: GuideEntryFocus? = null,
    /** Where UP from the first row goes (the preview pane's buttons). Null keeps UP closed there. */
    upExit: FocusRequester? = null,
    modifier: Modifier = Modifier,
    /** The rows on screen (first, last index), so a long guide loads only their programmes. */
    onViewport: (Int, Int) -> Unit = { _, _ -> },
) {
    val heights = GuideFit.heights(compactGuide)
    val scroll = rememberScrollState()
    val listState = rememberLazyListState()
    ReportViewport(listState, onViewport)
    val returnFocus = remember { FocusRequester() }
    var focusedRowKey by remember { mutableStateOf<Any?>(null) }
    // Keeps UP/DOWN to rows that are on screen (see boundedDpadSteps) on a guide of thousands.
    val dpad = remember { LazyListDpadFocus() }
    val dpadScope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val strength = if (showIndicators) rememberStrength().value else NO_STRENGTH
    // Which part of the strip to compose. derivedStateOf only signals when the snapped span
    // changes, and it is read inside each row's item scope, not here, so scrolling never
    // recomposes the grid itself. Until the strip has been measured, assume the screen's width.
    val screenWidthPx = LocalContext.current.resources.displayMetrics.widthPixels
    val stripSpan = remember(scroll, screenWidthPx) {
        derivedStateOf {
            GuideStrip.span(scroll.value, scroll.viewportSize.takeIf { it > 0 } ?: screenWidthPx)
        }
    }
    // Jumping to another day resets the horizontal scroll to that day's start; a within-day time
    // drift (dayOffset unchanged) leaves the user's scroll position untouched.
    androidx.compose.runtime.LaunchedEffect(dayOffset) { scroll.scrollTo(0) }
    androidx.compose.runtime.LaunchedEffect(focusRequestId, focusRequestKey) {
        val index = rows.indexOfFirst { it.key == focusRequestKey }
        if (focusRequestId > 0 && index >= 0) {
            listState.scrollToItem(index)
            requestGuideRowFocus(returnFocus) { focusedRowKey == focusRequestKey }
        }
    }
    entryFocus?.let { ConnectGuideEntry(it, listState, selectedKey) }
    val countsPlaces = remember(rows) { ZapPolicy.countsPlaces(rows) { it.primary.number } }
    val goTo = if (goesRound) wayRound(entryFocus, listState, dpadScope) { focusedRowKey } else null

    // The chosen hours fill the grid at its widest. With the categories next to it, it shows fewer. If the scale followed
    // the width, all programmes would get another size with every frame in which those slide in or out.
    val widest = remember(LocalConfiguration.current, LocalDensity.current) { floatArrayOf(0f) }

    BoxWithConstraints(modifier.fillMaxSize()) {
        widest[0] = maxOf(widest[0], maxWidth.value)
        val minuteDp = appearance.minuteDp(widest[0])
        val marker = if (appearance.timeLine) Modifier.timeLine(windowStartMillis, nowMillis, minuteDp) { scroll.value } else Modifier
        Column(Modifier.fillMaxSize().then(marker)) {
            // No pager buttons: the programme blocks are d-pad focusable, so moving right along a row
            // scrolls the whole timeline (header and every row in lock-step) on its own.
            TimeHeader(windowStartMillis, nowMillis, scroll, heights.timeHeaderDp.dp, minuteDp, stripSpan)

            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(heights.rowGapDp.dp),
                modifier = Modifier.boundedDpadSteps(listState, dpad, dpadScope, focusManager, pageKeys = true),
            ) {
                itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                    val rowStrength = remember(row, strength) { strength(row.primary, row.variants) }
                    entryFocus?.let { HoldGuideEntryRow(it, index) }
                    GuideRow(
                        row = row,
                        isFirstRow = index == 0,
                        isLastRow = index == rows.lastIndex,
                        windowStartMillis = windowStartMillis,
                        nowMillis = nowMillis,
                        scroll = scroll,
                        span = stripSpan.value,
                        minuteDp = minuteDp,
                        appearance = appearance,
                        showProgress = showIndicators,
                        compactGuide = compactGuide,
                        isSelected = row.key == selectedKey,
                        strength = rowStrength,
                        focusRequester = if (row.key == focusRequestKey) returnFocus else null,
                        entryRequester = entryFocus?.requester(index),
                        number = if (showNumbers) ZapPolicy.label(row.primary.channelNumber, index, countsPlaces) else null,
                        upExit = if (index == 0) upExit else null,
                        onGoRound = roundFrom(index, rows.lastIndex, goTo),
                        // UP doesn't lead to the pane's buttons then, so RIGHT does, where there are no
                        // programmes on that side.
                        rightExit = if (goTo != null && row.programmes.isEmpty()) upExit else null,
                        onSelect = { onSelectRow(row) },
                        onTap = { onTapRow(row) },
                        onOpenOptions = { onOpenRowOptions(row) },
                        onMenuKey = { onMenuKeyRow(row) },
                        onOptionsRelease = onRowOptionsRelease,
                        onFocus = {
                            focusedRowKey = row.key
                            onFocusRow(row)
                        },
                        onProgramme = { programme -> onProgramme(row, programme) },
                        onProgrammeFocus = { programme -> onFocusProgramme(row, programme) },
                        onExitLeft = onExitLeftFromChannel,
                        modifier = Modifier.ownedDpadItem(dpad, index),
                    )
                }
            }
        }
    }
}

/**
 * The live channels as a plain vertical list instead of the time-grid — one channel per row with
 * its logo, name, and now/next line. This is the "list mode instead of tiles" some users prefer on
 * a busy line-up. It keeps the exact same focus/key contract as [GuideGrid] so [HomeScreen] can
 * swap between the two with nothing else changing: focus follows the d-pad (updating the preview),
 * OK opens the channel menu, and LEFT from a row asks the host to reopen the category rail.
 */
@Composable
fun ChannelList(
    rows: List<ChannelsViewModel.Row>,
    selectedKey: Any?,
    focusRequestKey: Any? = null,
    focusRequestId: Int = 0,
    onSelectRow: (ChannelsViewModel.Row) -> Unit,
    /** A tap on a channel, where that isn't the same as a remote's OK. */
    onTapRow: (ChannelsViewModel.Row) -> Unit = onSelectRow,
    onOpenRowOptions: (ChannelsViewModel.Row) -> Unit,
    /** The remote's Menu or Info key on a channel. Unlike a held OK, it leaves no press for the menu to wait out. */
    onMenuKeyRow: (ChannelsViewModel.Row) -> Unit = onOpenRowOptions,
    onRowOptionsRelease: () -> Unit,
    onFocusRow: (ChannelsViewModel.Row) -> Unit,
    /** The time at the screen's last [GuideClock] tick: changes once a minute, on the minute. */
    nowMillis: Long,
    onExitLeftFromChannel: () -> Boolean = { false },
    /** Progress bars and strength marks; off in Settings for a lighter list (issue #72). */
    showIndicators: Boolean = true,
    /** "Compact guide": rows as low as the grid's, with what is on and what is next beside the name. */
    compactGuide: Boolean = false,
    appearance: GuideAppearance = GuideAppearance(),
    /** "Channel numbers": each channel's own, or its place in the list. See [ZapPolicy.label]. */
    showNumbers: Boolean = true,
    /** "Jump from the last channel to the first", and the other way round. See [wayRound]. */
    goesRound: Boolean = false,
    modifier: Modifier = Modifier,
    /** Touch only: what a long press does (a remote has no long press — OK is [onSelectRow]). */
    onLongPressRow: ((ChannelsViewModel.Row) -> Unit)? = null,
    /** The way in from the rails and the preview pane: see [GuideEntryFocus]. */
    entryFocus: GuideEntryFocus? = null,
    /** Where UP from the first row goes (the preview pane's buttons). Null keeps UP closed there. */
    upExit: FocusRequester? = null,
    /** The rows on screen (first, last index), so a long guide loads only their programmes. */
    onViewport: (Int, Int) -> Unit = { _, _ -> },
    /** The row that is open, with the whole description of what is on. For where there is no pane for that. */
    openKey: Any? = null,
) {
    val strength = if (showIndicators) rememberStrength().value else NO_STRENGTH
    val listState = rememberLazyListState()
    ReportViewport(listState, onViewport)
    val returnFocus = remember { FocusRequester() }
    var focusedRowKey by remember { mutableStateOf<Any?>(null) }
    val dpad = remember { LazyListDpadFocus() }
    val dpadScope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    androidx.compose.runtime.LaunchedEffect(focusRequestId, focusRequestKey) {
        val index = rows.indexOfFirst { it.key == focusRequestKey }
        if (focusRequestId > 0 && index >= 0) {
            listState.scrollToItem(index)
            requestGuideRowFocus(returnFocus) { focusedRowKey == focusRequestKey }
        }
    }
    entryFocus?.let { ConnectGuideEntry(it, listState, selectedKey) }
    val countsPlaces = remember(rows) { ZapPolicy.countsPlaces(rows) { it.primary.number } }
    val goTo = if (goesRound) wayRound(entryFocus, listState, dpadScope) { focusedRowKey } else null
    LazyColumn(
        modifier = modifier.fillMaxSize().boundedDpadSteps(listState, dpad, dpadScope, focusManager, pageKeys = true),
        state = listState,
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(GuideFit.heights(compactGuide).rowGapDp.dp),
    ) {
        itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
            val rowStrength = remember(row, strength) { strength(row.primary, row.variants) }
            entryFocus?.let { HoldGuideEntryRow(it, index) }
            ChannelListRow(
                showLogos = appearance.logos,
                row = row,
                isFirstRow = index == 0,
                isLastRow = index == rows.lastIndex,
                nowMillis = nowMillis,
                showProgress = showIndicators,
                compactGuide = compactGuide,
                isSelected = row.key == selectedKey,
                strength = rowStrength,
                focusRequester = if (row.key == focusRequestKey) returnFocus else null,
                entryRequester = entryFocus?.requester(index),
                number = if (showNumbers) ZapPolicy.label(row.primary.channelNumber, index, countsPlaces) else null,
                upExit = if (index == 0) upExit else null,
                onGoRound = roundFrom(index, rows.lastIndex, goTo),
                rightExit = if (goTo != null) upExit else null,
                isOpen = row.key == openKey,
                onSelect = { onSelectRow(row) },
                onTap = { onTapRow(row) },
                onOpenOptions = { onOpenRowOptions(row) },
                onMenuKey = { onMenuKeyRow(row) },
                onOptionsRelease = onRowOptionsRelease,
                onFocus = {
                    focusedRowKey = row.key
                    onFocusRow(row)
                },
                onExitLeft = onExitLeftFromChannel,
                onLongPress = onLongPressRow?.let { { it(row) } },
                modifier = Modifier.ownedDpadItem(dpad, index),
            )
        }
    }
}

/**
 * Tells [onViewport] which rows are on screen whenever that changes. The guide loads programmes
 * for those rows and a margin (see [GuideLoadWindow]); scrolling within a page reports but loads
 * nothing new.
 */
@Composable
private fun ReportViewport(listState: LazyListState, onViewport: (Int, Int) -> Unit) {
    val report by rememberUpdatedState(onViewport)
    androidx.compose.runtime.LaunchedEffect(listState) {
        snapshotFlow {
            val first = listState.firstVisibleItemIndex
            first to first + (listState.layoutInfo.visibleItemsInfo.size - 1).coerceAtLeast(0)
        }
            .distinctUntilChanged()
            .collect { (first, last) -> report(first, last) }
    }
}

/** Stand-in for [rememberStrength] while the marks are switched off: nothing is looked up. */
private val NO_STRENGTH: (Channel, List<Channel>) -> StreamStrength? = { _, _ -> null }

/** Every copy's measured strength by channel id; empty until something has been tested or watched. */
@Composable
private fun rememberStrength(): State<(Channel, List<Channel>) -> StreamStrength?> {
    val context = LocalContext.current
    val repo = remember { ServiceLocator.get(context).diagnostics }
    val measured by repo.current.collectAsState()
    val picks by repo.picks.collectAsState()
    // The score is for the copy the row will actually open, which is not always its first.
    return remember(measured, picks) {
        mutableStateOf({ primary: Channel, variants: List<Channel> ->
            val opens = if (picks.isEmpty()) primary else DiagnosticsRepository.preferredAmong(primary, variants, picks)
            measured[opens.id]
        })
    }
}

/**
 * How well the copy this row opens has been arriving on this device, as a mark out of 100:
 * green plays with room to spare, amber only just keeps up, red cannot. A copy that has played
 * but whose bitrate is unknown gets a plain dot. Nothing at all for a channel never measured —
 * no mark means "not known", never "fine".
 */
@Composable
private fun StrengthMark(strength: StreamStrength?) {
    val grade = strength?.grade ?: return
    val score = strength.score
    val (color, label) = when (grade) {
        StrengthGrade.STRONG, StrengthGrade.PLAYS -> Color(0xFF43A047) to R.string.guide_strength_good
        StrengthGrade.BORDERLINE -> Color(0xFFFFB300) to R.string.guide_strength_fair
        StrengthGrade.TOO_SLOW, StrengthGrade.DEAD -> Color(0xFFE53935) to R.string.guide_strength_poor
    }
    val description = stringResource(label)
    Spacer(Modifier.width(6.dp))
    if (score != null) {
        Text(
            score.toString(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = Color.Black,
            maxLines = 1,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(color)
                .padding(horizontal = 5.dp)
                .semantics { contentDescription = "$description, $score" },
        )
        return
    }
    Box(
        Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(color)
            .semantics { contentDescription = description },
    )
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ChannelListRow(
    showLogos: Boolean,
    row: ChannelsViewModel.Row,
    isFirstRow: Boolean,
    isLastRow: Boolean,
    nowMillis: Long,
    showProgress: Boolean,
    compactGuide: Boolean,
    isSelected: Boolean,
    strength: StreamStrength?,
    focusRequester: FocusRequester?,
    entryRequester: FocusRequester? = null,
    number: String?,
    upExit: FocusRequester? = null,
    /** At either end of the list: to the other one. Null keeps the list closed there. */
    onGoRound: (() -> Unit)? = null,
    /** Where RIGHT goes, for want of anything beside the channel. */
    rightExit: FocusRequester? = null,
    isOpen: Boolean = false,
    onSelect: () -> Unit,
    onTap: () -> Unit,
    onOpenOptions: () -> Unit,
    onMenuKey: () -> Unit,
    onOptionsRelease: () -> Unit,
    onFocus: () -> Unit,
    onExitLeft: () -> Boolean,
    onLongPress: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val layoutDirection = LocalLayoutDirection.current
    Row(
        modifier
            .fillMaxWidth()
            .then(if (isOpen) Modifier.scrollsIntoView() else Modifier)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .background(
                when {
                    isSelected -> MaterialTheme.colorScheme.primaryContainer
                    isOpen -> MaterialTheme.colorScheme.surfaceVariant
                    else -> MaterialTheme.colorScheme.surface
                },
                CELL_SHAPE,
            )
            .then(
                if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CELL_SHAPE)
                else Modifier,
            )
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .then(if (entryRequester != null) Modifier.focusRequester(entryRequester) else Modifier)
            // LEFT from a row reopens the collapsed rail, exactly like the grid's channel column, and
            // the Menu or Info key opens the channel menu.
            .onPreviewKeyEvent { e ->
                when {
                    e.type != KeyEventType.KeyDown -> false
                    isFirstRow && e.key == Key.DirectionUp || isLastRow && e.key == Key.DirectionDown -> {
                        when {
                            // By a press of its own: held down, the key stops at the end of the list.
                            onGoRound != null -> if (e.nativeKeyEvent.repeatCount == 0) onGoRound()
                            e.key == Key.DirectionUp -> upExit?.let { runCatching { it.requestFocus() } }
                        }
                        true
                    }
                    else -> handleChannelKey(e, layoutDirection, onExitLeft, rightExit, onMenuKey)
                }
            }
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .guideChannelActivation(
                enabled = { focused },
                onClick = onSelect,
                onTap = onTap,
                onLongClick = { onLongPress?.invoke() ?: onOpenOptions() },
                onLongClickRelease = onOptionsRelease,
            )
            .then(
                if (compactGuide) Modifier.height(GuideFit.heights(true).rowDp.dp).padding(horizontal = 10.dp)
                else Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        number?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 30.dp).padding(end = 2.dp),
            )
        }
        if (showLogos) {
            AsyncImage(
                model = row.primary.logoUrl,
                contentDescription = null,
                modifier = Modifier
                    .size(if (compactGuide) GuideFit.heights(true).logoDp.dp else 40.dp)
                    .clip(RoundedCornerShape(4.dp)),
            )
            Spacer(Modifier.width(12.dp))
        }
        if (compactGuide) {
            ListRowName(row, strength, Modifier.weight(1f))
            ListRowProgrammes(row, nowMillis, showProgress, Modifier.weight(2f))
        } else Column(Modifier.weight(1f)) {
            ListRowName(row, strength)
            Spacer(Modifier.height(2.dp))
            val info = if (isOpen) {
                GuideInfoPolicy.atTheMoment(row, nowMillis)
            } else {
                GuideInfoPolicy.info(row, focused = null, nowMillis)
            }
            val nowProg = info.shown
            // Nothing is cut in an open row, however long it gets: the list scrolls.
            val lines = if (isOpen) Int.MAX_VALUE else 1
            Text(
                text = when {
                    nowProg == null && isOpen && info.following == null -> stringResource(R.string.guide_no_info_channel)
                    nowProg == null -> stringResource(R.string.guide_no_info)
                    isOpen -> "${time(nowProg.startUtcMillis)}–${time(nowProg.endUtcMillis)}  ${nowProg.title}"
                    else -> "${time(nowProg.startUtcMillis)}  ${nowProg.title}"
                },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isOpen) FontWeight.SemiBold else null,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = lines,
                overflow = TextOverflow.Ellipsis,
            )
            if (nowProg != null && showProgress) {
                Spacer(Modifier.height(6.dp))
                ListRowProgress(
                    nowProg.progressAt(nowMillis),
                    track = if (isOpen) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant,
                )
            }
            if (isOpen) nowProg?.description?.takeIf { it.isNotBlank() }?.let { description ->
                Spacer(Modifier.height(6.dp))
                Text(
                    description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(3.dp))
            }
            info.following?.let { next ->
                Spacer(Modifier.height(3.dp))
                Text(
                    stringResource(R.string.guide_next_prefix, time(next.startUtcMillis), next.title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = lines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isOpen) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.guide_tap_again),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        // Favouriting lives in the long-press menu now; the row only shows a small marker.
        if (row.primary.favourite) FavouriteMarker()
    }
}

/** A list row's channel: its name, how well it plays, and how many copies of it there are. */
@Composable
private fun ListRowName(row: ChannelsViewModel.Row, strength: StreamStrength?, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            row.shownName,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        StrengthMark(strength)
        if (row.variants.size > 1) {
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(R.string.guide_qualities_count, row.variants.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
    }
}

/** How far through the programme on now it is, in a list row. */
@Composable
private fun ListRowProgress(progress: Float, track: Color, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(BAR_HEIGHT).clip(RoundedCornerShape(2.dp)).background(track)) {
        Box(
            Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .height(BAR_HEIGHT)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

/** A compact list row's programmes, side by side: what is on, with how far it is, and what is next. */
@Composable
private fun ListRowProgrammes(row: ChannelsViewModel.Row, nowMillis: Long, showProgress: Boolean, modifier: Modifier) {
    val info = GuideInfoPolicy.info(row, focused = null, nowMillis)
    val nowProg = info.shown
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(
                if (nowProg == null) stringResource(R.string.guide_no_info)
                else "${time(nowProg.startUtcMillis)}  ${nowProg.title}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (nowProg != null && showProgress) {
                Spacer(Modifier.height(2.dp))
                ListRowProgress(nowProg.progressAt(nowMillis), track = MaterialTheme.colorScheme.surfaceVariant)
            }
        }
        Text(
            info.following?.let { stringResource(R.string.guide_next_prefix, time(it.startUtcMillis), it.title) }.orEmpty(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 16.dp),
        )
    }
}

/** For something that has just come on screen, or grown: scrolls until the whole of it is in sight. */
@Composable
private fun Modifier.scrollsIntoView(): Modifier {
    val here = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) {
        // It has its height from the next frame on.
        withFrameNanos { }
        here.bringIntoView()
    }
    return bringIntoViewRequester(here)
}

/** A small, non-focusable star on favourite channels — status only, not a button. */
@Composable
private fun FavouriteMarker() {
    Icon(
        imageVector = Icons.Filled.Star,
        contentDescription = stringResource(R.string.common_favourite),
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 6.dp).size(16.dp),
    )
}

@Composable
private fun TimeHeader(
    windowStartMillis: Long,
    nowMillis: Long,
    scroll: androidx.compose.foundation.ScrollState,
    height: Dp,
    minuteDp: Float,
    stripSpan: State<StripSpan?>,
) {
    Row(Modifier.fillMaxWidth().height(height)) {
        TodayAndTime(nowMillis, Modifier.width(CHANNEL_COLUMN).height(height))
        Spacer(Modifier.width(GuideFit.COLUMN_GAP_DP.dp))
        Row(
            Modifier
                .horizontalScroll(scroll)
                .background(MaterialTheme.colorScheme.surface),
        ) {
            HalfHours(windowStartMillis, GuideDays.dayOf(nowMillis), GuideStrip.WINDOW_HOURS * 2, height, minuteDp, stripSpan.value)
        }
    }
}

/** In the corner above the channels. Its size and colour keep it apart from the time line beside it. */
@Composable
internal fun TodayAndTime(nowMillis: Long, modifier: Modifier = Modifier) {
    val dates = remember { GuideDays.forms(Locale.getDefault()).first() }
    Row(modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        val style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
        Text(
            dates.format(Date(nowMillis)),
            style = style,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            time(nowMillis),
            style = style,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

/**
 * [count] half hours side by side, with their times. Those that aren't [today]'s have their date beside them: see
 * [GuideDays]. Where many hours share a narrow grid, only every other one has its time there: see [GuideFit.LABEL_DP].
 */
@Composable
internal fun HalfHours(
    windowStartMillis: Long,
    today: Long,
    count: Int,
    height: Dp,
    minuteDp: Float = GuideFit.MINUTE_DP,
    span: StripSpan? = null,
) {
    val halfHours = if (30 * minuteDp < GuideFit.LABEL_DP) 2 else 1
    val labelWidth = (30 * halfHours * minuteDp).dp
    val density = LocalDensity.current
    val style = MaterialTheme.typography.bodyMedium
    val dateSize = MaterialTheme.typography.labelMedium.fontSize
    val measurer = rememberTextMeasurer()
    val labels = remember(windowStartMillis, today, count, labelWidth, density, style, dateSize, measurer) {
        val starts = List(count / halfHours) { windowStartMillis + it * halfHours * HALF_HOUR_MS }
        fun label(start: Long, dates: DateFormat?) = buildAnnotatedString {
            append(time(start))
            if (dates != null && GuideDays.dayOf(start) != today) {
                append(" ")
                withStyle(SpanStyle(fontSize = dateSize)) { append(dates.format(Date(start))) }
            }
        }
        // The longest way to write a date that leaves a gap to the next label, and the same one all along the line. With
        // very large letters there may be room for none.
        val roomPx = with(density) { (labelWidth - LABEL_START - LABEL_GAP).toPx() }
        val aDay = starts.distinctBy { GuideDays.dayOf(it) }
        val dates = GuideDays.forms(Locale.getDefault()).firstOrNull { form ->
            aDay.all { measurer.measure(label(it, form), style, softWrap = false, maxLines = 1).size.width <= roomPx }
        }
        starts.map { label(it, dates) }
    }
    labels.forEachIndexed { i, label ->
        // Widths are differences of rounded absolute offsets, exactly as the rows' blocks are, so the two never drift
        // apart at a fractional density.
        val fromPx = GuideStrip.px(i * labelWidth.value, density.density)
        val toPx = GuideStrip.px((i + 1) * labelWidth.value, density.density)
        // Keep the exact scroll range, but only lay out text near the visible programmes.
        if (span != null && (toPx <= span.fromPx || fromPx >= span.toPx)) {
            Spacer(Modifier.widthPx(toPx - fromPx).height(height))
            return@forEachIndexed
        }
        Box(
            Modifier.widthPx(toPx - fromPx).height(height).padding(start = LABEL_START),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                label,
                style = style,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GuideRow(
    minuteDp: Float,
    appearance: GuideAppearance,
    row: ChannelsViewModel.Row,
    isFirstRow: Boolean,
    isLastRow: Boolean,
    windowStartMillis: Long,
    nowMillis: Long,
    scroll: androidx.compose.foundation.ScrollState,
    span: StripSpan?,
    showProgress: Boolean,
    compactGuide: Boolean,
    isSelected: Boolean,
    strength: StreamStrength? = null,
    focusRequester: FocusRequester?,
    entryRequester: FocusRequester? = null,
    number: String?,
    upExit: FocusRequester? = null,
    /** At either end of the guide: to the other one. Null keeps the guide closed there. */
    onGoRound: (() -> Unit)? = null,
    /** Where RIGHT goes from a channel that has nothing beside it. */
    rightExit: FocusRequester? = null,
    onSelect: () -> Unit,
    onTap: () -> Unit,
    onOpenOptions: () -> Unit,
    onMenuKey: () -> Unit,
    onOptionsRelease: () -> Unit,
    onFocus: () -> Unit,
    onProgramme: (Programme) -> Unit,
    onProgrammeFocus: (Programme) -> Unit = {},
    onExitLeft: () -> Boolean = { false },
    modifier: Modifier = Modifier,
) {
    // Focus (the d-pad border) just moves the highlight. Selection (the filled cell) is the
    // channel the preview is playing — it only changes when you press OK.
    var focused by remember { mutableStateOf(false) }
    val heights = GuideFit.heights(compactGuide)
    val layoutDirection = LocalLayoutDirection.current

    Row(
        modifier
            .fillMaxWidth()
            .height(heights.rowDp.dp)
            // Never let a held vertical direction fall out of the lazy guide at either edge.
            // Without this boundary Compose's spatial search can choose MainScreen's global rail.
            .onPreviewKeyEvent { event ->
                val direction = event.key.guideVerticalDirection()
                val consume = event.type == KeyEventType.KeyDown && direction != null &&
                    GuideVerticalFocusBoundary.shouldConsume(
                        blockUp = isFirstRow,
                        blockDown = isLastRow,
                        direction = direction,
                    )
                // UP from the first row still never searches (that search could pick the side
                // rail), but it may go straight to the preview pane's buttons above the guide.
                if (consume) {
                    when {
                        // From the channel itself, and by a press of its own: held down, the key
                        // stops at the end of the guide. From a programme, UP still leads above it.
                        focused && onGoRound != null -> if (event.nativeKeyEvent.repeatCount == 0) onGoRound()
                        direction == GuideDirectionRepeatGate.Direction.UP && upExit != null ->
                            runCatching { upExit.requestFocus() }
                    }
                }
                consume
            },
    ) {

        // ---- Fixed channel cell (does not scroll) --------------------------------------
        Row(
            Modifier
                .width(CHANNEL_COLUMN)
                .fillMaxSize()
                .background(
                    if (isSelected) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surface,
                    CELL_SHAPE,
                )
                .then(
                    if (focused) Modifier.channelOutline(appearance.outline, CELL_SHAPE) else Modifier,
                )
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .then(if (entryRequester != null) Modifier.focusRequester(entryRequester) else Modifier)
                // LEFT from this leftmost column asks the host to reopen the collapsed category
                // rail; onExitLeft consumes the key only when it handled it (rail was hidden), so
                // moving left onto programme blocks and into an already-visible rail still works.
                // The remote's Menu / Info key opens the channel menu too, for remotes (Fire TV)
                // where holding OK is awkward.
                .onPreviewKeyEvent { e -> handleChannelKey(e, layoutDirection, onExitLeft, rightExit, onMenuKey) }
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onFocus()
                }
                .guideChannelActivation(
                    enabled = { focused },
                    onClick = onSelect,
                    onTap = onTap,
                    onLongClick = onOpenOptions,
                    onLongClickRelease = onOptionsRelease,
                )
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            number?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.widthIn(min = 28.dp).padding(end = 2.dp),
                )
            }
            if (appearance.logos) {
                AsyncImage(
                    model = row.primary.logoUrl,
                    contentDescription = null,
                    modifier = Modifier.size(heights.logoDp.dp).clip(RoundedCornerShape(4.dp)),
                )
                Spacer(Modifier.width(8.dp))
            }
            Column(
                Modifier.weight(1f),
                // Lines have some empty space above and below their letters. A low row can't spare all of it.
                verticalArrangement = Arrangement.spacedBy(if (compactGuide) (-2).dp else 0.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        row.shownName,
                        style = channelNameStyle(compactGuide, appearance),
                        maxLines = if (appearance.wrapNames) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    StrengthMark(strength)
                }
                if (row.variants.size > 1) {
                    Text(
                        stringResource(R.string.guide_qualities_count, row.variants.size),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        // A low row has room for it up to the usual text size, and for a name on one line.
                        modifier = if (compactGuide || appearance.wrapNames) Modifier.wholeOrNotAtAll() else Modifier,
                    )
                }
            }
            // Favouriting lives in the long-press menu now; the cell only shows a small marker.
            if (row.primary.isAntenna) Icon(Icons.Filled.SettingsInputAntenna, stringResource(R.string.antenna_title),
                Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
            if (row.primary.favourite) FavouriteMarker()
        }

        Spacer(Modifier.width(GuideFit.COLUMN_GAP_DP.dp))

        // ---- Scrolling programme strip -------------------------------------------------
        Row(Modifier.horizontalScroll(scroll)) {
            val programmes = row.programmes
            if (programmes.isEmpty()) {
                // Honest placeholder spanning the window, so a guide-less channel reads as
                // "no guide" rather than as a suspiciously empty gap.
                Box(
                    Modifier
                        .widthPx(GuideStrip.widthPx(minuteDp, LocalDensity.current.density))
                        .fillMaxSize()
                        .padding(end = 3.dp)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.4f), BLOCK_SHAPE),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        stringResource(R.string.guide_no_info),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                // Laid out once per schedule (in whole pixels, from rounded absolute offsets), then
                // only the blocks near the screen and near the focused block are composed. The
                // focused block is tracked here because the scroll trails focus while it animates:
                // the next block along must already exist when RIGHT is pressed again.
                //
                // Each block is placed at its absolute offset inside a box of the strip's full
                // width, with no spacers between, and keyed directly in the loop. Adding or
                // dropping blocks elsewhere in the row then never shifts a block's position among
                // its siblings, so Compose never disposes and recreates the focused block — which
                // would drop focus out of the strip.
                val density = LocalDensity.current.density
                var focusedSlot by remember { mutableStateOf<ProgrammeSlot?>(null) }
                // Once more whenever a programme ends, but not every minute.
                val ended = remember(programmes, nowMillis) { programmes.count { it.endUtcMillis <= nowMillis } }
                val slots = remember(programmes, windowStartMillis, density, minuteDp, ended) {
                    GuideStrip.layout(
                        count = programmes.size,
                        startAt = { programmes[it].startUtcMillis },
                        endAt = { programmes[it].endUtcMillis },
                        windowStartMillis = windowStartMillis,
                        minuteDp = minuteDp,
                        // The more hours there are across the grid, the shorter is every half hour.
                        minBlockDp = GuideFit.minBlockDp(minuteDp),
                        density = density,
                        nowMillis = nowMillis,
                    )
                }
                val blockKeys = remember { BlockKeys() }
                val heir = remember(programmes) { blockKeys.follow(programmes, focusedSlot) }
                SideEffect {
                    // The block has never lost the highlight, so nothing else tells what is highlighted now.
                    if (heir != null && focusedSlot == heir.after) {
                        focusedSlot = heir.slot
                        onProgrammeFocus(heir.programme)
                    }
                }
                val focusedBlock = remember(programmes, focusedSlot) {
                    val slot = heir?.takeIf { it.after == focusedSlot }?.slot ?: focusedSlot
                    slot?.let { programmes.indexOfFirst(it::matches) } ?: -1
                }
                val shown = remember(slots, span, focusedBlock) { GuideStrip.toCompose(slots, span, focusedBlock) }
                // A block changes its colour with the highlight: the usual layer would only make its title paler.
                OwnHighlight {
                    Box(Modifier.widthPx(GuideStrip.widthPx(minuteDp, density)).fillMaxHeight()) {
                        for (block in shown) {
                            val programme = programmes[block.index]
                            val slot = ProgrammeSlot(programme)
                            key(blockKeys.of(slot)) {
                                val isNow = nowMillis in programme.startUtcMillis until programme.endUtcMillis
                                ProgrammeBlock(
                                    strongFocus = appearance.outline,
                                    title = programme.title,
                                    widthPx = block.widthPx,
                                    highlight = isNow && appearance.highlight,
                                    twoLines = appearance.twoLines,
                                    progress = if (isNow && showProgress) programme.progressAt(nowMillis) else 0f,
                                    compactGuide = compactGuide,
                                    onClick = { onProgramme(programme) },
                                    onFocusChange = { isFocused ->
                                        if (isFocused) {
                                            focusedSlot = slot
                                            onProgrammeFocus(programme)
                                        } else if (focusedSlot == slot) {
                                            focusedSlot = null
                                        }
                                    },
                                    modifier = remember(block.startPx) { Modifier.offset { IntOffset(block.startPx, 0) } },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// The unique key used by the guide database. When the window advances, the same
// broadcast can move both in pixels and in the list as expired programmes drop out.
private data class ProgrammeSlot(val feedId: Long, val channelId: String, val start: Long) {
    constructor(p: Programme) : this(p.feedId, p.epgChannelId, p.startUtcMillis)

    fun matches(p: Programme) =
        p.feedId == feedId && p.epgChannelId == channelId && p.startUtcMillis == start
}

/**
 * What the blocks of a row are known by to Compose: each by its programme, so that the highlight stays on it wherever
 * the window moves it to. When the one with the highlight has ended and is gone from the row, the programme nearest
 * to it takes over its block, and the highlight with it. To move the highlight afterwards would be too late: it is
 * out of the guide by then, and the next press of a button starts from somewhere else.
 */
private class BlockKeys {
    /** [programme] is highlighted in the block that goes by [key], [after] another one. */
    class Heir(val programme: Programme, val after: ProgrammeSlot, val key: ProgrammeSlot) {
        val slot = ProgrammeSlot(programme)
    }

    private var heir: Heir? = null

    fun of(slot: ProgrammeSlot): ProgrammeSlot = heir?.let { heir ->
        when (slot) {
            heir.slot -> heir.key
            // The programme that had it is back, with the window: no two blocks may go by the same one.
            heir.key -> heir.slot
            else -> slot
        }
    } ?: slot

    /** The row has [programmes] now, and [highlighted] had the highlight until then. Who has taken over a block, if anyone. */
    fun follow(programmes: List<Programme>, highlighted: ProgrammeSlot?): Heir? {
        if (highlighted == null) {
            heir = null
        } else if (programmes.none(highlighted::matches)) {
            heir = programmes.minByOrNull { abs(it.startUtcMillis - highlighted.start) }?.let { Heir(it, highlighted, of(highlighted)) }
        } else if (highlighted != heir?.slot) {
            // Otherwise it goes on by the key it has taken over: with its own, its block would be made anew.
            heir = null
        }
        return heir
    }
}

@Composable
private fun ProgrammeBlock(
    strongFocus: Boolean,
    title: String,
    widthPx: Int,
    highlight: Boolean,
    twoLines: Boolean,
    progress: Float,
    compactGuide: Boolean,
    onClick: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val hasBar = progress > 0f
    // Performance on TV boxes: a guide screen holds hundreds of these, so no `clip()` (each one
    // would get its own render layer) - the shape is drawn by background/border instead - and a
    // single focus node via `clickable` (an extra `focusable()` doubled the focus tree).
    Box(
        modifier
            .widthPx(widthPx)
            .fillMaxSize()
            .padding(end = 3.dp)
            .background(
                when {
                    focused -> MaterialTheme.colorScheme.primary
                    highlight -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant
                },
                BLOCK_SHAPE,
            )
            .then(
                if (focused || highlight) Modifier.border(
                    if (focused && strongFocus) 3.dp else if (focused) 2.dp else 1.dp,
                    if (focused && strongFocus) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    BLOCK_SHAPE,
                ) else Modifier,
            )
            .onFocusChanged {
                focused = it.isFocused
                onFocusChange(it.isFocused)
            }
            .clickable(onClick = onClick),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            color = when {
                focused -> MaterialTheme.colorScheme.onPrimary
                highlight -> MaterialTheme.colorScheme.onPrimaryContainer
                else -> MaterialTheme.colorScheme.onSurface
            },
            // Two lines if there is the height for them, or else one.
            maxLines = if (twoLines) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.CenterStart)
                // In a low row the second line would reach into the bar.
                .padding(bottom = if (compactGuide && hasBar) BAR_HEIGHT else 0.dp)
                .padding(horizontal = 8.dp),
        )
        // How far through the current programme we are — a live fill along the bottom edge.
        if (hasBar) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    // Inset so the bar sits inside the rounded corners without needing a clip.
                    .padding(horizontal = 4.dp)
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .height(BAR_HEIGHT)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

/**
 * A line from top to bottom where the time is now. It lies over the grid, and neither the highlight nor a finger
 * takes any notice of it. How far the grid is [scrolled] is only read to draw it.
 */
internal fun Modifier.timeLine(windowStartMillis: Long, nowMillis: Long, minuteDp: Float, scrolled: () -> Int = { 0 }) = drawWithContent {
    drawContent()
    val column = CHANNEL_COLUMN.roundToPx() + GuideFit.COLUMN_GAP_DP.dp.roundToPx()
    val offset = GuideStrip.nowOffset(nowMillis, windowStartMillis, minuteDp, density, scrolled(), size.width.toInt() - column)
        ?: return@drawWithContent
    val leading = (column + offset).toFloat()
    val x = if (layoutDirection == LayoutDirection.Rtl) size.width - leading else leading
    drawLine(TIME_LINE, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
}

/** The frame around the channel that has the highlight. */
@Composable
internal fun Modifier.channelOutline(strong: Boolean, shape: Shape): Modifier = border(
    if (strong) 3.dp else 2.dp,
    if (strong) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
    shape,
)

/** A row of the compact guide is too low for two lines of the usual size. */
@Composable
internal fun channelNameStyle(compactGuide: Boolean, appearance: GuideAppearance): TextStyle =
    if (compactGuide && appearance.wrapNames) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium

/** Leaves something out where there isn't the height for the whole of it, rather than showing it cut. */
private fun Modifier.wholeOrNotAtAll(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    if (placeable.height > constraints.maxHeight) layout(0, 0) {}
    else layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/** An exact width in pixels: guide strips are laid out in whole pixels so nothing drifts. */
private fun Modifier.widthPx(px: Int): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = px, maxWidth = px))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/**
 * Shared key handling for a channel cell/row: LEFT may reopen the category rail (consumed only
 * when [onExitLeft] handled it); RIGHT may leave for [rightExit]; the remote's Menu or Info key
 * opens the channel menu. On a mirrored screen LEFT and RIGHT change places (see [isTowardsStart]).
 */
private fun handleChannelKey(
    e: androidx.compose.ui.input.key.KeyEvent,
    direction: LayoutDirection,
    onExitLeft: () -> Boolean,
    rightExit: FocusRequester?,
    onMenu: () -> Unit,
): Boolean {
    if (e.type != KeyEventType.KeyDown) return false
    return when {
        e.key.isTowardsStart(direction) -> onExitLeft()
        e.key.isTowardsEnd(direction) -> rightExit != null && runCatching { rightExit.requestFocus() }.isSuccess
        e.key == Key.Menu || e.key == Key.Info -> { onMenu(); true }
        else -> false
    }
}

/**
 * "Jump from the last channel to the first" (issue #174): what takes the highlight to a row at the other
 * end of the list. That row is only there once the list has scrolled to it.
 */
private fun wayRound(
    entry: GuideEntryFocus?,
    listState: LazyListState,
    scope: CoroutineScope,
    focusedRowKey: () -> Any?,
): ((Int) -> Unit)? {
    if (entry == null) return null
    return { index ->
        scope.launch {
            val from = focusedRowKey()
            listState.scrollToItem(index)
            val arrival = entry.requester(index)
            runCatching { arrival.requestFocus() }
            // Any other row will do as well: whoever is quick has moved on by then.
            requestGuideRowFocus(arrival) { focusedRowKey() != from }
        }
    }
}

/** What UP on the first row and DOWN on the last one do with [goTo]. Null for any other row, and without it. */
private fun roundFrom(index: Int, lastIndex: Int, goTo: ((Int) -> Unit)?): (() -> Unit)? = when {
    goTo == null || lastIndex < 1 -> null
    index == 0 -> { { goTo(lastIndex) } }
    index == lastIndex -> { { goTo(0) } }
    else -> null
}

/**
 * Lazy rows are not guaranteed to have a focus target in the same frame as a scroll. Try
 * again only while Compose rejects the request; once accepted, stop immediately so a fast user
 * can move away with the d-pad without a later retry snapping focus back.
 */
private suspend fun requestGuideRowFocus(requester: FocusRequester, isTargetFocused: () -> Boolean) {
    repeat(GUIDE_RETURN_FOCUS_ATTEMPTS) { attempt ->
        if (isTargetFocused()) return
        delay(if (attempt == 0) GUIDE_RETURN_INITIAL_DELAY_MILLIS else GUIDE_RETURN_RETRY_DELAY_MILLIS)
        if (isTargetFocused()) return
        runCatching { requester.requestFocus() }
        delay(GUIDE_RETURN_SETTLE_DELAY_MILLIS)
        if (isTargetFocused()) return
    }
}

private fun Key.guideVerticalDirection(): GuideDirectionRepeatGate.Direction? = when (this) {
    Key.DirectionUp -> GuideDirectionRepeatGate.Direction.UP
    Key.DirectionDown -> GuideDirectionRepeatGate.Direction.DOWN
    else -> null
}

/**
 * TV remotes report Select as key events, and Compose's pointer long-click detector does not
 * consistently interpret Android TV key repeats. Start a timer on key-down so the menu opens as
 * soon as the threshold is reached, without waiting for release. Native long-press/repeat events
 * can trigger it earlier; key-up retains an elapsed-time fallback. Pointer/touch users still get
 * combinedClickable, with [onTap] for the short click.
 * When the row's favourite child owns focus this handler is disabled, preserving the star action.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.guideChannelActivation(
    enabled: () -> Boolean,
    onClick: () -> Unit,
    onTap: () -> Unit = onClick,
    onLongClick: () -> Unit,
    onLongClickRelease: () -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    var activeDownTimeMillis by remember { mutableLongStateOf(0L) }
    var longPressTriggered by remember { mutableStateOf(false) }
    var longPressJob by remember { mutableStateOf<Job?>(null) }
    return onPreviewKeyEvent { event ->
        // A direction and OK can arrive before the new row has recomposed.
        if (!enabled() || !event.key.isGuideSelectKey()) return@onPreviewKeyEvent false
        when (event.type) {
            KeyEventType.KeyDown -> {
                val nativeEvent = event.nativeKeyEvent
                if (activeDownTimeMillis != nativeEvent.downTime) {
                    longPressJob?.cancel()
                    activeDownTimeMillis = nativeEvent.downTime
                    longPressTriggered = false
                    val pressDownTimeMillis = nativeEvent.downTime
                    longPressJob = scope.launch {
                        delay(GuideChannelActivationPolicy.LONG_PRESS_MILLIS)
                        if (
                            activeDownTimeMillis == pressDownTimeMillis &&
                            !longPressTriggered
                        ) {
                            longPressTriggered = true
                            longPressJob = null
                            onLongClick()
                        }
                    }
                }
                if (
                    !longPressTriggered &&
                    (nativeEvent.isLongPress || nativeEvent.repeatCount > 0)
                ) {
                    longPressJob?.cancel()
                    longPressJob = null
                    longPressTriggered = true
                    onLongClick()
                }
                true
            }
            KeyEventType.KeyUp -> {
                longPressJob?.cancel()
                longPressJob = null
                val wasLongPress = longPressTriggered
                val heldMillis = (
                    event.nativeKeyEvent.eventTime - activeDownTimeMillis
                ).coerceAtLeast(0L)
                activeDownTimeMillis = 0L
                longPressTriggered = false
                if (wasLongPress) {
                    onLongClickRelease()
                    return@onPreviewKeyEvent true
                }
                val action = GuideChannelActivationPolicy.action(
                    heldMillis = heldMillis,
                    systemReportedLongPress = false,
                )
                when (action) {
                    GuideChannelActivationPolicy.Action.WATCH -> onClick()
                    GuideChannelActivationPolicy.Action.OPEN_OPTIONS -> {
                        onLongClick()
                        // This fallback opens on key-up, so no later release event is coming.
                        onLongClickRelease()
                    }
                }
                true
            }
            else -> true
        }
    }.combinedClickable(
        onClick = onTap,
        onLongClick = {
            // Pointer/touch long-clicks have no Select key-up for the dialog guard to observe.
            onLongClick()
            onLongClickRelease()
        },
    )
}

private fun Key.isGuideSelectKey(): Boolean =
    this == Key.DirectionCenter || this == Key.Enter || this == Key.NumPadEnter

private const val GUIDE_RETURN_FOCUS_ATTEMPTS = 6
private const val GUIDE_RETURN_INITIAL_DELAY_MILLIS = 100L
private const val GUIDE_RETURN_RETRY_DELAY_MILLIS = 250L
private const val GUIDE_RETURN_SETTLE_DELAY_MILLIS = 50L
private const val HALF_HOUR_MS = 30 * 60 * 1000L
private val CHANNEL_COLUMN = GuideFit.CHANNEL_COLUMN_DP.dp
private val TIME_LINE = Color(0xFFFF5252)
// The line that shows how far through a programme is.
private val BAR_HEIGHT = 3.dp
private val BLOCK_SHAPE = RoundedCornerShape(6.dp)
private val CELL_SHAPE = RoundedCornerShape(8.dp)
// Before a label on the time line, and at least between it and the next one.
private val LABEL_START = 6.dp
private val LABEL_GAP = 3.dp

private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

private fun time(utcMillis: Long): String = clockFormat.format(Date(utcMillis))
