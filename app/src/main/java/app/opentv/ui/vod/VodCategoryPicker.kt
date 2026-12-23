/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.core.SearchFold
import app.opentv.data.model.Category
import app.opentv.data.model.Source
import app.opentv.ui.COMPACT_WIDTH_DP
import app.opentv.ui.KeepInView
import app.opentv.ui.RemoteTextField
import app.opentv.ui.isCompactWidth

/**
 * Movies and Shows on a phone (#114): the 220dp category rail took over half of an upright phone,
 * so there the categories fold into one button above the posters, "Category: All ▾", which opens
 * a list filling the tab and goes away once a category is chosen. A phone on its side gets the same
 * button, as the rail would still eat a third of a short screen. TVs, tablets and other wide
 * windows keep the rail, which suits a remote.
 */
@Composable
internal fun prefersVodCategoryPicker(isTelevision: Boolean): Boolean =
    isCompactWidth() || (!isTelevision && LocalConfiguration.current.smallestScreenWidthDp < COMPACT_WIDTH_DP)

/** The key a category is selected by, unique across providers. */
internal fun Category.browseKey(): String = "$sourceId:$id"

/**
 * The name a category goes by in the rail and the picker: with every provider showing and more
 * than one of them, the provider's name in front, since two providers often both have "Action".
 */
internal fun categoryLabel(category: Category, sources: List<Source>, selectedSource: Long?): String {
    val sourceName = sources.firstOrNull { it.id == category.sourceId }?.name
    return if (selectedSource == null && sources.size > 1 && sourceName != null) {
        "$sourceName · ${category.name}"
    } else {
        category.name
    }
}

/**
 * Categories whose label matches [query], ignoring case and accents, in their usual order. A
 * blank query keeps them all.
 */
internal fun filterCategories(labelled: List<Pair<Category, String>>, query: String): List<Pair<Category, String>> {
    val q = query.trim()
    if (q.isEmpty()) return labelled
    return labelled.filter { (_, label) -> SearchFold.matches(label, q) }
}

/** Above this many categories the picker offers a box to narrow the list. */
internal const val CATEGORY_FILTER_THRESHOLD = 12

/**
 * Movies or Shows on a phone: above the posters ([content]) sit provider chips (only with more
 * than one of them, or an add-on, as on Live TV) and the category button, instead of the rail. Search
 * is in the bar above. The button opens the category list over the whole tab; choosing closes it again.
 */
@Composable
internal fun VodCategoryPickerLayout(
    allLabel: String,
    categories: List<Category>,
    selectedCategory: String?,
    choices: VodChoices,
    onSelectAll: () -> Unit,
    onSelectCategory: (Category) -> Unit,
    onChoose: (Long?) -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    val sources = choices.providers
    val selectedSource = choices.provider
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    val current = categories.firstOrNull { it.browseKey() == selectedCategory }
    val currentLabel = current?.let { categoryLabel(it, sources, selectedSource) } ?: allLabel

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
                val entries = choices.entries(stringResource(R.string.channels_manager_all_sources))
                if (entries.isNotEmpty()) {
                    val chips = rememberLazyListState()
                    KeepInView(chips, entries.indexOfFirst { choices.isShown(it.first) }.coerceAtLeast(0))
                    LazyRow(
                        state = chips,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(entries, key = { "src-${it.first}" }) { (id, name) ->
                            VodChip(name, choices.isShown(id)) { onChoose(id) }
                        }
                    }
                }
                // An add-on with a single list has nothing to choose there.
                if (choices.addon == null || categories.isNotEmpty()) {
                    CategoryButton(
                        label = stringResource(R.string.vod_category_button, currentLabel),
                        selected = current != null,
                        onClick = { pickerOpen = true },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            content(Modifier.weight(1f).fillMaxWidth())
        }

        if (pickerOpen) {
            VodCategoryPicker(
                allLabel = allLabel,
                categories = categories,
                selectedCategory = selectedCategory,
                sources = sources,
                selectedSource = selectedSource,
                onDismiss = { pickerOpen = false },
                onSelectAll = {
                    pickerOpen = false
                    onSelectAll()
                },
                onSelectCategory = {
                    pickerOpen = false
                    onSelectCategory(it)
                },
            )
        }
    }
}

@Composable
private fun CategoryButton(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val fg = when {
        focused -> MaterialTheme.colorScheme.onPrimary
        selected -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = fg)
    }
}

/** A pill for a provider or a genre, matching the Live TV chip strip on a phone. */
@Composable
internal fun VodChip(label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val fg = when {
        focused -> MaterialTheme.colorScheme.onPrimary
        selected -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = fg,
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/**
 * Every category over the whole tab, the chosen one ticked. Choosing one (or All) closes it; so do
 * the close button and Back. With many categories a box at the top narrows the list.
 */
@Composable
private fun VodCategoryPicker(
    allLabel: String,
    categories: List<Category>,
    selectedCategory: String?,
    sources: List<Source>,
    selectedSource: Long?,
    onDismiss: () -> Unit,
    onSelectAll: () -> Unit,
    onSelectCategory: (Category) -> Unit,
) {
    BackHandler(onBack = onDismiss)
    // Typing in the filter box brings the keyboard up; it goes with the list.
    val keyboard = LocalSoftwareKeyboardController.current
    DisposableEffect(Unit) { onDispose { keyboard?.hide() } }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.vod_category_picker_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.common_close))
                }
            }

            var query by rememberSaveable { mutableStateOf("") }
            if (categories.size > CATEGORY_FILTER_THRESHOLD) {
                RemoteTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.vod_category_filter_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            val labelled = remember(categories, sources, selectedSource) {
                categories.map { it to categoryLabel(it, sources, selectedSource) }
            }
            val shown = remember(labelled, query) { filterCategories(labelled, query) }
            val filtering = query.isNotBlank()
            // Open at the chosen category, not at the top of a long list.
            val startIndex = remember {
                val i = labelled.indexOfFirst { it.first.browseKey() == selectedCategory }
                if (i < 0) 0 else i + 1
            }
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = (startIndex - 2).coerceAtLeast(0))

            if (filtering && shown.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.vod_category_none_match),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (!filtering) {
                    item(key = "all") {
                        PickerEntry(allLabel, selected = selectedCategory == null, onClick = onSelectAll)
                    }
                }
                items(shown, key = { it.first.browseKey() }) { (category, label) ->
                    PickerEntry(label, selected = category.browseKey() == selectedCategory) {
                        onSelectCategory(category)
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerEntry(label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.background
    }
    val fg = when {
        focused -> MaterialTheme.colorScheme.onPrimary
        selected -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = fg,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Filled.Check, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        }
    }
}
