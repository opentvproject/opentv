/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import app.opentv.data.antenna.Antenna
import app.opentv.data.antenna.TunerGuideNames
import app.opentv.data.antenna.DelayedGuide
import kotlinx.coroutines.CancellationException
import app.opentv.data.antenna.StationMap
import app.opentv.data.antenna.TerrestrialChannel
import app.opentv.data.antenna.READ_LISTINGS
import app.opentv.data.antenna.ANTENNA_ID
import app.opentv.core.ServiceLocator
import app.opentv.core.PlayRequests
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.opentv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class DeviceInput(val id: String, val label: String, val setup: Intent?)
private data class Reception(
    val inputs: List<DeviceInput>,
    val stations: List<TerrestrialChannel>?,
    val candidates: List<StationMap.Candidate> = emptyList(),
    val unmatched: List<TerrestrialChannel> = emptyList(),
    val delays: List<DelayedGuide.Pairing> = emptyList(),
    val hasSchedule: Boolean = false,
    /** Whether the tuner's channels are in Live TV, which they stay while Android has none. */
    val listed: Boolean = false,
    val mapped: Boolean = false,
    val failed: Boolean = false,
)

private suspend fun loadReception(context: Context): Reception {
    val db = ServiceLocator.get(context).database
    suspend fun listed() = db.channels().countForSource(ANTENNA_ID) > 0
    val inputs = try {
        context.getSystemService(TvInputManager::class.java)?.tvInputList.orEmpty()
            .filter { it.type == TvInputInfo.TYPE_TUNER }
            .map { DeviceInput(it.id, it.loadLabel(context)?.toString() ?: it.serviceInfo.packageName, it.createSetupIntent()) }
    } catch (_: RuntimeException) {
        return Reception(emptyList(), null, failed = true, listed = listed())
    }
    if (!Antenna.allowed(context)) return Reception(inputs, null)
    val stations = Antenna.refresh(context, db)
    val candidates = try {
        StationMap.candidates(context, inputs.map { it.id }.toSet())
    } catch (_: RuntimeException) {
        if (stations.isNullOrEmpty()) return Reception(inputs, null, failed = true, listed = listed())
        emptyList()
    }
    val channels = if (stations.isNullOrEmpty()) emptyMap() else
        db.channels().forSource(ANTENNA_ID).associateBy { it.streamId }
    val enabled = ServiceLocator.get(context).settings.delayedGuides.value
    val delays = DelayedGuide.pairings(stations.orEmpty()).filter {
        it.target.key in enabled || DelayedGuide.source(it, channels) != null
    }
    val unassigned = channels.filterValues { !it.hidden && it.epgOverrideId == null }.keys
    return Reception(inputs, stations, candidates,
        delays = delays,
        unmatched = stations.orEmpty().filter { it.publishedTv && it.key in unassigned && it.name.isNotBlank() },
        hasSchedule = !stations.isNullOrEmpty() && db.programmes().countForFeed(ANTENNA_ID) > 0,
        listed = listed(), mapped = StationMap.installed(context), failed = stations == null)
}

// The result depends on shared data, not the manufacturer. A hidden lineup can
// look exactly like a new receiver, so checking must never start a scan.
internal enum class AntennaStep { SCAN, CHECK, REVIEW, CHANNELS_ONLY, CHANNELS_AND_GUIDE }

internal fun antennaStep(
    stations: Boolean, candidates: Boolean, mapped: Boolean, openedSetup: Boolean, hasSchedule: Boolean,
) = when {
    stations -> if (hasSchedule) AntennaStep.CHANNELS_AND_GUIDE else AntennaStep.CHANNELS_ONLY
    candidates -> AntennaStep.REVIEW
    mapped || openedSetup -> AntennaStep.CHECK
    else -> AntennaStep.SCAN
}

/** The TV input owns the RF scan. Refresh on resume even when its setup returns RESULT_CANCELED. */
@Composable
internal fun AntennaScreen(onLiveTv: (() -> Unit)? = null, onBack: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    // Back from one of the pages below leads to the row that opened it.
    val places = rememberSaveableStateHolder()
    var revision by remember { mutableIntStateOf(0) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        denied = !it
        revision++
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        owner.lifecycle.addObserver(observer)
        val manager = context.getSystemService(TvInputManager::class.java)
        val callback = object : TvInputManager.TvInputCallback() {
            override fun onInputAdded(inputId: String) { revision++ }
            override fun onInputRemoved(inputId: String) { revision++ }
        }
        manager?.registerCallback(callback, android.os.Handler(context.mainLooper))
        onDispose {
            owner.lifecycle.removeObserver(observer)
            manager?.unregisterCallback(callback)
        }
    }
    var openedSetup by rememberSaveable { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val state by produceState<Reception?>(null, revision) {
        val result = withContext(Dispatchers.IO) { loadReception(context) }
        value = result
        if (checking) {
            checking = false
            if (result.inputs.isEmpty() || result.failed) {
                Toast.makeText(context, R.string.antenna_unavailable, Toast.LENGTH_SHORT).show()
            } else if (result.stations?.isEmpty() == true && result.candidates.isEmpty()) {
                Toast.makeText(context, R.string.guide_no_channels_title, Toast.LENGTH_SHORT).show()
            }
        }
    }
    fun open(intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
    fun unavailable() = Toast.makeText(context, R.string.antenna_unavailable, Toast.LENGTH_LONG).show()
    val data = state
    var review by remember { mutableStateOf<List<StationMap.Candidate>?>(null) }
    review?.let { candidates ->
        StationDiscovery(candidates) { saved ->
            review = null
            if (saved) revision++
        }
        return
    }
    var matchStations by remember { mutableStateOf<List<TerrestrialChannel>?>(null) }
    var saving by remember { mutableStateOf(false) }
    matchStations?.let { stations ->
        StationSuggestions(stations, emptyMap(), { if (!saving) matchStations = null }, data?.stations ?: stations) { choices ->
            if (!saving && choices.isNotEmpty()) {
                saving = true
                scope.launch {
                    try {
                        TunerGuideNames.save(ServiceLocator.get(context).database, choices)
                        matchStations = null
                        revision++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Toast.makeText(context, R.string.antenna_map_failed, Toast.LENGTH_LONG).show()
                    } finally {
                        saving = false
                    }
                }
            }
        }
        return
    }
    var guide by rememberSaveable { mutableStateOf(false) }
    if (guide) {
        BackHandler { guide = false }
        EpgSettingsScreen(onBack = { guide = false })
        return
    }
    val mapped = data?.mapped == true
    val step = if (data?.stations != null && data.inputs.isNotEmpty()) {
        antennaStep(data.stations.isNotEmpty(), data.candidates.isNotEmpty(), mapped, openedSetup, data.hasSchedule)
    } else null
    val readyToWatch = step == AntennaStep.CHANNELS_ONLY || step == AntennaStep.CHANNELS_AND_GUIDE
    val finish = onLiveTv.takeIf { readyToWatch }
    val empty = step == AntennaStep.SCAN || step == AntennaStep.CHECK
    val help = stringResource(if (empty) R.string.antenna_first else R.string.antenna_help)
    val route = stringResource(R.string.antenna_route)
    val setupLabel = stringResource(R.string.antenna_setup)
    val scan = stringResource(R.string.antenna_scan)
    val missing = stringResource(R.string.antenna_unavailable)
    val rows = mutableListOf<TunerSetting>()
    var confirmScan by remember { mutableStateOf(false) }
    fun launchSetup(intent: Intent) {
        confirmScan = false
        if (open(intent)) openedSetup = true else unavailable()
    }
    if (confirmScan) {
        val actions = mutableListOf<TunerSetting>()
        val cancel = TunerSetting("cancel", stringResource(R.string.common_cancel), help, openOnRight = false,
            okLabel = stringResource(R.string.common_cancel)) { confirmScan = false }
        // Let Android finish setting up the channels, including their visibility. Launching
        // some vendor scan activities directly leaves the whole new lineup hidden.
        val system = Intent(TvInputManager.ACTION_SETUP_INPUTS)
        val tuners = data?.inputs.orEmpty().filter { it.setup != null }
        val systemSetup = system.resolveActivity(context.packageManager) != null
        if (systemSetup || tuners.isEmpty()) {
            actions += TunerSetting("scan", setupLabel, route, Icons.Filled.Tv, openOnRight = false,
                okLabel = stringResource(R.string.server_continue)) {
                launchSetup(system)
            }
        }
        // A generic TV setup may always open the built-in receiver. Offer any
        // additional input's own advertised setup, including USB companion apps.
        for (tuner in tuners) {
            actions += TunerSetting("scan/${tuner.id}", tuner.label, route, Icons.Filled.Tv, value = setupLabel,
                openOnRight = false) {
                launchSetup(checkNotNull(tuner.setup))
            }
        }
        if (step == AntennaStep.SCAN) actions += cancel else actions.add(0, cancel)
        TunerMenu(scan, actions, { confirmScan = false })
        return
    }
    val scanRow = TunerSetting("setup", scan, if (step == AntennaStep.CHECK) route else help,
        Icons.Filled.Tv, openOnRight = false,
        okLabel = stringResource(R.string.server_continue)) { confirmScan = true }
    if (data == null || data.failed || data.inputs.isEmpty()) {
        val noInput = data != null && !data.failed
        rows += TunerSetting("refresh", stringResource(if (noInput) R.string.antenna_title else R.string.guide_cd_refresh),
            when {
                data == null -> stringResource(R.string.guide_loading_channels)
                noInput -> stringResource(R.string.antenna_usb)
                else -> missing
            }, Icons.Filled.Refresh, openOnRight = false, okLabel = stringResource(R.string.guide_cd_refresh)) {
            checking = true
            revision++
        }
    } else if (data.stations == null) {
        rows += TunerSetting("access", stringResource(R.string.antenna_title), stringResource(R.string.antenna_access),
            Icons.Filled.LiveTv, value = stringResource(if (denied) R.string.nav_settings else R.string.livetv_allow),
            openOnRight = false, okLabel = stringResource(if (denied) R.string.nav_settings else R.string.livetv_allow)) {
            if (!denied) access.launch(READ_LISTINGS)
            else if (!open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))) unavailable()
        }
    } else {
        val count = stringResource(R.string.common_channels) + " · " + data.stations.size
        val ready = stringResource(R.string.antenna_ready)
        if (finish != null) {
            rows += TunerSetting("live", stringResource(R.string.nav_live_tv), ready, Icons.Filled.LiveTv,
                value = count, activate = finish)
        }
        val settings = ServiceLocator.get(context).settings
        val enabled by settings.delayedGuides.collectAsState()
        val delayed = data.delays.mapTo(hashSetOf()) { it.target.key }
        val unmatched = data.unmatched.filterNot { it.key in enabled && it.key in delayed }
        if (unmatched.isNotEmpty()) {
            rows += TunerSetting("match", stringResource(R.string.guide_mapping_title),
                stringResource(R.string.tuner_match_help), Icons.Filled.LiveTv,
                value = stringResource(R.string.common_channels) + " · " + unmatched.size,
                okLabel = stringResource(R.string.prefix_review)) { matchStations = unmatched }
        }
        for (pair in data.delays) {
            val id = pair.target.key
            val checked = id in enabled
            rows += TunerSetting("delay/$id", pair.target.name,
                stringResource(R.string.tuner_delay_help, pair.original), Icons.Filled.Tv,
                subtitle = stringResource(R.string.settings_guide_title) + " · " + pair.original + " +1 h",
                checked = checked, openOnRight = false) {
                settings.setDelayedGuide(id, !checked)
            }
        }
        if (step == AntennaStep.CHANNELS_ONLY) {
            rows += TunerSetting("guide", stringResource(R.string.settings_guide_title),
                stringResource(R.string.antenna_no_schedule), Icons.Filled.Tv,
                subtitle = stringResource(R.string.settings_guide_subtitle)) { guide = true }
        }
        val names = data.inputs.associate { it.id to it.label }
        val groups = data.candidates.groupBy { it.station.input }
        val currentInput = data.candidates.firstOrNull { it.saved }?.station?.input
        val saved = data.candidates.filter { it.saved }
        if (saved.isNotEmpty()) {
            rows += TunerSetting("names", stringResource(R.string.antenna_names),
                stringResource(R.string.antenna_names_help), Icons.Filled.LiveTv,
                value = saved.size.toString(), okLabel = stringResource(R.string.prefix_review)) { review = saved }
        }
        for ((input, candidates) in groups) {
            if (currentInput != null && currentInput != input) continue
            rows += TunerSetting("discover/$input", stringResource(R.string.antenna_map),
                stringResource(R.string.antenna_map_help), Icons.Filled.LiveTv,
                value = "${names[input].orEmpty()} · ${candidates.size}", openOnRight = false,
                okLabel = stringResource(R.string.server_continue)) {
                review = candidates
            }
        }
        if (step == AntennaStep.SCAN) rows += scanRow
        rows += TunerSetting("refresh", stringResource(R.string.antenna_check),
            when {
                readyToWatch -> ready
                else -> stringResource(R.string.antenna_wait)
            },
            Icons.Filled.Refresh, value = count.takeIf { data.stations.isNotEmpty() && finish == null },
            subtitle = if (empty) stringResource(if (checking) R.string.guide_loading_channels
                else R.string.guide_no_channels_title) else null,
            openOnRight = false, okLabel = stringResource(R.string.guide_cd_refresh)) {
            if (empty) openedSetup = true
            checking = true
            revision++
        }
        if (step != AntennaStep.SCAN) rows += scanRow
        if (readyToWatch) {
            val idle by settings.idleAntennaGuide.collectAsState()
            rows += TunerSetting("idle", stringResource(R.string.antenna_idle), stringResource(R.string.antenna_idle_help),
                Icons.Filled.Refresh, checked = idle, openOnRight = false) { settings.setIdleAntennaGuide(!idle) }
        }
        if (mapped) {
            rows += TunerSetting("unmap", stringResource(R.string.antenna_unmap), stringResource(R.string.antenna_unmap_help),
                Icons.Filled.Refresh, openOnRight = false) {
                scope.launch {
                    withContext(Dispatchers.IO) { StationMap.remove(context) }
                    Antenna.putAway(ServiceLocator.get(context).database)
                    revision++
                }
            }
        }
        for (station in data.stations) {
            val label = listOf(station.number, station.name).filter { it.isNotBlank() }.joinToString("  ")
            rows += TunerSetting("station/${station.id}", label.ifBlank { "#${station.id}" },
                names[station.input].orEmpty(), Icons.Filled.LiveTv, openOnRight = false,
                okLabel = stringResource(R.string.guide_watch_label)) {
                scope.launch {
                    val db = ServiceLocator.get(context).database
                    val channel = db.channels().bySourceStream(ANTENNA_ID, station.key)
                    if (channel == null) unavailable() else PlayRequests.request(channel.id)
                }
            }
        }
    }
    if (data?.listed == true && data.stations.isNullOrEmpty()) {
        rows += TunerSetting("remove", stringResource(R.string.tuner_remove), stringResource(R.string.tuner_remove_help),
            Icons.Filled.Delete, openOnRight = false) {
            scope.launch {
                Antenna.putAway(ServiceLocator.get(context).database)
                revision++
            }
        }
    }
    places.SaveableStateProvider("rows") {
        TunerPage(stringResource(R.string.antenna_title) + " · DVB-T / C / S", rows, readyToWatch, finish ?: onBack)
    }
}

/**
 * Every step up to the first channels is a page of its own and starts on its first row, which is what to do next. Once
 * the channels are there it stays one page: its switches add and take away rows, and the highlight has to stay on the
 * switch that was pressed.
 */
@Composable
internal fun TunerPage(title: String, rows: List<TunerSetting>, ready: Boolean, onBack: () -> Unit) {
    val first = rows.first().id
    key(if (ready) "channels" else first) { TunerMenu(title, rows, onBack, first) }
}
