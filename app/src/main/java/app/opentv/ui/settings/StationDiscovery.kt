/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.opentv.R
import app.opentv.data.antenna.StationMap
import app.opentv.data.antenna.TerrestrialChannel
import app.opentv.data.model.ChannelNumber
import app.opentv.ui.RemoteTextField
import app.opentv.ui.focusWhenReady
import app.opentv.ui.player.AntennaVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** No persistent change until the viewer accepts the reviewed list. */
@Composable
internal fun StationDiscovery(candidates: List<StationMap.Candidate>, finish: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val found = remember { candidates.filter { it.saved }.map { it.station }.toMutableStateList() }
    val pending = remember { candidates.filterNot { it.saved } }
    val titles = remember { candidates.associate { it.station.id to it.programme } }
    val fallback = stringResource(R.string.antenna_title)
    val title = stringResource(R.string.antenna_map)
    var index by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<TerrestrialChannel?>(null) }
    var selectedRow by remember { mutableStateOf("save") }
    var saving by remember { mutableStateOf(false) }
    val active by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    BackHandler { if (!saving) finish(false) }
    if (index < pending.size) {
        val i = index
        val candidate = pending[i]
        val stop = remember { FocusRequester() }
        fun advance(row: TerrestrialChannel?) {
            if (index != i) return
            if (row != null) {
                val number = row.number.takeUnless { value ->
                    found.any { ChannelNumber.parse(it.number) == ChannelNumber.parse(value) }
                }.orEmpty()
                // A local label is not an RF channel number. Leave the number field blank.
                val name = row.name.ifBlank {
                    val used = found.mapTo(hashSetOf()) { it.name }
                    generateSequence(found.size + 1) { it + 1 }
                        .map { "$fallback · $it" }.first { it !in used }
                }
                found.add(row.copy(name = name, number = number))
            }
            index++
        }
        LaunchedEffect(Unit) { stop.focusWhenReady() }
        // Many stations take minutes, in which nobody presses anything.
        app.opentv.core.KeepScreenAwake()
        val palette = MaterialTheme.colorScheme
        Row(Modifier.fillMaxSize().background(palette.surface).padding(36.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1.25f).aspectRatio(16f / 9f)) {
                if (active == Lifecycle.State.RESUMED) key(candidate.station.key) {
                    LaunchedEffect(Unit) { delay(10_000); advance(null) }
                    AntennaVideo(candidate.station.channel(i), audible = false, candidate = candidate.station,
                        onChecked = ::advance)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(title, fontSize = 20.sp, color = palette.primary)
                Text("${i + 1} / ${pending.size}", fontSize = 28.sp, color = palette.onSurface)
                LinearProgressIndicator(progress = { (i + 1f) / pending.size }, modifier = Modifier.fillMaxWidth())
                Text(candidate.programme, maxLines = 2, fontSize = 18.sp, color = palette.onSurface)
                Button(onClick = { index = pending.size }, modifier = Modifier.focusRequester(stop)) {
                    Text(stringResource(R.string.common_stop))
                }
            }
        }
        return
    }
    val rows = mutableListOf<TunerSetting>()
    val excluded = remember { mutableStateListOf<Long>() }
    val selected = found.filterNot { it.id in excluded }
    var matching by remember { mutableStateOf(found.isNotEmpty()) }
    if (matching) {
        StationSuggestions(selected, titles, { selectedRow = "save"; matching = false }) { confirmed ->
            for (station in confirmed) found[found.indexOfFirst { it.id == station.id }] = station
            selectedRow = "save"
            matching = false
        }
        return
    }
    if (found.isEmpty()) {
        rows += TunerSetting("back", stringResource(R.string.guide_no_channels_title),
            stringResource(R.string.antenna_help), Icons.Filled.LiveTv) { finish(false) }
    } else {
        rows += TunerSetting("save", stringResource(R.string.common_save), stringResource(R.string.antenna_review),
            Icons.Filled.Save, value = "${selected.size} / ${found.size}", openOnRight = false,
            okLabel = stringResource(R.string.common_save)) {
            if (!saving && selected.isNotEmpty()) {
                saving = true
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { StationMap.save(context, selected) }
                    saving = false
                    if (ok) finish(true)
                    else Toast.makeText(context, R.string.antenna_map_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
        if (selected.isNotEmpty()) {
            rows += TunerSetting("names", stringResource(R.string.antenna_names),
                stringResource(R.string.antenna_names_help), Icons.Filled.LiveTv) {
                if (!saving) {
                    selectedRow = "names"
                    matching = true
                }
            }
            if (selected.any { it.guide != null }) {
                rows += TunerSetting("online", stringResource(R.string.antenna_online),
                    stringResource(R.string.antenna_offer), checked = true, openOnRight = false) {
                    if (!saving) found.indices.forEach { i -> found[i] = found[i].copy(guide = null) }
                }
            }
        }
        for (station in found) {
            val included = station.id !in excluded
            val name = listOf(station.number, station.name).filter(String::isNotBlank).joinToString("  ")
            rows += TunerSetting("station/${station.id}", name, titles[station.id].orEmpty(), Icons.Filled.LiveTv,
                value = stringResource(if (included) R.string.common_edit else R.string.addons_add),
                okLabel = stringResource(if (included) R.string.common_edit else R.string.addons_add)) {
                if (!saving) {
                    selectedRow = "station/${station.id}"
                    if (included) editing = station else excluded.remove(station.id)
                }
            }
        }
    }
    val station = editing
    if (station == null) {
        TunerMenu(stringResource(R.string.prefix_review), rows, { if (!saving) finish(false) }, initial = selectedRow)
    } else {
        EditStation(station, titles[station.id].orEmpty(), found, onCancel = { editing = null }, onRemove = {
            excluded.add(station.id)
            editing = null
        }) {
            found[found.indexOf(station)] = if (it.name != station.name) it.copy(guide = null) else it
            editing = null
        }
    }
}

@Composable
private fun EditStation(
    station: TerrestrialChannel,
    programme: String,
    stations: List<TerrestrialChannel>,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    onSave: (TerrestrialChannel) -> Unit,
) {
    var name by remember { mutableStateOf(station.name) }
    var number by remember { mutableStateOf(station.number) }
    val valid = number.isBlank() || (StationMap.validNumber(number) && stations.none {
        it.id != station.id && ChannelNumber.parse(it.number) == ChannelNumber.parse(number)
    })
    val first = remember { FocusRequester() }
    val done = remember { FocusRequester() }
    val active by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val palette = MaterialTheme.colorScheme
    BackHandler(onBack = onCancel)
    Row(Modifier.fillMaxSize().background(palette.surface).padding(36.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                if (active == Lifecycle.State.RESUMED) {
                    AntennaVideo(station.channel(0), audible = false, candidate = station)
                }
            }
            Text(programme, maxLines = 2, color = palette.onSurface, fontSize = 18.sp)
        }
        Column(Modifier.weight(1.1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.common_edit), color = palette.primary, fontSize = 23.sp)
            RemoteTextField(name, { name = it.filterNot(Char::isISOControl).take(120) },
                modifier = Modifier.fillMaxWidth().focusRequester(first), singleLine = true,
                label = { Text(stringResource(R.string.mv_name)) })
            RemoteTextField(number, { number = it.take(9) }, modifier = Modifier.fillMaxWidth()
                .focusProperties { if (valid && name.isNotBlank()) down = done }, singleLine = true,
                label = { Text(stringResource(R.string.zap_pad_hint)) })
            if (!valid) Text(stringResource(R.string.antenna_number_error), color = palette.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(modifier = Modifier.focusRequester(done),
                    onClick = { onSave(station.copy(name = name.trim(), number = number.trim())) },
                    enabled = valid && name.isNotBlank()) { Text(stringResource(R.string.common_done)) }
                TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
                TextButton(onClick = onRemove) { Text(stringResource(R.string.common_remove), color = palette.error) }
            }
        }
    }
    LaunchedEffect(Unit) { first.focusWhenReady() }
}
