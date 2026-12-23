/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.radio

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Programme
import app.opentv.data.model.Recording
import app.opentv.player.PlaybackQueue
import app.opentv.radio.RadioList
import app.opentv.radio.RadioSection
import app.opentv.radio.RadioStation
import app.opentv.recording.RecordingGuard
import app.opentv.ui.LazyListDpadFocus
import app.opentv.ui.ScreenHeader
import app.opentv.ui.boundedDpadSteps
import app.opentv.ui.channels.GuideClock
import app.opentv.ui.channels.RecordActionRow
import app.opentv.ui.channels.guideChannelActivation
import app.opentv.ui.formatTime
import app.opentv.ui.isCompactWidth
import app.opentv.ui.theme.OwnHighlight
import app.opentv.ui.trackDpadItem
import app.opentv.ui.vod.SearchAffordance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The Radio tab: the stations as the providers file them, favourites first, each with what is on now
 * and next where the guide knows. OK listens; held, it adds a station to the favourites or takes it
 * off, as a long press does in Search.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RadioPage(onOpenStation: (channelId: Long) -> Unit, onOpenSearch: () -> Unit) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val scope = rememberCoroutineScope()
    val list = graph.radioStations.list.collectAsState().value ?: return
    val playingId by remember { graph.radio.state.map { it?.station?.id } }
        .collectAsState(initial = graph.radio.state.value?.station?.id)
    val recordings by graph.recordingRepository.observeActive().collectAsState(initial = emptyList())
    val sources by graph.sourceRepository.observeAll().collectAsState(initial = emptyList())

    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMillis = System.currentTimeMillis()
            delay(GuideClock.millisUntilNextMinute(nowMillis))
        }
    }
    val airing by rememberAiring(list, nowMillis)

    // The card opened last: the remote is back on it when the viewer comes back.
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf<Pair<RadioStation, Recording>?>(null) }

    /** The recordings that would be lost to listening to [station]. */
    fun cutShortBy(station: RadioStation): List<Recording> {
        val lost = RecordingGuard(recordings.mapTo(HashSet()) { it.sourceId }, sources).cutShortBy(station.channel.sourceId)
        return recordings.filter { it.sourceId in lost }
    }

    fun open(row: RadioRow, station: RadioStation) {
        opened = row.cardKey(station)
        PlaybackQueue.items = row.section.stations.map {
            PlaybackQueue.Item(it.id, it.name, it.logoUrl, it.channel.channelNumber)
        }
        val recording = cutShortBy(station).firstOrNull()
        if (recording == null || station.id == playingId) onOpenStation(station.id) else asking = station to recording
    }

    fun toggleFavourite(station: RadioStation) {
        val adding = !station.favourite
        graph.scope.launch { station.copies.forEach { graph.catalogRepository.setChannelFavourite(it.id, adding) } }
        val text = if (adding) R.string.guide_favourite_added else R.string.guide_favourite_removed
        Toast.makeText(context, context.getString(text, station.name), Toast.LENGTH_SHORT).show()
    }

    val compact = isCompactWidth()
    Column(Modifier.fillMaxSize()) {
        // An upright phone has the title and the search button in its top bar already.
        if (!compact) {
            ScreenHeader(
                title = stringResource(R.string.radio_title),
                icon = Icons.Filled.Radio,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp),
            ) {
                SearchAffordance(onOpenSearch, hint = stringResource(R.string.radio_search_hint))
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val columns = (maxWidth / CARD_WIDTH).toInt().coerceIn(1, MAX_COLUMNS)
            val rows = remember(list, columns) { radioRows(list, columns) }
            val current by rememberUpdatedState(rows)
            val listState = rememberLazyListState()
            val dpad = remember { LazyListDpadFocus() }
            val openedFocus = remember { FocusRequester() }

            fun rowOf(card: String?): Int = current.indexOfFirst { row -> row.stations.any { row.cardKey(it) == card } }

            suspend fun focusOpened() {
                val index = rowOf(opened)
                if (index < 0) return
                withFrameNanos {}
                if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) listState.scrollToItem(index)
                repeat(FOCUS_TRIES) {
                    if (runCatching { openedFocus.requestFocus() }.isSuccess) return
                    withFrameNanos {}
                }
            }
            LaunchedEffect(Unit) { focusOpened() }

            val place = remember { Place() }
            LaunchedEffect(rows) {
                val card = place.card ?: return@LaunchedEffect
                val index = rowOf(card)
                if (index >= 0) {
                    place.row = index
                    dpad.onItemFocus(index, hasFocus = true)
                } else {
                    // Taken off the favourites, the card is gone. Left alone, the remote would be on
                    // whatever is in the corner of the screen. With the last station the page goes too.
                    val row = rows.getOrNull(place.row.coerceAtMost(rows.lastIndex)) ?: return@LaunchedEffect
                    opened = row.cardKey(row.stations[place.column.coerceAtMost(row.stations.lastIndex)])
                    place.card = opened
                    focusOpened()
                }
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(CARD_GAP),
                modifier = Modifier
                    .fillMaxSize()
                    .boundedDpadSteps(listState, dpad, scope, LocalFocusManager.current),
            ) {
                itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                    // Going up the list, the focused card alone would stop at the top edge and leave
                    // its heading out of sight.
                    val wholeRow = remember { BringIntoViewRequester() }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .bringIntoViewRequester(wholeRow)
                            .trackDpadItem(dpad, index)
                            .onFocusChanged { if (it.hasFocus && row.startsSection) scope.launch { wholeRow.bringIntoView() } },
                    ) {
                        if (row.startsSection) Heading(row.section)
                        Row(
                            Modifier.fillMaxWidth().height(IntrinsicSize.Max).onPreviewKeyEvent { event ->
                                // Below the last stations there is only the bar, if there is one.
                                event.key == Key.DirectionDown && event.type == KeyEventType.KeyDown &&
                                    index == rows.lastIndex && playingId == null
                            },
                            horizontalArrangement = Arrangement.spacedBy(CARD_GAP),
                        ) {
                            row.stations.forEachIndexed { column, station ->
                                val card = row.cardKey(station)
                                val programmes = airing[station.id].orEmpty()
                                StationCard(
                                    station = station,
                                    now = programmes.firstOrNull { it.isLiveAt(nowMillis) },
                                    next = programmes.firstOrNull { it.startUtcMillis > nowMillis },
                                    playing = station.id == playingId,
                                    onClick = { open(row, station) },
                                    onLongClick = { toggleFavourite(station) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .then(if (card == opened) Modifier.focusRequester(openedFocus) else Modifier)
                                        .onFocusChanged {
                                            if (it.hasFocus) {
                                                place.card = card
                                                place.row = index
                                                place.column = column
                                            } else if (place.card == card && rowOf(card) >= 0) {
                                                place.card = null
                                            }
                                        },
                                )
                            }
                            repeat(columns - row.stations.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }

    asking?.let { (station, recording) ->
        RecordingQuestion(
            recording = recording,
            onListen = {
                asking = null
                cutShortBy(station).forEach { graph.recordingEngine.stop(it.id) }
                onOpenStation(station.id)
            },
            onKeep = { asking = null },
        )
    }
}

/** The programmes of the next few hours on the stations of [list], by station id. */
@Composable
private fun rememberAiring(list: RadioList, nowMillis: Long): State<Map<Long, List<Programme>>> {
    val context = LocalContext.current
    val window = nowMillis / WINDOW_STEP_MILLIS
    return produceState(emptyMap(), list, window) {
        val stations = list.sections.flatMap { it.stations }.distinctBy { it.id }
        val from = window * WINDOW_STEP_MILLIS
        ServiceLocator.get(context).epgRepository
            .observeWindowFor(stations.flatMapTo(LinkedHashSet()) { it.guideIds }, from, from + WINDOW_MILLIS)
            .map { airingOn(stations, it) }
            .flowOn(Dispatchers.Default)
            // No buffer: while a guide is being loaded the table changes many times a second, and the
            // next look at it waits until this one has been on screen for a while.
            .buffer(Channel.RENDEZVOUS)
            .collect {
                value = it
                delay(REFRESH_MILLIS)
            }
    }
}

@Composable
private fun Heading(section: RadioSection) {
    Text(
        when (section.kind) {
            RadioSection.Kind.FAVOURITES -> stringResource(R.string.guide_favourites)
            RadioSection.Kind.CATEGORY -> section.title
            RadioSection.Kind.UNFILED -> stringResource(R.string.radio_other_stations)
        },
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 10.dp, bottom = 8.dp),
    )
}

/** The card the remote is on, and where: the ones around it move as favourites come and go. */
private class Place {
    var card: String? = null
    var row = 0
    var column = 0
}

@Composable
private fun StationCard(
    station: RadioStation,
    now: Programme?,
    next: Programme?,
    playing: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) = OwnHighlight {
    var focused by remember { mutableStateOf(false) }
    val colours = MaterialTheme.colorScheme
    Row(
        modifier
            .heightIn(min = 72.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(12.dp))
            .background(if (focused) colours.primaryContainer else colours.surface)
            .border(2.dp, if (focused) colours.primary else Color.Transparent, RoundedCornerShape(12.dp))
            // When OK is let go, not before: the card may go with the favourite, and the rest of the
            // press would land on the next one.
            .guideChannelActivation(enabled = focused, onClick = onClick, onLongClick = {}, onLongClickRelease = onLongClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationLogo(station.logoUrl, corner = 8.dp, modifier = Modifier.size(52.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    station.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = when {
                        focused -> colours.onPrimaryContainer
                        playing -> colours.primary
                        else -> colours.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val mark = if (focused) colours.onPrimaryContainer else colours.primary
                if (station.favourite) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = stringResource(R.string.common_favourite),
                        tint = mark,
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (playing) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Filled.GraphicEq,
                        contentDescription = stringResource(R.string.radio_playing),
                        tint = mark,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            val quiet = if (focused) colours.onPrimaryContainer else colours.onSurfaceVariant
            if (now != null) GuideLine("${formatTime(now.startUtcMillis)}  ${now.title}", quiet)
            if (next != null) {
                GuideLine(
                    stringResource(R.string.guide_next_prefix, formatTime(next.startUtcMillis), next.title),
                    quiet.copy(alpha = 0.75f),
                )
            }
        }
    }
}

@Composable
private fun GuideLine(text: String, colour: Color) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = colour, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Most accounts allow one connection, and [recording] is using it. The same question Live TV asks. */
@Composable
private fun RecordingQuestion(recording: Recording, onListen: () -> Unit, onKeep: () -> Unit) {
    Dialog(onDismissRequest = onKeep) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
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
                stringResource(R.string.radio_recording_body, recording.title),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Column(Modifier.focusRequester(first)) {
                RecordActionRow(stringResource(R.string.radio_recording_listen), onClick = onListen)
                RecordActionRow(stringResource(R.string.rec_live_warn_keep), onClick = onKeep)
            }
        }
    }
}

/** About as narrow as a card can be and still show a name and a programme. */
private val CARD_WIDTH = 290.dp
private val CARD_GAP = 10.dp
private const val MAX_COLUMNS = 4

private const val FOCUS_TRIES = 10

/** Far enough ahead to find the next programme behind a long one. */
private const val WINDOW_MILLIS = 8 * 3_600_000L
private const val WINDOW_STEP_MILLIS = 30 * 60_000L
private const val REFRESH_MILLIS = 5_000L
