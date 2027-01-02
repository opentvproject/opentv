/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.activity.compose.BackHandler
import app.opentv.ui.RemoteTextField
import app.opentv.ui.focusWhenReady
import app.opentv.data.antenna.Antenna
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.opentv.R
import app.opentv.data.antenna.StationGuide
import app.opentv.data.antenna.TerrestrialChannel
import app.opentv.ui.formatTime
import app.opentv.ui.player.AntennaVideo
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Review the received station, never the proposed online channel. Keep all focus on the list. */
@Composable
internal fun MatchPanel(
    station: TerrestrialChannel, match: StationGuide.Suggestion?, programme: String,
    feed: Long, action: String, possible: Boolean = false, showNext: Boolean = false, tied: Boolean = false,
) {
    val context = LocalContext.current
    val pairs = match?.evidence.orEmpty().take(2).sortedBy { it.broadcast.start }
    val fallback by produceState<Pair<List<StationGuide.Listing>, List<StationGuide.Listing>>?>(
        null, station.key, match?.guide, feed
    ) {
        value = null
        if (pairs.isNotEmpty()) return@produceState
        delay(250)
        try {
            val now = System.currentTimeMillis()
            val local = withContext(Dispatchers.IO) {
                Antenna.programmes(context, station, now).filter { it.endUtcMillis > now }
                    .sortedBy { it.startUtcMillis }.take(2)
                    .map { StationGuide.Listing(it.title, it.startUtcMillis, it.endUtcMillis) }
            }
            value = local to (match?.let { StationGuide.listings(context, StationGuide.Link(feed, it.guide)) }.orEmpty())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            value = emptyList<StationGuide.Listing>() to emptyList()
        }
    }
    val palette = MaterialTheme.colorScheme
    val state by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    Column(Modifier.fillMaxSize().background(palette.surface).padding(start = 24.dp, top = 20.dp, bottom = 20.dp)) {
        val heading = when {
            match == null -> stringResource(R.string.antenna_unmatched)
            possible -> stringResource(R.string.antenna_possible) + " · " + match.name
            else -> match.name
        }
        Text(heading, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = palette.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(16f / 9f).background(palette.surfaceVariant), contentAlignment = Alignment.Center) {
                if (state == Lifecycle.State.RESUMED) key(station.key) {
                    var ready by remember { mutableStateOf(false) }
                    LaunchedEffect(Unit) {
                        delay(700)
                        ready = true
                    }
                    if (ready) AntennaVideo(station.channel(0), audible = false, candidate = station.takeUnless { it.publishedTv })
                    else CircularProgressIndicator(Modifier.size(24.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.VolumeOff, stringResource(R.string.player_audio_off),
                Modifier.size(18.dp), tint = palette.primary)
            Spacer(Modifier.width(8.dp))
            val original = listOf(station.number, station.name).filter(String::isNotBlank).joinToString("  ")
            Text(listOf(original, programme).filter(String::isNotBlank).joinToString("  ·  "), color = palette.onSurface, fontSize = 16.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (tied) Text(stringResource(R.string.antenna_tie), color = palette.primary,
            fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 17.sp)
        val local = if (pairs.isEmpty()) fallback?.first.orEmpty() else pairs.map { it.broadcast }
        val online = if (pairs.isEmpty()) fallback?.second.orEmpty() else pairs.map { it.online }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                ListingColumn(stringResource(R.string.antenna_title), local)
            }
            Column(Modifier.weight(1f)) {
                if (match != null) ListingColumn(match.name, online)
                else Text(stringResource(R.string.antenna_pick_help), color = palette.onSurfaceVariant, fontSize = 15.sp)
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.buttons_ok), color = palette.primary, fontWeight = FontWeight.Bold)
            Text(action, Modifier.weight(1f), color = palette.onSurface, fontSize = 14.sp, maxLines = 2)
            val onward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) "←  " else "→  "
            if (showNext) Text(onward + stringResource(R.string.server_continue), fontSize = 14.sp, color = palette.primary)
            Text("↩  " + stringResource(R.string.common_back), fontSize = 14.sp, color = palette.onSurfaceVariant)
        }
    }
}

@Composable
private fun ListingColumn(label: String, listings: List<StationGuide.Listing>) {
    val palette = MaterialTheme.colorScheme
    val day = remember(LocalConfiguration.current) { SimpleDateFormat("EEE", Locale.getDefault()) }
    Text(label, color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (listings.isEmpty()) Text(stringResource(R.string.guide_no_info), color = palette.onSurfaceVariant, fontSize = 14.sp)
    for (item in listings) {
        Spacer(Modifier.height(7.dp))
        HorizontalDivider(color = palette.onSurface.copy(alpha = 0.15f))
        Spacer(Modifier.height(6.dp))
        Text("${day.format(Date(item.start))}  ${formatTime(item.start)}–${formatTime(item.end)}",
            color = palette.onSurfaceVariant, fontSize = 14.sp, lineHeight = 17.sp, maxLines = 1)
        Text(item.title, fontSize = 16.sp, lineHeight = 19.sp, color = palette.onSurface,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Use the same receiver preview while comparing alternatives. Bound the attached remote targets
 * even for a national XMLTV file with thousands of channels. */
@Composable
internal fun GuideChoices(
    station: TerrestrialChannel, programme: String, feed: Long, review: StationGuide.Review,
    selected: StationGuide.Suggestion?, used: Map<String, String>, cancel: () -> Unit,
    choose: (StationGuide.Suggestion?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var start by remember { mutableIntStateOf(0) }
    val title = stringResource(R.string.diag_copies_choose)
    val search = stringResource(R.string.guide_mapping_search)
    val help = stringResource(R.string.antenna_pick_help)
    if (editing) {
        var text by remember { mutableStateOf(query) }
        val field = remember { FocusRequester() }
        fun submit() {
            start = 0
            query = text.trim()
            editing = false
        }
        BackHandler { editing = false }
        LaunchedEffect(Unit) { field.focusWhenReady() }
        Column(Modifier.fillMaxSize().padding(48.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            RemoteTextField(text, { text = it.take(120) }, modifier = Modifier.focusRequester(field),
                label = { Text(search) }, singleLine = true, onSubmit = ::submit)
            Button(onClick = ::submit) {
                Text(stringResource(R.string.nav_search))
            }
        }
        return
    }
    val choices = remember(review, station, query, used) { review.choices(station, query, used.keys) }
    val rows = mutableListOf<TunerSetting>()
    rows += TunerSetting("search", search, help, value = query.ifEmpty { null }) { editing = true }
    rows += TunerSetting("skip", stringResource(if (station.publishedTv) R.string.antenna_unmatched else R.string.antenna_keep), help, subtitle = station.name,
        openOnRight = false, panel = {
            MatchPanel(station, null, programme, feed, stringResource(if (station.publishedTv) R.string.antenna_unmatched else R.string.antenna_keep))
        }) { choose(null) }
    val count = 32
    if (start > 0) rows += TunerSetting("prev", stringResource(R.string.radio_previous), help) { start -= count }
    val shown = choices.drop(start).take(count)
    for (option in shown) {
        val hits = option.evidence.size
        val detail = when {
            option.guide in used -> stringResource(R.string.antenna_used) + " · " + used[option.guide]
            hits > 0 -> stringResource(R.string.antenna_possible) + " · " + option.evidence.first().broadcast.title
            else -> null
        }
        rows += TunerSetting("channel/${option.guide}", option.name, help, chosen = option.guide == selected?.guide,
            subtitle = detail, panel = {
                MatchPanel(station, option, programme, feed, stringResource(R.string.parental_pin_confirm),
                    tied = hits > 0 && choices.count { it.evidence.size == hits } > 1)
            }) { choose(option) }
    }
    if (start + count < choices.size) rows += TunerSetting("next", stringResource(R.string.radio_next), help,
        value = "${start + count} / ${choices.size}") { start += count }
    if (choices.isEmpty()) rows += TunerSetting("empty", stringResource(R.string.guide_mapping_no_results), help) {
        editing = true
    }
    key(start, query) {
        val first = shown.firstOrNull { it.guide == selected?.guide }
            ?: shown.firstOrNull { it.guide !in used && (it.evidence.isNotEmpty() || query.isNotBlank() || start > 0) }
        val initial = first?.let { "channel/${it.guide}" } ?: if (shown.isEmpty()) "empty" else "search"
        TunerMenu(title, rows, cancel, initial)
    }
}
