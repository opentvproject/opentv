/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import app.opentv.core.AppSettings
import app.opentv.ui.OnOffSwitch
import app.opentv.ui.player.EnterPinDialog
import app.opentv.ui.player.SetPinDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.data.model.shownName
import app.opentv.ui.ChannelsViewModel
import app.opentv.ui.RemoteTextField
import app.opentv.ui.isCompactWidth
import app.opentv.ui.isTowardsStart
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

/**
 * What a manager row needs to show and change a channel's PIN lock (issue #126), handed down
 * without threading it through every pane.
 */
private class ChannelLockActions(
    val isLocked: (ChannelsViewModel.Row) -> Boolean,
    val toggle: (ChannelsViewModel.Row) -> Unit,
)

private val LocalChannelLock = staticCompositionLocalOf<ChannelLockActions?> { null }

/**
 * Channel manager: browse your channels by category and, for each, favourite it or hide it from
 * the guide.
 *
 * Two panes. LEFT is Search plus a scrollable category list (with a source filter when more than
 * one provider is configured, so a second source can be kept separate rather than merged). RIGHT
 * is the channels in the selected category — each a logo, name, favourite star and a show/hide
 * switch. Hidden channels appear here too, greyed, so they can be brought back; the guide never
 * shows them, but the manager shows everything.
 *
 * The right pane is always scoped to one category (and optionally one source): a flat list of a
 * 20,000-channel provider is unscrollable on a remote, so browsing is by category by design.
 */
@Composable
fun ChannelManagerScreen(
    onBack: () -> Unit,
    onOpenPrefixFilter: () -> Unit = {},
    viewModel: ChannelsViewModel = viewModel(),
) {
    val lockedKeys by viewModel.lockedChannels.collectAsState()
    val pinIsSet by viewModel.pinIsSet.collectAsState()
    // Taking a lock off asks for the PIN once per visit; putting one on needs only that a PIN exists.
    var pinEntered by remember { mutableStateOf(false) }
    var pendingLock by remember { mutableStateOf<ChannelsViewModel.Row?>(null) }
    var pendingUnlock by remember { mutableStateOf<ChannelsViewModel.Row?>(null) }

    fun isLocked(row: ChannelsViewModel.Row) = (row.variants + row.primary)
        .any { AppSettings.channelLockKey(it.sourceId, it.streamId) in lockedKeys }

    val actions = ChannelLockActions(
        isLocked = ::isLocked,
        toggle = { row ->
            when {
                isLocked(row) && (pinEntered || !pinIsSet) -> viewModel.setRowLocked(row, false)
                isLocked(row) -> pendingUnlock = row
                pinIsSet -> viewModel.setRowLocked(row, true)
                else -> pendingLock = row
            }
        },
    )

    CompositionLocalProvider(LocalChannelLock provides actions) {
        ChannelManagerContent(onBack, onOpenPrefixFilter, viewModel)
    }

    pendingLock?.let { row ->
        SetPinDialog(
            intro = stringResource(R.string.channel_lock_set_pin),
            onSet = { pin ->
                viewModel.setPin(pin)
                pinEntered = true
                viewModel.setRowLocked(row, true)
                pendingLock = null
            },
            onCancel = { pendingLock = null },
        )
    }
    pendingUnlock?.let { row ->
        EnterPinDialog(
            title = stringResource(R.string.parental_enter_pin),
            subtitle = row.shownName,
            onSubmit = { pin ->
                viewModel.verifyPin(pin).also { ok ->
                    if (ok) {
                        pinEntered = true
                        viewModel.setRowLocked(row, false)
                        pendingUnlock = null
                    }
                }
            },
            onCancel = { pendingUnlock = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelManagerContent(
    onBack: () -> Unit,
    onOpenPrefixFilter: () -> Unit,
    viewModel: ChannelsViewModel,
) {
    val sources by viewModel.liveSources.collectAsState()
    val categoryGroups by viewModel.managerCategoryGroups.collectAsState()
    val selectedSource by viewModel.managerSelectedSource.collectAsState()
    val selectedCategory by viewModel.managerSelectedCategory.collectAsState()
    val browseRows by viewModel.managerRows.collectAsState()
    val offCategories by viewModel.offCategories.collectAsState()
    // A logical category counts as switched off once every provider category folded into it is.
    fun isOff(group: ChannelsViewModel.CategoryGroup) =
        group.categoryKeys.isNotEmpty() && group.categoryKeys.all { it in offCategories }

    var showManageCategories by remember { mutableStateOf(false) }

    // Search is one option among browse-by-category: the "Search" rail entry flips the right pane
    // to the original keyboard-driven search, which is kept intact rather than thrown away.
    var searchMode by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val searchResults by viewModel.managerResults.collectAsState()
    LaunchedEffect(query) { viewModel.setManagerQuery(query) }

    // Focus handoff between the panes, mirroring HomeScreen's rail: the active left entry (the
    // selected category, or Search) carries this requester, so LEFT from a channel row lands
    // straight back on it. The rail is always visible, so if the requester's node is scrolled out
    // this returns false and ordinary left-navigation still reaches a visible entry.
    val railFocusRequester = remember { FocusRequester() }
    val onExitLeftToRail: () -> Boolean = {
        runCatching { railFocusRequester.requestFocus() }.isSuccess
    }

    BackHandler { onBack() }

    // Open on the first category so channels show straight away — the whole complaint was that the
    // manager never displayed any. Re-runs when the category set changes (e.g. after switching
    // source, which clears the selection) so a newly-chosen source immediately shows its channels.
    LaunchedEffect(categoryGroups, searchMode) {
        if (!searchMode && selectedCategory == null && categoryGroups.isNotEmpty()) {
            viewModel.selectManagerCategory(categoryGroups.first().key)
        }
    }
    // One-time: drop focus onto the rail once there is something to focus. Guarded so an incidental
    // category re-emit later (a background sync) never yanks focus out of the channel list.
    var initialFocusDone by remember { mutableStateOf(false) }
    LaunchedEffect(categoryGroups, searchMode) {
        if (!initialFocusDone && !searchMode && categoryGroups.isNotEmpty()) {
            delay(80)
            runCatching { railFocusRequester.requestFocus() }
            initialFocusDone = true
        }
    }

    if (showManageCategories) {
        var options by remember { mutableStateOf<List<ChannelsViewModel.LiveCategoryOption>?>(null) }
        LaunchedEffect(Unit) { options = viewModel.liveCategoryOptions() }
        ManageCategoriesDialog(
            options = options,
            offCategories = offCategories,
            onSave = { enabled ->
                options?.let { viewModel.setCategoriesEnabled(it, enabled) }
                showManageCategories = false
            },
            onDismiss = { showManageCategories = false },
        )
    }

    // A phone held upright has no room for two panes side by side: a text field to search with,
    // the sources and categories as rows of chips to swipe through, and the channels underneath
    // at full width.
    if (isCompactWidth()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
            // Title above, buttons wrapping below: three buttons beside the title would squeeze it on a
            // narrow screen.
            Text(stringResource(R.string.channels_manager_title), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton(onClick = { showManageCategories = true }) {
                    Text(stringResource(R.string.channels_manage_categories))
                }
                OutlinedButton(onClick = onOpenPrefixFilter) { Text(stringResource(R.string.prefix_title)) }
                OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
            }
            Spacer(Modifier.height(12.dp))
            RemoteTextField(
                value = query,
                onValueChange = { query = it.take(40) },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.nav_search)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            if (query.isNotBlank()) {
                SearchResults(
                    query = query,
                    results = searchResults,
                    onToggleHidden = { row, hidden -> viewModel.setRowHidden(row, !hidden) },
                    onToggleFavourite = { viewModel.toggleFavourite(it) },
                )
                return@Column
            }
            if (sources.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        RailEntry(
                            label = stringResource(R.string.channels_manager_all_sources),
                            selected = selectedSource == null,
                            onClick = { viewModel.selectManagerSource(null) },
                            fill = false,
                        )
                    }
                    items(sources, key = { "src-${it.id}" }) { source ->
                        RailEntry(
                            label = source.name,
                            selected = selectedSource == source.id,
                            onClick = { viewModel.selectManagerSource(source.id) },
                            fill = false,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(categoryGroups, key = { "cat-${it.key}" }) { group ->
                    val groupSelected = selectedCategory == group.key
                    RailEntry(
                        label = if (isOff(group)) stringResource(R.string.channels_category_off_suffix, group.label) else group.label,
                        selected = groupSelected,
                        dimmed = isOff(group),
                        onClick = { viewModel.selectManagerCategory(group.key) },
                        modifier = if (groupSelected) Modifier.focusRequester(railFocusRequester) else Modifier,
                        fill = false,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            val group = categoryGroups.firstOrNull { it.key == selectedCategory }
            if (group != null) {
                val off = isOff(group)
                CategorySwitch(
                    label = group.label,
                    off = off,
                    onToggle = { viewModel.setCategoryOff(group, !off) },
                )
            }
            BrowsePane(
                hasCategories = categoryGroups.isNotEmpty(),
                categorySelected = selectedCategory != null,
                rows = browseRows,
                onExitLeft = onExitLeftToRail,
                onToggleHidden = { row, hidden -> viewModel.setRowHidden(row, !hidden) },
                onToggleFavourite = { viewModel.toggleFavourite(it) },
            )
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        // Top bar: title + Done (Back also exits via BackHandler). Kept out of the two panes so
        // pressing RIGHT from a category lands in the channel list, not on this button.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.channels_manager_title), style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { showManageCategories = true }) {
                Text(stringResource(R.string.channels_manage_categories))
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onOpenPrefixFilter) { Text(stringResource(R.string.prefix_title)) }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }

        Row(Modifier.weight(1f).fillMaxWidth()) {
            // ---- LEFT pane: Search, an optional source filter, and the category list ----------
            LazyColumn(
                modifier = Modifier
                    .width(280.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surface),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item {
                    RailEntry(
                        label = stringResource(R.string.nav_search),
                        selected = searchMode,
                        onClick = { searchMode = true },
                        modifier = if (searchMode) Modifier.focusRequester(railFocusRequester) else Modifier,
                    )
                }

                // Source filter — only when there's more than one provider, so a second source can
                // be viewed on its own instead of merged into everything else.
                if (sources.size > 1) {
                    item { SectionLabel(stringResource(R.string.channels_manager_source_header)) }
                    item {
                        RailEntry(
                            label = stringResource(R.string.channels_manager_all_sources),
                            selected = selectedSource == null,
                            onClick = { searchMode = false; viewModel.selectManagerSource(null) },
                        )
                    }
                    items(sources, key = { "src-${it.id}" }) { source ->
                        RailEntry(
                            label = source.name,
                            selected = selectedSource == source.id,
                            onClick = { searchMode = false; viewModel.selectManagerSource(source.id) },
                        )
                    }
                }

                item { SectionLabel(stringResource(R.string.channels_manager_categories_header)) }
                items(categoryGroups, key = { "cat-${it.key}" }) { group ->
                    val groupSelected = !searchMode && selectedCategory == group.key
                    RailEntry(
                        label = if (isOff(group)) stringResource(R.string.channels_category_off_suffix, group.label) else group.label,
                        selected = groupSelected,
                        dimmed = isOff(group),
                        onClick = { searchMode = false; viewModel.selectManagerCategory(group.key) },
                        modifier = if (groupSelected) Modifier.focusRequester(railFocusRequester) else Modifier,
                    )
                }
            }

            // ---- RIGHT pane: the search UI, or the selected category's channels ---------------
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            ) {
                if (searchMode) {
                    SearchPane(
                        query = query,
                        results = searchResults,
                        onKey = { if (query.length < 40) query += it },
                        onSpace = { if (query.length < 40) query += " " },
                        onBackspace = { query = query.dropLast(1) },
                        onClear = { query = "" },
                        onToggleHidden = { row, hidden -> viewModel.setRowHidden(row, !hidden) },
                        onToggleFavourite = { viewModel.toggleFavourite(it) },
                    )
                } else {
                    val group = categoryGroups.firstOrNull { it.key == selectedCategory }
                    if (group != null) {
                        val off = isOff(group)
                        CategorySwitch(
                            label = group.label,
                            off = off,
                            onToggle = { viewModel.setCategoryOff(group, !off) },
                        )
                    }
                    BrowsePane(
                        hasCategories = categoryGroups.isNotEmpty(),
                        categorySelected = selectedCategory != null,
                        rows = browseRows,
                        onExitLeft = onExitLeftToRail,
                        onToggleHidden = { row, hidden -> viewModel.setRowHidden(row, !hidden) },
                        onToggleFavourite = { viewModel.toggleFavourite(it) },
                    )
                }
            }
        }
    }
}

/** The kept-intact keyboard-driven search: on-screen keyboard on the left, matches on the right. */
@Composable
private fun SearchPane(
    query: String,
    results: List<ChannelsViewModel.Row>,
    onKey: (String) -> Unit,
    onSpace: () -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onToggleHidden: (ChannelsViewModel.Row, Boolean) -> Unit,
    onToggleFavourite: (ChannelsViewModel.Row) -> Unit,
) {
    Row(Modifier.fillMaxSize()) {
        OnScreenKeyboard(onKey = onKey, onSpace = onSpace, onBackspace = onBackspace, onClear = onClear, value = query)
        Spacer(Modifier.width(24.dp))
        Column(Modifier.weight(1f).fillMaxSize()) {
            SearchResults(query, results, onToggleHidden, onToggleFavourite)
        }
    }
}

/** Matches for [query], or a line saying why there are none yet. */
@Composable
private fun SearchResults(
    query: String,
    results: List<ChannelsViewModel.Row>,
    onToggleHidden: (ChannelsViewModel.Row, Boolean) -> Unit,
    onToggleFavourite: (ChannelsViewModel.Row) -> Unit,
) {
    when {
        query.isBlank() -> Hint(stringResource(R.string.channels_manager_search_hint))
        query.trim().length < 2 -> Hint(stringResource(R.string.common_keep_typing))
        results.isEmpty() -> Hint(stringResource(R.string.channels_manager_no_match, query))
        else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(results, key = { it.key }) { row ->
                val hidden = row.variants.all { it.hidden }
                ManagerRow(
                    row = row,
                    hidden = hidden,
                    onToggleHidden = { onToggleHidden(row, hidden) },
                    onToggleFavourite = { onToggleFavourite(row) },
                )
            }
        }
    }
}

/** The selected category's channels — hidden ones included, greyed, so they can be un-hidden. */
@Composable
private fun BrowsePane(
    hasCategories: Boolean,
    categorySelected: Boolean,
    rows: List<ChannelsViewModel.Row>,
    onExitLeft: () -> Boolean,
    onToggleHidden: (ChannelsViewModel.Row, Boolean) -> Unit,
    onToggleFavourite: (ChannelsViewModel.Row) -> Unit,
) {
    val layoutDirection = LocalLayoutDirection.current
    when {
        !hasCategories -> Hint(stringResource(R.string.channels_manager_no_channels))
        !categorySelected -> Hint(stringResource(R.string.channels_manager_pick_category))
        rows.isEmpty() -> Hint(stringResource(R.string.channels_manager_empty_category))
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(rows, key = { it.key }) { row ->
                val hidden = row.variants.all { it.hidden }
                ManagerRow(
                    row = row,
                    hidden = hidden,
                    onToggleHidden = { onToggleHidden(row, hidden) },
                    onToggleFavourite = { onToggleFavourite(row) },
                    // LEFT from the row's leftmost control (the star) hops back to the category
                    // rail; from the switch it first steps left to the star, as usual. On a mirrored
                    // screen that is RIGHT.
                    leftEdgeModifier = Modifier.onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key.isTowardsStart(layoutDirection)) onExitLeft()
                        else false
                    },
                )
            }
        }
    }
}

@Composable
private fun RailEntry(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dimmed: Boolean = false,
    fill: Boolean = true,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surface
    }
    val fg = when {
        focused -> MaterialTheme.colorScheme.onPrimary
        selected -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = label,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (dimmed && !focused) fg.copy(alpha = 0.5f) else fg,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .then(if (fill) Modifier.fillMaxWidth() else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp))
            .background(if (!fill && !focused && !selected) MaterialTheme.colorScheme.surfaceVariant else bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

/**
 * The whole-category switch above the channel list. Off = the category is decluttered: its
 * channels aren't loaded into Live TV, search or favourites at all (unlike hiding single channels,
 * this is for whole categories you never watch). The same switch exists on the phone/web manager.
 */
/**
 * Bulk switch for live categories: every provider category in one checklist, with a search box, a
 * running total and Select / Deselect all. Checked means on in Live TV. Nothing is written until
 * Save, so a long provider list can be sorted in one pass instead of one row at a time.
 */
@Composable
private fun ManageCategoriesDialog(
    options: List<ChannelsViewModel.LiveCategoryOption>?,
    offCategories: Set<String>,
    onSave: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selected by remember(options) {
        mutableStateOf(options.orEmpty().filter { it.key !in offCategories }.map { it.key }.toSet())
    }
    val all = options.orEmpty()
    val shown = all.filter { query.isBlank() || it.label.contains(query.trim(), ignoreCase = true) }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .fillMaxHeight(0.9f)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(20.dp),
        ) {
            Text(
                stringResource(R.string.channels_manage_categories_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.channels_manage_categories_total, selected.size, all.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { selected = selected + shown.map { it.key } },
                    enabled = shown.isNotEmpty(),
                ) { Text(stringResource(R.string.channels_manage_categories_select_all)) }
                TextButton(
                    onClick = { selected = selected - shown.map { it.key }.toSet() },
                    enabled = shown.isNotEmpty(),
                ) { Text(stringResource(R.string.channels_manage_categories_deselect_all)) }
            }
            Spacer(Modifier.height(8.dp))
            RemoteTextField(
                value = query,
                onValueChange = { query = it.take(40) },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.channels_manage_categories_search)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            when {
                options == null -> Hint(stringResource(R.string.channels_manage_categories_loading))
                all.isEmpty() -> Hint(stringResource(R.string.channels_manage_categories_empty))
                else -> LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(shown, key = { it.key }) { option ->
                        val checked = option.key in selected
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                // The row carries the toggle semantics so a screen reader announces the label and
                                // the checked state together; the checkbox inside is passive.
                                .toggleable(
                                    value = checked,
                                    role = Role.Checkbox,
                                    onValueChange = { selected = if (checked) selected - option.key else selected + option.key },
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                option.label,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "(${option.count})",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { onSave(selected) }, enabled = options != null) {
                    Text(stringResource(R.string.common_save))
                }
            }
        }
    }
}

@Composable
private fun CategorySwitch(label: String, off: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (off) stringResource(R.string.channels_category_off_hint)
                else stringResource(R.string.channels_category_in_guide),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        OnOffSwitch(checked = !off, onCheckedChange = { onToggle() })
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun Hint(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ManagerRow(
    row: ChannelsViewModel.Row,
    hidden: Boolean,
    onToggleHidden: () -> Unit,
    onToggleFavourite: () -> Unit,
    leftEdgeModifier: Modifier = Modifier,
) {
    val alpha = if (hidden) 0.5f else 1f
    val lock = LocalChannelLock.current
    val locked = lock?.isLocked?.invoke(row) == true
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = row.primary.logoUrl,
            contentDescription = null,
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                row.shownName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when {
                    hidden -> stringResource(R.string.channels_hidden)
                    locked -> stringResource(R.string.channels_locked)
                    else -> stringResource(R.string.channels_showing)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (hidden) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.primary,
            )
        }

        // The star is the row's leftmost focusable, so it carries the LEFT-to-rail handler.
        IconButton(onClick = onToggleFavourite, modifier = leftEdgeModifier) {
            Icon(
                imageVector = if (row.primary.favourite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                contentDescription = if (row.primary.favourite) stringResource(R.string.common_remove_favourite) else stringResource(R.string.common_favourite),
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.channels_show), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            // Checked = visible; off = hidden. Reads the natural way: switch it off to hide.
            OnOffSwitch(checked = !hidden, onCheckedChange = { onToggleHidden() })
        }
        if (lock != null) {
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.channels_lock), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                // Checked = plays only after the parental PIN.
                OnOffSwitch(checked = locked, onCheckedChange = { lock.toggle(row) })
            }
        }
    }
}
