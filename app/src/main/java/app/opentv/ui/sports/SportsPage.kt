/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.sports

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.sports.Sport
import app.opentv.sports.SportEvent
import app.opentv.sports.SportSection
import app.opentv.sports.SportShowing
import app.opentv.ui.LazyListDpadFocus
import app.opentv.ui.boundedDpadSteps
import app.opentv.ui.channels.ConnectGuideEntry
import app.opentv.ui.channels.GuideEntryFocus
import app.opentv.ui.channels.HoldGuideEntryRow
import app.opentv.ui.channels.QualityChip
import app.opentv.ui.channels.RecordActionRow
import app.opentv.ui.channels.guideChannelActivation
import app.opentv.ui.formatTime
import app.opentv.ui.isTowardsStart
import app.opentv.ui.theme.OwnHighlight
import app.opentv.ui.trackDpadItem
import coil3.compose.AsyncImage
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.opentv.sports.SportsSchedule

private class ComputedSportsList(
    val schedule: SportsSchedule,
    val sourceId: Long?,
    val sport: Sport?,
    val list: SportsList,
)

/**
 * The Sports page of Live TV: what the guide has on now and for the days to come, each event once
 * however many channels show it. OK watches what is on now. For what is still to come, and for anything
 * when OK is held or the finger stays down, the guide's own programme dialog opens.
 *
 * It takes the guide's place beside the category rail, and the remote comes and goes the same way: RIGHT
 * from the rail leads to [entryFocus], and LEFT is for [onExitLeft]. On a mirrored screen it is the other
 * way round.
 *
 * @param sourceId the provider Live TV is narrowed down to, if any.
 * @param compact on an upright phone, below the category strip rather than beside the rail.
 * @param takesFocus whether the remote should go to the list by itself once there is one.
 * @param onWatch gets the channel, and what else is on now for the player to step through.
 * @param onAsk gets the event, the channel to begin with, and what is on now.
 */
@Composable
internal fun SportsPage(
    sourceId: Long?,
    nowMillis: Long,
    compact: Boolean,
    isTelevision: Boolean,
    takesFocus: Boolean,
    entryFocus: GuideEntryFocus,
    onFocus: () -> Unit,
    onExitLeft: () -> Boolean,
    onWatch: (channel: Channel, onNow: List<SportEvent>) -> Unit,
    onAsk: (event: SportEvent, showing: SportShowing, onNow: List<SportEvent>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val schedule by graph.sports.schedule.collectAsState()
    var sport by rememberSaveable { mutableStateOf<Sport?>(null) }
    val computed by produceState<ComputedSportsList?>(null, schedule, sourceId, sport, nowMillis) {
        val reading = schedule ?: return@produceState
        val all = reading.events
        // Thousands of events on a big provider, and once a minute.
        val list = withContext(Dispatchers.Default) {
            val events = if (sourceId == null) all else all.mapNotNull { event -> event.on { it.sourceId == sourceId } }
            sportsList(events, sport, nowMillis, ZoneId.systemDefault())
        }
        value = ComputedSportsList(reading, sourceId, sport, list)
    }
    val list = computed?.list
    val current = computed?.schedule === schedule && computed?.sourceId == sourceId && computed?.sport == sport

    var choosing by remember { mutableStateOf<Pair<SportEvent, List<SportShowing>>?>(null) }
    LaunchedEffect(computed, schedule, current) {
        if (current && list?.rows?.isEmpty() == true && schedule?.complete == false) {
            graph.sports.loadThroughDays(14)
        }
    }

    fun onNow(): List<SportEvent> = list?.rows.orEmpty().map { it.event }.filter { it.isOnAt(nowMillis) }

    fun ask(event: SportEvent) {
        val showing = event.showingsFrom(System.currentTimeMillis()).firstOrNull() ?: event.showings.first()
        onAsk(event, showing, onNow())
    }

    fun open(event: SportEvent) {
        // By the real time: the one the page goes by is up to a minute behind.
        val now = System.currentTimeMillis()
        val showings = event.showings.filter { it.isOnAt(now) }
        when (showings.size) {
            0 -> ask(event)
            1 -> onWatch(showings.first().channel, onNow())
            else -> choosing = event to showings
        }
    }

    val chips = remember { FocusRequester() }
    // The rails beside the page come and go, and take half the width of a phone on its side.
    var roomy by remember { mutableStateOf(!compact) }
    val roomyWidth = with(LocalDensity.current) { ROOMY_WIDTH.roundToPx() }
    Column(modifier.fillMaxSize().onSizeChanged { roomy = it.width >= roomyWidth }) {
        Row(
            Modifier.padding(top = if (compact) 4.dp else 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // On an upright phone the chip that led here says it already.
            if (!compact) {
                Text(
                    stringResource(R.string.sports_title),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(start = 16.dp),
                )
            }
            list?.takeIf { it.sports.size > 1 }?.let { shown ->
                SportChips(
                    list = shown,
                    onPick = { sport = it },
                    onExitLeft = onExitLeft,
                    selectedFocus = chips,
                    modifier = Modifier
                        .onFocusChanged { if (it.hasFocus) onFocus() }
                        .focusProperties { down = entryFocus.target() },
                )
            }
        }
        val shown = list
        when {
            shown != null && shown.rows.isNotEmpty() -> EventList(
                list = shown,
                nowMillis = nowMillis,
                layout = when {
                    roomy -> RowLayout.WIDE
                    // The same height as the wide one: on a television the rails slide while one looks on.
                    isTelevision -> RowLayout.SHORT
                    else -> RowLayout.STACKED
                },
                takesFocus = takesFocus,
                entryFocus = entryFocus,
                chips = chips,
                onFocus = onFocus,
                onExitLeft = onExitLeft,
                onOpen = ::open,
                onAsk = ::ask,
                throughDays = computed?.schedule?.throughDays ?: 2,
                ready = current,
                onLoadMore = {
                    if (current) graph.sports.loadThroughDays((computed?.schedule?.throughDays ?: 2) + 2)
                },
            )
            shown == null || schedule?.complete != true -> Notice(stringResource(R.string.sports_looking), busy = true)
            else -> Notice(stringResource(R.string.sports_none), busy = false)
        }
    }

    choosing?.let { (event, showings) ->
        ChannelChooser(
            event = event,
            showings = showings,
            onPick = { showing ->
                choosing = null
                onWatch(showing.channel, onNow())
            },
            onDismiss = { choosing = null },
        )
    }
}

@Composable
private fun SportChips(
    list: SportsList,
    onPick: (Sport?) -> Unit,
    onExitLeft: () -> Boolean,
    selectedFocus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val layoutDirection = LocalLayoutDirection.current
    Row(
        // The padding scrolls along: a chip cut off at the edge of the screen says there are more.
        modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        (listOf(null) + list.sports).forEachIndexed { index, sport ->
            val selected = sport == list.sport
            QualityChip(
                label = stringResource(sport?.label ?: R.string.sports_all),
                selected = selected,
                modifier = Modifier
                    .then(if (selected) Modifier.focusRequester(selectedFocus) else Modifier)
                    .onPreviewKeyEvent { event ->
                        index == 0 && event.type == KeyEventType.KeyDown && event.key.isTowardsStart(layoutDirection) && onExitLeft()
                    },
            ) { onPick(sport) }
        }
    }
}

/** [STACKED] has the channels below the title. The others have them beside it, [SHORT] without the sport. */
private enum class RowLayout { WIDE, SHORT, STACKED }

/** Where the remote is, by the event: the list moves under it as matches begin and end. */
private class Place {
    var key: String? = null
    var index = 0
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EventList(
    list: SportsList,
    nowMillis: Long,
    layout: RowLayout,
    takesFocus: Boolean,
    entryFocus: GuideEntryFocus,
    chips: FocusRequester,
    onFocus: () -> Unit,
    onExitLeft: () -> Boolean,
    onOpen: (SportEvent) -> Unit,
    onAsk: (SportEvent) -> Unit,
    throughDays: Int,
    ready: Boolean,
    onLoadMore: () -> Unit,
) {
    val context = LocalContext.current
    val radio = remember { ServiceLocator.get(context).radio }
    val rows by rememberUpdatedState(list.rows)
    val scope = rememberCoroutineScope()
    val loadMore by rememberUpdatedState(onLoadMore)
    // Another sport is another list, and begins at the top.
    val listState = rememberSaveable(list.sport, saver = LazyListState.Saver) { LazyListState() }
    LaunchedEffect(listState, list.rows.size, throughDays, ready) {
        if (!ready) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.rows.lastIndex - 5 } == true
        }.collect { nearEnd -> if (nearEnd && throughDays < 14) loadMore() }
    }
    val dpad = remember { LazyListDpadFocus() }
    // The event the remote was on last, to come back to from the rail, the player or another screen.
    var lastFocused by rememberSaveable { mutableStateOf<String?>(null) }
    ConnectGuideEntry(entryFocus, listState, selectedKey = lastFocused)

    suspend fun focusOn(index: Int) {
        withFrameNanos {}
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) listState.scrollToItem(index)
        repeat(FOCUS_TRIES) {
            if (runCatching { entryFocus.requester(index).requestFocus() }.isSuccess) return
            withFrameNanos {}
        }
    }

    LaunchedEffect(Unit) {
        if (!takesFocus) return@LaunchedEffect
        withFrameNanos {}
        val index = rows.indexOfFirst { it.event.key == lastFocused }
        focusOn(if (index >= 0) index else listState.firstVisibleItemIndex.coerceAtMost(rows.lastIndex))
    }

    val layoutDirection = LocalLayoutDirection.current
    val place = remember { Place() }
    LaunchedEffect(list) {
        val key = place.key ?: return@LaunchedEffect
        val index = rows.indexOfFirst { it.event.key == key }
        if (index >= 0) {
            place.index = index
            dpad.onItemFocus(index, hasFocus = true)
        } else {
            // What the remote was on is over and gone. Left alone, the next press would start from the
            // corner of the screen.
            focusOn(place.index.coerceAtMost(rows.lastIndex))
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxSize()
            .boundedDpadSteps(listState, dpad, scope, LocalFocusManager.current),
    ) {
        itemsIndexed(list.rows, key = { _, row -> row.event.key }, contentType = { _, row -> row.hasHeading }) { index, row ->
            // Going up the list, the focused line alone would stop at the top edge and leave its heading
            // out of sight.
            val withHeading = remember { BringIntoViewRequester() }
            HoldGuideEntryRow(entryFocus, index)
            Column(
                Modifier
                    .fillMaxWidth()
                    .bringIntoViewRequester(withHeading)
                    .trackDpadItem(dpad, index)
                    .onFocusChanged { state ->
                        if (state.hasFocus) {
                            place.key = row.event.key
                            place.index = index
                            lastFocused = row.event.key
                            onFocus()
                            if (row.hasHeading) scope.launch { withHeading.bringIntoView() }
                        } else if (place.key == row.event.key && rows.any { it.event.key == row.event.key }) {
                            place.key = null
                        }
                    },
            ) {
                if (row.section != null) SectionHeading(row.section, row.day)
                if (row.startsRepeats) RepeatsHeading()
                EventRow(
                    event = row.event,
                    nowMillis = nowMillis,
                    layout = layout,
                    onClick = { onOpen(row.event) },
                    onHold = { onAsk(row.event) },
                    modifier = Modifier
                        .focusRequester(entryFocus.requester(index))
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when {
                                event.key.isTowardsStart(layoutDirection) -> onExitLeft()
                                event.key == Key.Menu || event.key == Key.Info -> { onAsk(row.event); true }
                                // Nothing else is above or below the list but what is in the side rail.
                                event.key == Key.DirectionUp -> index == 0 && run { runCatching { chips.requestFocus() }; true }
                                event.key == Key.DirectionDown -> index == list.rows.lastIndex && radio.state.value == null
                                else -> false
                            }
                        },
                )
            }
        }
    }
}

@Composable
private fun SectionHeading(section: SportSection.Kind, day: LocalDate) {
    Text(
        when (section) {
            SportSection.Kind.ON_NOW -> stringResource(R.string.sports_on_now)
            SportSection.Kind.LATER_TODAY -> stringResource(R.string.sports_later_today)
            SportSection.Kind.TOMORROW -> stringResource(R.string.guide_tomorrow)
            SportSection.Kind.DAY -> remember(day) { DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(day) }
        },
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 10.dp, bottom = 8.dp),
    )
}

@Composable
private fun RepeatsHeading() {
    Text(
        stringResource(R.string.sports_repeats),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
    )
}

@Composable
private fun EventRow(
    event: SportEvent,
    nowMillis: Long,
    layout: RowLayout,
    onClick: () -> Unit,
    onHold: () -> Unit,
    modifier: Modifier = Modifier,
) = OwnHighlight {
    var focused by remember { mutableStateOf(false) }
    val stacked = layout == RowLayout.STACKED
    val colours = MaterialTheme.colorScheme
    val text = if (focused) colours.onPrimaryContainer else colours.onSurface
    val quiet = if (focused) colours.onPrimaryContainer.copy(alpha = 0.8f) else colours.onSurfaceVariant
    val showings = remember(event, nowMillis) { event.showingsFrom(nowMillis).ifEmpty { event.showings } }
    val start = showings.minOf { it.startMillis }
    val end = showings.maxOf { it.endMillis }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(ROW_SHAPE)
            .background(if (focused) colours.primaryContainer else colours.surface)
            .border(2.dp, if (focused) colours.primary else Color.Transparent, ROW_SHAPE)
            // The dialog opens when OK is let go: any sooner, and the rest of the press would land on
            // the dialog's first button.
            .guideChannelActivation(enabled = focused, onClick = onClick, onLongClick = {}, onLongClickRelease = onHold)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.widthIn(min = 52.dp)) {
            Text(
                formatTime(start),
                style = MaterialTheme.typography.titleMedium,
                color = text,
                maxLines = 1,
            )
            Text(
                formatTime(end),
                style = MaterialTheme.typography.bodyMedium,
                color = quiet,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(12.dp))
        // The sport is part of the title's share, so that the channels stand in line down the page.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val lines = if (stacked) 2 else 1
                Text(
                    event.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = text,
                    maxLines = lines,
                    overflow = TextOverflow.Ellipsis,
                )
                event.about?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = quiet,
                        maxLines = lines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (stacked) {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (showings.first().logoUrl != null) {
                            ChannelLogo(showings, Modifier.size(24.dp))
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            remember(showings) { showings.joinToString { it.name } },
                            style = MaterialTheme.typography.bodyMedium,
                            color = quiet,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        SportLabel(event.sport, quiet)
                    }
                }
                if (event.isOnAt(nowMillis)) {
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().height(3.dp).clip(BAR_SHAPE).background(colours.surfaceVariant)) {
                        val over = (nowMillis - start).toFloat() / (end - start)
                        Box(Modifier.fillMaxWidth(over.coerceIn(0f, 1f)).height(3.dp).background(colours.primary))
                    }
                }
            }
            if (layout == RowLayout.WIDE) SportLabel(event.sport, quiet)
        }
        if (!stacked) {
            Spacer(Modifier.width(16.dp))
            ChannelLogo(showings, Modifier.size(40.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(CHANNELS_SHARE)) {
                Text(
                    showings.first().name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (showings.size > 1) {
                    Text(
                        remember(showings) { showings.drop(1).joinToString { it.name } },
                        style = MaterialTheme.typography.bodyMedium,
                        color = quiet,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Not for a sport that the guide doesn't name: "Other sports" would say nothing. */
@Composable
private fun SportLabel(sport: Sport, colour: Color) {
    if (sport == Sport.OTHER) return
    Text(
        stringResource(sport.label),
        style = MaterialTheme.typography.labelMedium,
        color = colour,
        maxLines = 1,
        modifier = Modifier
            .padding(start = 12.dp)
            .border(1.dp, colour.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun ChannelLogo(showings: List<SportShowing>, modifier: Modifier) {
    AsyncImage(
        model = showings.first().logoUrl,
        contentDescription = null,
        modifier = modifier.clip(RoundedCornerShape(4.dp)),
    )
}

@Composable
private fun Notice(text: String, busy: Boolean) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (busy) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
        }
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

/** Which of the channels that have [event] on now. The best comes first, and OK twice is enough for it. */
@Composable
private fun ChannelChooser(
    event: SportEvent,
    showings: List<SportShowing>,
    onPick: (SportShowing) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        Column(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        ) {
            Text(
                event.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.sports_choose_channel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Column(Modifier.focusRequester(first)) {
                showings.forEach { showing -> RecordActionRow(showing.name) { onPick(showing) } }
                RecordActionRow(stringResource(R.string.common_cancel), onClick = onDismiss)
            }
        }
    }
}

private val ROW_SHAPE = RoundedCornerShape(10.dp)
private val BAR_SHAPE = RoundedCornerShape(2.dp)

/** From here on there is room for everything on one line. */
private val ROOMY_WIDTH = 600.dp

/** How wide the channels are, next to a title and its sport of 1. */
private const val CHANNELS_SHARE = 0.36f

private const val FOCUS_TRIES = 10
