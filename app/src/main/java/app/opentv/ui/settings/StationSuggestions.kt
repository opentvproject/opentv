/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.antenna.TunerGuideNames
import app.opentv.data.antenna.StationGuide
import app.opentv.data.antenna.TerrestrialChannel
import app.opentv.ui.RemoteTextField
import app.opentv.ui.focusWhenReady
import app.opentv.ui.EpgViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.material.icons.filled.Settings
import kotlinx.coroutines.CancellationException

@Composable
internal fun StationSuggestions(
    stations: List<TerrestrialChannel>,
    titles: Map<Long, String>,
    cancel: () -> Unit,
    lineup: List<TerrestrialChannel> = stations,
    accept: (List<TerrestrialChannel>) -> Unit,
) {
    val context = LocalContext.current
    val named = stations.all { it.publishedTv }
    val detected = remember { StationGuide.defaults() }
    val guides: EpgViewModel = viewModel()
    val ui by guides.ui.collectAsState()
    val enabled = ui.feeds.filter { it.enabled }
    var chosen by remember { mutableStateOf(stations.mapNotNull { it.guide?.feedId }.distinct().singleOrNull()) }
    val feed = StationGuide.preferred(enabled, chosen, detected.country)
    val settings = remember(context) { AppSettings.get(context) }
    var area by remember(feed?.id) {
        mutableStateOf(detected.copy(region = feed?.let { settings.antennaRegion(it.id) } ?: detected.region))
    }
    fun selectRegion(value: String) {
        area = area.copy(region = value)
        feed?.let { settings.setAntennaRegion(it.id, value) }
    }
    var reviewed by remember { mutableStateOf<Long?>(null) }
    var page by remember { mutableStateOf("area") }
    var review by remember { mutableStateOf(StationGuide.Review()) }
    val results = remember { mutableStateMapOf<Long, StationGuide.Suggestion>() }
    var current by remember { mutableLongStateOf(stations.first().id) }
    var picking by remember { mutableStateOf(false) }
    val unmatched = stringResource(R.string.antenna_unmatched)
    val choose = stringResource(R.string.diag_copies_choose)
    val next = stringResource(R.string.server_continue)
    val title = stringResource(if (named) R.string.guide_mapping_title else R.string.antenna_names)
    val help = stringResource(if (named) R.string.tuner_match_help else R.string.antenna_names_help)
    val guide = stringResource(R.string.settings_guide_title)
    val region = stringResource(R.string.antenna_region)
    val all = stringResource(R.string.vod_all)

    fun back() {
        page = when (page) {
            "area" -> return cancel()
            "review" -> if (picking) { picking = false; "review" } else "area"
            "online", "save" -> "review"
            "custom" -> "region"
            else -> "area"
        }
    }
    val rows = mutableListOf<TunerSetting>()
    var initial = ""
    // A switch or removal must not apply this review to the next available guide.
    if (page in listOf("loading", "review", "online", "save") && (feed == null || reviewed != feed.id)) {
        LaunchedEffect(Unit) { page = "area" }
        return
    }
    // The feed list loads asynchronously. Once it arrives, focus the first action even if
    // the settings shortcut was provisionally selected while no source was visible.
    key(page, feed?.id) {
        when (page) {
            "area" -> {
                if (feed != null) {
                    val busy = ui.updates.downloading?.feedId == feed.id || feed.id in ui.updates.waiting
                    val ready = feed.lastSyncMillis > 0 && feed.programmeCount > 0
                    val status = when {
                        busy -> stringResource(R.string.epg_updating)
                        ready -> feed.name
                        feed.lastFailed -> stringResource(R.string.epg_failed)
                        else -> stringResource(R.string.epg_never)
                    }
                    rows += TunerSetting("search", if (ready || busy) title else stringResource(R.string.epg_update),
                        if (ready) help else stringResource(R.string.antenna_guide_help), Icons.Filled.LiveTv, value = status, subtitle = if (ready && !busy) null else feed.name,
                        openOnRight = false, okLabel = stringResource(if (ready) R.string.prefix_review else R.string.epg_update)) {
                        if (!busy && ready) {
                            reviewed = feed.id
                            page = "loading"
                        } else if (!busy) guides.update(feed)
                    }
                    if (enabled.size > 1) {
                        rows += TunerSetting("source", guide, help, value = feed.name) { page = "source" }
                    }
                    rows += TunerSetting("region", region, help, value = area.region.ifEmpty { all }) { page = "region" }
                }
                rows += TunerSetting("settings", if (feed == null) stringResource(R.string.epg_add_guide) else guide,
                    stringResource(R.string.antenna_guide_help), Icons.Filled.Settings, value = if (feed == null) guide else stringResource(R.string.nav_settings)) { page = "settings" }
                if (named) rows += TunerSetting("cancel", stringResource(R.string.common_cancel), help) { cancel() }
                else rows += TunerSetting("reviewStations", stringResource(R.string.prefix_review),
                    stringResource(R.string.antenna_review), Icons.Filled.LiveTv,
                    value = stringResource(R.string.common_channels) + " · " + stations.size,
                    okLabel = stringResource(R.string.prefix_review)) { cancel() }
            }
            "settings" -> {
                BackHandler { back() }
                EpgSettingsScreen(onBack = { back() }, viewModel = guides)
            }
            "source" -> {
                initial = feed?.id.toString()
                for (option in enabled) {
                    rows += TunerSetting(option.id.toString(), option.name, help, chosen = option.id == feed?.id) {
                        chosen = option.id
                        back()
                    }
                }
                if (enabled.isEmpty()) LaunchedEffect(Unit) { back() }
            }
            "region" -> {
                initial = area.region.ifEmpty { "all" }
                rows += TunerSetting("all", all, help, chosen = area.region.isEmpty()) {
                    selectRegion("")
                    back()
                }
                rows += TunerSetting("custom", stringResource(R.string.common_edit), help) { page = "custom" }
                val cities = remember(area) { (StationGuide.regions(area.country) + area.region).filter { it.isNotEmpty() }.distinct().sorted() }
                for (city in cities) {
                    rows += TunerSetting("city/$city", city, help, chosen = city == area.region) {
                        selectRegion(city)
                        back()
                    }
                }
                if (area.region.isNotEmpty()) initial = "city/${area.region}"
            }
            "custom" -> {
                BackHandler { back() }
                var text by remember { mutableStateOf(area.region) }
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.focusWhenReady() }
                Column(Modifier.fillMaxSize().padding(48.dp), verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    RemoteTextField(text, { text = it.take(64) }, modifier = Modifier.focusRequester(focus),
                        label = { Text(region) }, singleLine = true)
                    Button(onClick = { selectRegion(text.trim()); page = "area" }) {
                        Text(stringResource(R.string.common_done))
                    }
                }
            }
            "loading" -> {
                BackHandler { back() }
                LaunchedEffect(Unit) {
                    try {
                        val id = checkNotNull(reviewed)
                        review = if (named) TunerGuideNames.review(ServiceLocator.get(context).database, stations, id, area.region, lineup)
                            else StationGuide.suggest(context, stations, id, area.region)
                        results.clear()
                        results.putAll(if (named) review.automatic else review.initial(stations, id))
                        current = stations.first().id
                        page = "review"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Toast.makeText(context, R.string.epg_failed, Toast.LENGTH_LONG).show()
                        back()
                    }
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.epg_matching))
                        Button(onClick = { back() }) { Text(stringResource(R.string.common_cancel)) }
                    }
                }
            }
            "review" -> {
                val source = checkNotNull(feed)
                val summary = stringResource(R.string.epg_matched, results.size, stations.size)
                val station = stations.first { it.id == current }
                if (picking) {
                    val used = stations.filter { it.id != current }.mapNotNull { item ->
                        results[item.id]?.guide?.let { it to listOf(item.number, item.name).joinToString(" ").trim() }
                    }.toMap()
                    GuideChoices(station, titles[current].orEmpty(), source.id, review, results[current], used,
                        cancel = { picking = false }) { choice ->
                        if (choice == null) results.remove(current) else results[current] = choice
                        picking = false
                    }
                } else {
                    fun proceed() {
                        if (named) {
                            if (results.isEmpty()) back() else page = "save"
                        } else if (results.isEmpty()) accept(emptyList()) else page = "online"
                    }
                    initial = "match/$current"
                    rows += TunerSetting("next", next, if (named || results.isEmpty()) help else stringResource(R.string.antenna_offer),
                        Icons.Filled.LiveTv, subtitle = summary, okLabel = next) { proceed() }
                    val taken = results.values.mapTo(hashSetOf()) { it.guide }
                    for (item in stations) {
                        val match = results[item.id]
                        val programme = titles[item.id].orEmpty()
                        val name = listOf(item.number, item.name).filter(String::isNotBlank).joinToString("  ")
                        val hint = if (match?.inferred == true) stringResource(R.string.antenna_possible) else ""
                        val detail = listOf(hint, name.takeUnless { it == match?.name }.orEmpty(), programme)
                            .filter(String::isNotBlank).joinToString("  ·  ")
                        rows += TunerSetting("match/${item.id}", match?.name ?: name, choose,
                            value = if (match == null) unmatched else null, chosen = match != null,
                            subtitle = if (match == null) programme.ifBlank { choose } else detail.takeIf { it.isNotBlank() },
                            panel = {
                                // Only for the row with the highlight, for there can be a thousand of them.
                                val options = remember(review, item, taken) { review.ranked(item, taken) }
                                val tied = options.size > 1 && options[0].evidence.size == options[1].evidence.size
                                MatchPanel(item, match ?: options.firstOrNull(), programme, source.id, choose,
                                    possible = match == null || match.inferred, showNext = true, tied = match == null && tied)
                            }) {
                            current = item.id
                            picking = true
                        }
                    }
                    TunerMenu(summary, rows, { back() }, initial, onRight = { proceed() })
                }
            }
            "save" -> {
                val source = checkNotNull(feed)
                val summary = stringResource(R.string.epg_matched, results.size, stations.size)
                rows += TunerSetting("save", stringResource(R.string.common_save), help,
                    Icons.Filled.LiveTv, value = source.name, subtitle = summary, openOnRight = false,
                    okLabel = stringResource(R.string.common_save)) {
                    accept(stations.mapNotNull { station ->
                        results[station.id]?.let { station.copy(guide = StationGuide.Link(source.id, it.guide)) }
                    })
                }
                rows += TunerSetting("back", stringResource(R.string.common_back), help) { back() }
            }
            "online" -> {
                val names = stations.mapNotNull { results[it.id]?.name }.joinToString("  ·  ")
                val question = stringResource(R.string.antenna_offer)
                for (online in listOf(true, false)) {
                    rows += TunerSetting("use/$online", stringResource(if (online) R.string.antenna_online else R.string.antenna_labels),
                        (if (online) question else stringResource(R.string.antenna_labels_help)) + "\n\n" + names,
                        Icons.Filled.LiveTv, subtitle = if (online) feed?.name else stringResource(R.string.antenna_title),
                        openOnRight = false, okLabel = stringResource(R.string.prefix_review)) {
                        accept(stations.mapNotNull { station ->
                            val match = results[station.id] ?: return@mapNotNull null
                            station.copy(name = match.name, guide = if (online) StationGuide.Link(checkNotNull(reviewed), match.guide) else null)
                        })
                    }
                }
                rows += TunerSetting("back", stringResource(R.string.common_back), question,
                    okLabel = stringResource(R.string.common_back)) { back() }
            }
        }
        if (page != "review" && rows.isNotEmpty()) {
            val heading = when (page) {
                "region" -> region
                "source", "online" -> guide
                else -> title
            }
            TunerMenu(heading, rows, { back() }, initial.ifEmpty { rows.first().id })
        }
    }
}
