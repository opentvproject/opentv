/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import app.opentv.ui.ChoiceChip
import app.opentv.ui.OnOffSwitch
import app.opentv.ui.RemoteTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.work.SyncWorker
import app.opentv.data.model.EpgFeed
import app.opentv.data.repo.EpgRepository
import app.opentv.data.repo.GuideUpdates
import app.opentv.ui.EpgViewModel
import app.opentv.ui.ScreenHeader
import app.opentv.ui.isCompactWidth
import java.text.NumberFormat

/**
 * Guide settings: where guide data comes from.
 *
 * Three kinds of feed share the list — the provider's own guide, the curated free sources
 * shipped with the app (off by default; enabling one is one click), and any XMLTV URL the
 * user adds. Every enabled feed merges into a single guide, and each row shows its last
 * sync outcome, because "the guide silently didn't update" is the failure this whole app
 * exists to avoid.
 *
 * The switch decides whether a guide is seen, and the button beside it when it is downloaded.
 */
@Composable
fun EpgSettingsScreen(
    onBack: () -> Unit,
    viewModel: EpgViewModel = viewModel(),
) {
    val ui by viewModel.ui.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }
    // Which provider a new URL is filed under; null files it under no provider.
    var newForSource by remember { mutableStateOf<Long?>(null) }
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    // Null until the provider list has loaded, so no provider guide looks orphaned meanwhile.
    val loadedSources by graph.sourceRepository.observeAll().collectAsState(initial = null)
    val sources = loadedSources.orEmpty()
    val providerIds = loadedSources?.mapTo(HashSet()) { it.id }
    val refreshHours by graph.settings.epgRefreshHours.collectAsState()
    val offsetCount = graph.settings.epgOffsets.collectAsState().value.size

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        ScreenHeader(stringResource(R.string.settings_guide_title)) {
            // Never dimmed: that would take the remote's focus off it as soon as it is pressed.
            OutlinedButton(onClick = { viewModel.updateAll() }) { Text(stringResource(R.string.epg_update_all)) }
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }

        overallLine(ui.updates, ui.feeds)?.let { line ->
            Spacer(Modifier.height(8.dp))
            Text(
                line,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.epg_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(max = 720.dp),
        )
        Spacer(Modifier.height(16.dp))

        ui.suggestion?.let { feedName ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        stringResource(R.string.epg_suggestion_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.epg_suggestion_body, feedName),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { viewModel.acceptSuggestion() }) {
                            Text(stringResource(R.string.epg_suggestion_accept))
                        }
                        TextButton(onClick = { viewModel.dismissSuggestion() }) {
                            Text(stringResource(R.string.epg_suggestion_dismiss))
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "refresh-interval") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(stringResource(R.string.epg_refresh_title), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.epg_refresh_note),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        ChoiceChips(
                            options = EPG_REFRESH_CHOICES.map { it to stringResource(R.string.epg_refresh_hours, it) },
                            selected = refreshHours,
                            onSelect = { hours ->
                                graph.settings.setEpgRefreshHours(hours)
                                SyncWorker.schedule(context, intervalChanged = true)
                            },
                        )
                        if (offsetCount > 0) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                pluralStringResource(R.plurals.epg_offsets_in_use, offsetCount, offsetCount),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            items(ui.feeds, key = { it.id }) { feed ->
                FeedRow(
                    feed = feed,
                    updates = ui.updates,
                    providerName = feed.providerSourceId?.takeIf { feed.url != null }
                        ?.let { id -> sources.firstOrNull { it.id == id }?.name },
                    removable = isRemovableFeed(feed, providerIds),
                    onToggle = { enabled -> viewModel.setEnabled(feed, enabled) },
                    onUpdate = { viewModel.update(feed) },
                    onCancel = { viewModel.cancelUpdate(feed) },
                    onRemove = { viewModel.remove(feed) },
                )
            }

            item {
                Spacer(Modifier.height(8.dp))
                if (!showAdd) {
                    OutlinedButton(onClick = { showAdd = true }) { Text(stringResource(R.string.epg_add_own)) }
                } else {
                    Card {
                        val listed = ui.feeds.firstOrNull { it.url == newUrl.trim() }
                        Column(Modifier.padding(16.dp)) {
                            RemoteTextField(
                                value = newName,
                                onValueChange = { newName = it },
                                label = { Text(stringResource(R.string.epg_name_optional)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            RemoteTextField(
                                value = newUrl,
                                onValueChange = { newUrl = it },
                                label = { Text(stringResource(R.string.epg_xmltv_url)) },
                                supportingText = listed?.let {
                                    {
                                        Text(
                                            stringResource(R.string.epg_already_listed, it.name),
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (sources.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    stringResource(R.string.epg_for_provider),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                ChoiceChips(
                                    options = listOf<Pair<Long?, String>>(null to stringResource(R.string.epg_for_all_providers)) +
                                        sources.map { it.id to it.name },
                                    selected = newForSource,
                                    onSelect = { newForSource = it },
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        viewModel.addCustom(newName, newUrl, newForSource)
                                        newName = ""; newUrl = ""; newForSource = null; showAdd = false
                                    },
                                    enabled = newUrl.isNotBlank() && listed == null,
                                ) { Text(stringResource(R.string.epg_add_guide)) }
                                TextButton(onClick = { showAdd = false }) { Text(stringResource(R.string.common_cancel)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The line at the top: how far all of it is, or how it went. Null when there is nothing to tell. */
@Composable
private fun overallLine(updates: GuideUpdates.State, feeds: List<EpgFeed>): String? {
    val downloading = updates.downloading
    val result = updates.result
    return when {
        downloading != null -> {
            val name = feeds.firstOrNull { it.id == downloading.feedId }?.name.orEmpty()
            if (updates.total > 1) {
                stringResource(R.string.epg_updating_of, updates.position, updates.total, name)
            } else {
                stringResource(R.string.epg_updating_one, name)
            }
        }
        updates.waiting.isNotEmpty() -> stringResource(R.string.epg_updating)
        updates.matching -> stringResource(R.string.epg_matching)
        // Before there are any channels, "0 of 0" says nothing.
        result == null || result.total == 0 -> null
        else -> {
            // As many as there are rows that say so.
            val failed = feeds.count { it.enabled && it.lastFailed }
            listOfNotNull(
                stringResource(R.string.epg_matched, result.matched, result.total),
                if (failed > 0) pluralStringResource(R.plurals.epg_n_failed, failed, failed) else null,
            ).joinToString(SEPARATOR)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeedRow(
    feed: EpgFeed,
    updates: GuideUpdates.State,
    providerName: String?,
    removable: Boolean,
    onToggle: (Boolean) -> Unit,
    onUpdate: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
) {
    val progress = updates.downloading?.takeIf { it.feedId == feed.id }?.progress
    val waiting = feed.id in updates.waiting
    val updating = progress != null || waiting

    // Every row has the same buttons, so a screen reader has to say whose they are.
    fun Modifier.named(label: String) = semantics { contentDescription = "$label, ${feed.name}" }

    @Composable
    fun Actions() {
        if (removable) {
            val remove = stringResource(R.string.common_remove)
            TextButton(onClick = onRemove, modifier = Modifier.named(remove)) { Text(remove) }
        }
        // One button with two meanings and not two buttons, so that the remote stays on it.
        val label = stringResource(if (updating) R.string.common_cancel else R.string.epg_update)
        OutlinedButton(
            onClick = if (updating) onCancel else onUpdate,
            enabled = feed.enabled || updating,
            modifier = Modifier.widthIn(min = 112.dp).named(label),
        ) {
            Text(label)
        }
        OnOffSwitch(
            checked = feed.enabled,
            onCheckedChange = onToggle,
            modifier = Modifier.semantics { contentDescription = feed.name },
        )
    }

    Card {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(feed.name, style = MaterialTheme.typography.titleMedium)
                    if (providerName != null) {
                        Text(
                            stringResource(R.string.epg_extra_for_provider, providerName),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    FeedStatus(feed, waiting, progress)
                }
                if (!isCompactWidth()) Actions()
            }
            progress?.fraction?.let { fraction ->
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            }
            // Beside the buttons, a narrow phone has no room left for the guide's name. In some languages
            // it hasn't even for all the buttons, and those go on to a second line.
            if (isCompactWidth()) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                ) { Actions() }
            }
        }
    }
}

/** What is happening to a guide, or else how its last update went. A guide that fails must say so here. */
@Composable
private fun FeedStatus(feed: EpgFeed, waiting: Boolean, progress: EpgRepository.Progress?) {
    val failed = feed.enabled && feed.lastFailed && !waiting && progress == null
    if (failed) {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(stringResource(R.string.epg_failed)) }
                if (feed.lastResult.isNotEmpty()) append(SEPARATOR + feed.lastResult)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
    val updated = if (feed.lastSyncMillis > 0) stringResource(R.string.epg_updated, ago(feed.lastSyncMillis)) else null
    val line = when {
        progress != null -> downloadingText(progress)
        waiting -> stringResource(R.string.epg_waiting)
        !feed.enabled -> listOfNotNull(stringResource(R.string.epg_off), updated).joinToString(SEPARATOR)
        failed -> updated
        updated == null -> stringResource(R.string.epg_never)
        // Updated by a version that didn't count, or nothing in it was recent enough to keep.
        feed.programmeCount == 0 -> updated
        else -> updated + SEPARATOR +
            pluralStringResource(R.plurals.epg_n_programmes, feed.programmeCount, grouped(feed.programmeCount)) + ", " +
            pluralStringResource(R.plurals.epg_n_channels, feed.channelCount, grouped(feed.channelCount))
    }
    if (line != null) {
        Text(
            line,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun downloadingText(progress: EpgRepository.Progress): String {
    val fraction = progress.fraction
    return when {
        fraction != null -> stringResource(R.string.vod_downloading_pct, (fraction * 100).toInt())
        // No answer yet, or one that doesn't say how much there is and of which nothing has been saved so far.
        progress.programmes == 0 -> stringResource(R.string.server_connecting)
        else -> pluralStringResource(R.plurals.epg_so_far, progress.programmes, grouped(progress.programmes))
    }
}

private fun grouped(number: Int): String = NumberFormat.getIntegerInstance().format(number)

private const val SEPARATOR = " · "

/**
 * Whether a guide row gets a Remove button. User-added feeds (extra provider URLs included) can be
 * removed; the built-in ones and a provider's own guide are only toggled — except a provider guide
 * whose provider is gone, which nothing else would ever clear (issue #109). [providerIds] is null
 * until the provider list has loaded.
 */
internal fun isRemovableFeed(feed: EpgFeed, providerIds: Set<Long>?): Boolean = when {
    feed.builtIn -> false
    feed.url != null -> true
    feed.providerSourceId == null -> true
    else -> providerIds != null && feed.providerSourceId !in providerIds
}

/** How often the background refresh may run, in hours. */
private val EPG_REFRESH_CHOICES = listOf(3, 6, 12, 24)

/** A wrapping row of single-choice chips — d-pad friendly, and short enough for a phone. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> ChoiceChips(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((value, label) in options) {
            ChoiceChip(
                selected = value == selected,
                onClick = { onSelect(value) },
                label = label,
            )
        }
    }
}
