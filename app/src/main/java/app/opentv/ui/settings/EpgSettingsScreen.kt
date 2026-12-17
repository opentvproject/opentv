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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import app.opentv.ui.RemoteTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.work.SyncWorker
import app.opentv.data.model.EpgFeed
import app.opentv.ui.EpgViewModel
import app.opentv.ui.ScreenHeader

/**
 * Guide settings: where guide data comes from.
 *
 * Three kinds of feed share the list — the provider's own guide, the curated free sources
 * shipped with the app (off by default; enabling one is one click), and any XMLTV URL the
 * user adds. Every enabled feed merges into a single guide, and each row shows its last
 * sync outcome, because "the guide silently didn't update" is the failure this whole app
 * exists to avoid.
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
            OutlinedButton(onClick = { viewModel.refresh() }, enabled = !ui.syncing) {
                Text(if (ui.syncing) stringResource(R.string.epg_updating) else stringResource(R.string.epg_update_now))
            }
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }

        ui.statusLine?.let { line ->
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
                    providerName = feed.providerSourceId?.takeIf { feed.url != null }
                        ?.let { id -> sources.firstOrNull { it.id == id }?.name },
                    removable = isRemovableFeed(feed, providerIds),
                    onToggle = { enabled -> viewModel.setEnabled(feed, enabled) },
                    onRemove = { viewModel.remove(feed) },
                )
            }

            item {
                Spacer(Modifier.height(8.dp))
                if (!showAdd) {
                    OutlinedButton(onClick = { showAdd = true }) { Text(stringResource(R.string.epg_add_own)) }
                } else {
                    Card {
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
                                    enabled = newUrl.isNotBlank(),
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

@Composable
private fun FeedRow(
    feed: EpgFeed,
    providerName: String?,
    removable: Boolean,
    onToggle: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    Card {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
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
                // The last sync outcome, verbatim — success counts or the actual error.
                // A guide that fails must say so where the user can see it.
                if (feed.lastResult.isNotEmpty()) {
                    Text(
                        feed.lastResult,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (removable) {
                TextButton(onClick = onRemove) { Text(stringResource(R.string.common_remove)) }
                Spacer(Modifier.width(4.dp))
            }
            Switch(checked = feed.enabled, onCheckedChange = onToggle)
        }
    }
}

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
            FilterChip(
                selected = value == selected,
                onClick = { onSelect(value) },
                label = { Text(label) },
            )
        }
    }
}
