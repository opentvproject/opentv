/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.data.repo.PrefixFilter
import app.opentv.ui.ScreenHeader
import app.opentv.ui.settings.PrefixFilterViewModel.Stage

/**
 * Channel manager → Hide by prefix. Three steps: pick tags, review the exact list, apply. Nothing is written
 * until the user presses "Hide channels" on the review step.
 */
@Composable
fun PrefixFilterScreen(
    onBack: () -> Unit,
    viewModel: PrefixFilterViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()

    // Leaving from the picker throws the ticks away (the view model goes with the screen), so ask first
    // when there is something to lose. After applying, the ticks are spent and leaving is free.
    var confirmLeave by remember { mutableStateOf(false) }
    val leave = {
        if (state.stage == Stage.PICK && state.selected.isNotEmpty()) confirmLeave = true else onBack()
    }

    // Back steps out of the review rather than leaving, so a stray press cannot lose the selection.
    BackHandler { if (state.stage == Stage.CONFIRM) viewModel.backToPicker() else leave() }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.prefix_leave_title)) },
            text = { Text(stringResource(R.string.prefix_leave_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    onBack()
                }) { Text(stringResource(R.string.prefix_leave_discard)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmLeave = false }) {
                    Text(stringResource(R.string.prefix_leave_keep))
                }
            },
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        when (state.stage) {
            Stage.PICK -> PickStep(state, viewModel, leave)
            Stage.CONFIRM -> ConfirmStep(state, viewModel)
            Stage.DONE -> DoneStep(state, viewModel, onBack)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.PickStep(
    state: PrefixFilterViewModel.UiState,
    viewModel: PrefixFilterViewModel,
    onBack: () -> Unit,
) {
    ScreenHeader(
        stringResource(R.string.prefix_title),
        icon = Icons.Filled.FilterAlt,
        subtitle = stringResource(R.string.prefix_subtitle),
    ) {
        // Beside Done, not on a line of its own under the intro: there a remote could not reach it, since
        // Up from Select all lands on the header row and skips anything between.
        if (state.canUndo) {
            OutlinedButton(onClick = viewModel::undo, enabled = !state.undoing) { Text(undoLabel(state)) }
            Spacer(Modifier.width(8.dp))
        }
        OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
    }

    Spacer(Modifier.height(12.dp))
    Text(
        stringResource(R.string.prefix_intro),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.widthIn(max = 760.dp),
    )
    state.restoredChannels?.let {
        Text(
            stringResource(
                R.string.prefix_restored,
                pluralStringResource(R.plurals.prefix_n_channels, it, it),
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Spacer(Modifier.height(12.dp))

    // Running total: what the current ticks would hide, before the user commits to anything.
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Column(Modifier.align(Alignment.CenterVertically)) {
            Text(
                stringResource(
                    R.string.prefix_summary,
                    pluralStringResource(R.plurals.prefix_n_channels, state.plan.channels.size, state.plan.channels.size),
                    pluralStringResource(R.plurals.prefix_n_tags, state.selected.size, state.selected.size),
                ),
                style = MaterialTheme.typography.titleSmall,
            )
            if (state.plan.categories.isNotEmpty()) {
                Text(
                    stringResource(
                        R.string.prefix_summary_categories,
                        pluralStringResource(R.plurals.prefix_n_categories, state.plan.categories.size, state.plan.categories.size),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        FlowRow {
            TextButton(
                onClick = viewModel::selectAll,
                enabled = state.groups.isNotEmpty() && state.selected.size < state.groups.size,
            ) {
                Text(stringResource(R.string.prefix_select_all))
            }
            TextButton(onClick = viewModel::clear, enabled = state.selected.isNotEmpty()) {
                Text(stringResource(R.string.prefix_clear))
            }
            Button(onClick = viewModel::review, enabled = !state.plan.isEmpty) {
                Text(stringResource(R.string.prefix_review))
            }
        }
    }
    Spacer(Modifier.height(8.dp))

    when {
        state.loading -> CenteredMessage(stringResource(R.string.prefix_loading))
        state.groups.isEmpty() -> CenteredMessage(stringResource(R.string.prefix_empty))
        else -> {
            val firstRow = remember { FocusRequester() }
            LaunchedEffect(state.groups.isNotEmpty()) {
                runCatching { firstRow.requestFocus() }
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .widthIn(max = 760.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(state.groups, key = { _, g -> g.code }) { index, group ->
                    PrefixRow(
                        group = group,
                        checked = group.code in state.selected,
                        onToggle = { viewModel.toggle(group.code) },
                        focusRequester = if (index == 0) firstRow else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun PrefixRow(
    group: PrefixFilter.Group,
    checked: Boolean,
    onToggle: () -> Unit,
    focusRequester: FocusRequester?,
) {
    var focused by remember { mutableStateOf(false) }
    val also = group.spellings.filter { it != group.code }
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.hasFocus }
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (focused) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                else MaterialTheme.colorScheme.surfaceVariant,
            )
            // Always in the chain, transparent when not focused: the focused row's chain must not change
            // shape (docs/ARCHITECTURE.md, focus).
            .border(
                2.dp,
                if (focused) MaterialTheme.colorScheme.primary else Color.Transparent,
                RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onToggle)
            .focusable()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // No onCheckedChange: the whole row is the control, so the box is only a picture of the state.
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    group.code,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (also.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.prefix_row_also, also.joinToString(", ")),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                group.samples.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            pluralStringResource(R.plurals.prefix_n_channels, group.count, group.count),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.ConfirmStep(state: PrefixFilterViewModel.UiState, viewModel: PrefixFilterViewModel) {
    val plan = state.plan
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { backFocus.requestFocus() } }

    ScreenHeader(
        stringResource(
            R.string.prefix_confirm_title,
            pluralStringResource(R.plurals.prefix_n_channels, plan.channels.size, plan.channels.size),
        ),
        icon = Icons.Filled.FilterAlt,
        subtitle = stringResource(R.string.prefix_confirm_subtitle),
    ) {
        // Focus starts on Back, not on the destructive button, so a double-press of OK cannot apply.
        OutlinedButton(
            onClick = viewModel::backToPicker,
            modifier = Modifier.focusRequester(backFocus),
        ) { Text(stringResource(R.string.common_back)) }
        Button(onClick = viewModel::apply, enabled = !state.applying && !state.undoing) {
            Text(stringResource(R.string.prefix_confirm_hide))
        }
    }

    // Only the last run can be undone, so say when this one would take that away from an earlier run.
    if (state.canUndo) {
        Text(
            stringResource(R.string.prefix_replaces_undo, undoCountLabel(state)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    if (state.saveFailed) {
        Text(
            stringResource(R.string.prefix_save_failed),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 8.dp),
        )
    }

    Spacer(Modifier.height(12.dp))

    ReviewList(plan, backFocus)
}

@Composable
private fun undoCountLabel(state: PrefixFilterViewModel.UiState): String =
    pluralStringResource(R.plurals.prefix_n_channels, state.undoChannels, state.undoChannels)

@Composable
private fun undoLabel(state: PrefixFilterViewModel.UiState): String =
    stringResource(R.string.prefix_undo, undoCountLabel(state))

@Composable
private fun ColumnScope.DoneStep(
    state: PrefixFilterViewModel.UiState,
    viewModel: PrefixFilterViewModel,
    onBack: () -> Unit,
) {
    val doneFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { doneFocus.requestFocus() } }
    ScreenHeader(
        stringResource(R.string.prefix_title),
        icon = Icons.Filled.FilterAlt,
    ) {
        if (state.canUndo) {
            OutlinedButton(onClick = viewModel::undo, enabled = !state.undoing) { Text(undoLabel(state)) }
            Spacer(Modifier.width(8.dp))
        }
        Button(onClick = onBack, modifier = Modifier.focusRequester(doneFocus)) {
            Text(stringResource(R.string.common_done))
        }
    }
    val hidden = pluralStringResource(R.plurals.prefix_n_channels, state.hiddenChannels, state.hiddenChannels)
    CenteredMessage(
        if (state.switchedOffCategories == 0) {
            stringResource(R.string.prefix_done_channels_only, hidden)
        } else {
            stringResource(
                R.string.prefix_done_message,
                hidden,
                pluralStringResource(R.plurals.prefix_n_categories, state.switchedOffCategories, state.switchedOffCategories),
            )
        },
    )
}

@Composable
private fun ColumnScope.CenteredMessage(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .widthIn(max = 760.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
