/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.EpgChannelAlias
import app.opentv.data.model.shownName
import app.opentv.data.repo.EpgOffsets
import app.opentv.ui.RemoteTextField
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Moves one channel's guide earlier or later.
 *
 * The correction is stored against the guide channel that feeds this channel (see
 * [app.opentv.data.repo.EpgOffsets] on why), so the dialog says which guide that is: a viewer
 * correcting "BBC One" should not be surprised that "BBC One HD" moved with it.
 */
@Composable
fun GuideOffsetDialog(channel: Channel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val offsets by graph.settings.epgOffsets.collectAsState()
    var guideId by remember(channel.id) { mutableStateOf<String?>(null) }
    var resolved by remember(channel.id) { mutableStateOf(false) }
    LaunchedEffect(channel.id) {
        guideId = graph.epgRepository.activeGuideId(channel.epgCandidates, System.currentTimeMillis())
        resolved = true
    }
    val id = guideId
    val minutes = id?.let { offsets[it] } ?: 0

    GuideDialogFrame(onDismiss) {
        Text(
            stringResource(R.string.guide_offset_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            channel.shownName,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(12.dp))
        if (!resolved) return@GuideDialogFrame
        if (id == null) {
            Text(stringResource(R.string.guide_offset_no_guide), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            RecordActionRow(stringResource(R.string.common_done)) { onDismiss() }
            return@GuideDialogFrame
        }
        Text(
            if (minutes == 0) stringResource(R.string.guide_offset_none)
            else stringResource(R.string.guide_offset_current, EpgOffsets.label(minutes)),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(R.string.guide_offset_note, id),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (step in OFFSET_STEPS) {
                RecordActionRow(stringResource(R.string.guide_offset_step, EpgOffsets.label(step))) {
                    graph.settings.setEpgOffset(id, minutes + step)
                }
            }
            if (minutes != 0) {
                RecordActionRow(stringResource(R.string.guide_offset_reset)) { graph.settings.setEpgOffset(id, 0) }
            }
            RecordActionRow(stringResource(R.string.common_done), primary = true) { onDismiss() }
        }
    }
}

/** Steps offered, later first: a guide that runs early wants its programmes moved later. */
private val OFFSET_STEPS = listOf(60, 15, -15, -60)

/**
 * Picks which guide channel feeds this channel, by hand.
 *
 * The matcher gets most channels right by name, and the provider's own tvg-id gets most of the
 * rest; this is for the few both get wrong. The choice is stored as the channel's override, which
 * beats both and survives every resync.
 */
@Composable
fun GuideMappingDialog(channel: Channel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val scope = rememberCoroutineScope()
    var query by remember(channel.id) { mutableStateOf(channel.shownName) }
    var results by remember(channel.id) { mutableStateOf<List<EpgChannelAlias>>(emptyList()) }
    var switchedOffGuide by remember(channel.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(channel.epgOverrideId) {
        switchedOffGuide = channel.epgOverrideId?.let { graph.epgRepository.switchedOffGuideOf(it) }
    }
    LaunchedEffect(query) {
        delay(200)
        results = graph.epgRepository.searchGuideChannels(query)
    }

    GuideDialogFrame(onDismiss) {
        Text(
            stringResource(R.string.guide_mapping_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            channel.epgOverrideId?.let { stringResource(R.string.guide_mapping_current_manual, it) }
                ?: stringResource(R.string.guide_mapping_current_auto),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Else the choice looks as if it were simply not working.
        switchedOffGuide?.let { name ->
            Text(
                stringResource(R.string.guide_mapping_switched_off, name),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        RemoteTextField(
            value = query,
            onValueChange = { query = it.take(60) },
            singleLine = true,
            label = { Text(stringResource(R.string.guide_mapping_search)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (channel.epgOverrideId != null) {
                item(key = "auto") {
                    RecordActionRow(stringResource(R.string.guide_mapping_use_auto), primary = true) {
                        scope.launch {
                            graph.epgRepository.setManualOverride(channel.id, null)
                            onDismiss()
                        }
                    }
                }
            }
            if (results.isEmpty() && query.trim().length >= 2) {
                item(key = "none") {
                    Text(
                        stringResource(R.string.guide_mapping_no_results),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
            items(results, key = { it.epgId }) { alias ->
                // With all its names, as it may have been found by any of them.
                val label = (alias.names + alias.epgId).distinct().joinToString("  ·  ")
                RecordActionRow(label, primary = alias.epgId == channel.epgOverrideId) {
                    scope.launch {
                        graph.epgRepository.setManualOverride(channel.id, alias.epgId)
                        onDismiss()
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        RecordActionRow(stringResource(R.string.common_cancel)) { onDismiss() }
    }
}

@Composable
private fun GuideDialogFrame(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(20.dp),
        ) { content() }
    }
}
