/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.data.model.Addon
import app.opentv.data.model.AddonCatalog
import app.opentv.data.model.AddonKind
import app.opentv.data.model.AddonTitle
import app.opentv.data.remote.AddonException
import app.opentv.data.remote.AddonProblem
import app.opentv.ui.RemoteTextField
import app.opentv.ui.VodViewModel
import app.opentv.ui.rememberListStateAtStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * What a Stremio add-on has for Movies or for Shows: a row for each of its lists, or [chosen] by
 * itself, and a search of its own.
 */
@Composable
internal fun AddonPane(
    addon: Addon,
    kind: AddonKind,
    chosen: AddonCatalog?,
    resume: List<VodViewModel.ResumeItem>,
    onResume: (mediaKey: String, url: String, title: String) -> Unit,
    onOpen: (AddonTitle) -> Unit,
    modifier: Modifier = Modifier,
    shelves: AddonShelves = viewModel(),
) {
    val searchable = remember(addon, kind) { addon.searchable(kind) }
    val lists = remember(addon, kind) { addon.lists(kind) }
    // A row for a single list would leave the page all but empty.
    val only = remember(lists, searchable) { (lists + searchable).distinctBy { it.key }.singleOrNull() }

    var typed by rememberSaveable(addon.address, kind) { mutableStateOf("") }
    var search by rememberSaveable(addon.address, kind) { mutableStateOf<String?>(null) }
    fun find(text: String) {
        search = text.trim().takeIf { it.isNotEmpty() }
        shelves.searching(addon.address, search)
    }
    // It goes out to the add-on, so not with every letter.
    LaunchedEffect(typed) {
        if (typed.trim() == search.orEmpty()) return@LaunchedEffect
        if (typed.isNotBlank()) delay(TYPING_MILLIS)
        find(typed)
    }
    val isSearching = chosen == null && typed.isNotEmpty()
    BackHandler(isSearching) { typed = "" }

    val searchBox: (@Composable () -> Unit)? = if (searchable.isEmpty()) null else {
        {
            val keyboard = LocalSoftwareKeyboardController.current
            RemoteTextField(
                value = typed,
                onValueChange = { typed = it },
                placeholder = { Text(stringResource(R.string.addon_search_hint, addon.name), maxLines = 1) },
                trailingIcon = null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onSubmit = { keyboard?.hide(); find(typed) },
                modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 560.dp).fillMaxWidth(),
            )
        }
    }
    val carryOn = resume.takeIf { search == null }.orEmpty()

    Box(modifier) {
        when {
            chosen != null -> key(chosen.key) { AddonGrid(addon, chosen, null, shelves, onOpen) }
            only != null -> AddonGrid(addon, only, search, shelves, onOpen, searchBox, carryOn, onResume)
            else -> AddonRows(
                addon, if (search == null) lists else searchable, { addon.nameOf(it, kind) }, search, shelves, onOpen, searchBox, carryOn, onResume,
            )
        }
    }
}

/** By itself for each: a state that is handed another flow goes on for a moment with what the last one had. */
@Composable
private fun AddonShelves.shelfOf(which: AddonShelves.Which): State<AddonShelf> = key(which) { shelf(which).collectAsState() }

@Composable
private fun AddonRows(
    addon: Addon,
    lists: List<AddonCatalog>,
    nameOf: (AddonCatalog) -> String,
    search: String?,
    shelves: AddonShelves,
    onOpen: (AddonTitle) -> Unit,
    searchBox: (@Composable () -> Unit)?,
    resume: List<VodViewModel.ResumeItem>,
    onResume: (mediaKey: String, url: String, title: String) -> Unit,
) {
    val rows = remember(addon.address, lists, search) {
        lists.map { list ->
            // A list that only exists by genre shows the first of them.
            AddonShelves.Which(addon.address, list, list.genres.firstOrNull().takeIf { list.needsGenre && search == null }, search)
        }
    }
    val states = rows.map { shelves.shelfOf(it).value }
    // Lists are only asked for as they come into sight. The rest of them would fail like the first ones did.
    val problem = states.firstNotNullOfOrNull { it.problem }.takeIf { states.none { it.loading || it.titles.isNotEmpty() } }

    LazyColumn(
        state = rememberListStateAtStart(),
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (searchBox != null) item(key = "search") { searchBox() }
        if (resume.isNotEmpty()) item(key = "cw") { ContinueWatchingRow(resume, onResume) }
        when {
            rows.isEmpty() -> Unit
            problem != null -> item(key = "problem") { AddonTrouble(addon.name, problem) { shelves.retry(addon.address) } }
            states.all { it.isEmpty } -> item(key = "nothing") { NothingThere(search) }
            else -> items(rows.indices.toList(), key = { rows[it].list.key }) { index ->
                AddonRow(addon.name, nameOf(rows[index].list), rows[index], shelves, onOpen)
            }
        }
    }
}

@Composable
private fun AddonRow(
    addonName: String,
    name: String,
    which: AddonShelves.Which,
    shelves: AddonShelves,
    onOpen: (AddonTitle) -> Unit,
) {
    val shelf by shelves.shelfOf(which)
    LaunchedEffect(which) { shelves.open(which) }
    if (shelf.isEmpty) return
    val row = rememberListStateAtStart()
    LoadAhead(which, shelf, shelves, shown = { row.layoutInfo.visibleItemsInfo.lastOrNull()?.index })
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(name)
        shelf.problem?.takeIf { shelf.titles.isEmpty() }?.let { problem ->
            AddonTrouble(addonName, problem) { shelves.retry(which.address) }
            return@Column
        }
        LazyRow(
            state = row,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // By place in the row, so that a remote that got here first keeps its highlight when the titles come.
            items(shelf.titles.size.coerceAtLeast(if (shelf.titles.isEmpty()) BLANKS else 0)) { AddonCard(shelf.titles.getOrNull(it), onOpen) }
        }
    }
}

/** One list by itself, with its genres, and more of it as one goes on. */
@Composable
private fun AddonGrid(
    addon: Addon,
    list: AddonCatalog,
    search: String?,
    shelves: AddonShelves,
    onOpen: (AddonTitle) -> Unit,
    searchBox: (@Composable () -> Unit)? = null,
    resume: List<VodViewModel.ResumeItem> = emptyList(),
    onResume: (mediaKey: String, url: String, title: String) -> Unit = { _, _, _ -> },
) {
    var genre by rememberSaveable(addon.address, list.key) { mutableStateOf(list.genres.firstOrNull().takeIf { list.needsGenre }) }
    val canBeSeen = search != null || list.canBrowse
    val which = AddonShelves.Which(addon.address, list, genre.takeIf { search == null }, search)
    val shelf by shelves.shelfOf(which)
    LaunchedEffect(which) { if (canBeSeen) shelves.open(which) }
    val grid = rememberLazyGridState()
    LoadAhead(which, shelf, shelves, shown = { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index })

    LazyVerticalGrid(
        state = grid,
        columns = GridCells.Adaptive(minSize = 140.dp),
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
    ) {
        val across: androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
        if (searchBox != null) item(key = "search", span = across) { searchBox() }
        if (resume.isNotEmpty()) item(key = "cw", span = across) { ContinueWatchingRow(resume, onResume) }
        if (list.genres.isNotEmpty() && search == null) {
            item(key = "genres", span = across) {
                GenreChips(list, genre) { genre = it }
            }
        }
        val problem = shelf.problem
        when {
            !canBeSeen -> Unit
            problem != null && shelf.titles.isEmpty() ->
                item(key = "problem", span = across) { AddonTrouble(addon.name, problem) { shelves.retry(addon.address) } }
            shelf.isEmpty -> item(key = "nothing", span = across) { NothingThere(search) }
            else -> {
                items(shelf.titles.size.coerceAtLeast(if (shelf.titles.isEmpty()) BLANKS else 0)) { index ->
                    Box(contentAlignment = Alignment.TopCenter) { AddonCard(shelf.titles.getOrNull(index), onOpen) }
                }
                if (problem != null) {
                    item(key = "problem", span = across) { AddonTrouble(addon.name, problem) { shelves.retry(addon.address) } }
                }
            }
        }
    }
}

@Composable
private fun GenreChips(list: AddonCatalog, chosen: String?, onChoose: (String?) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!list.needsGenre) item(key = "all") { VodChip(stringResource(R.string.vod_all), chosen == null) { onChoose(null) } }
        items(list.genres, key = { "g:$it" }) { genre -> VodChip(genre, genre == chosen) { onChoose(genre) } }
    }
}

/** Has the next stretch fetched while there are still some titles to go. */
@Composable
private fun LoadAhead(which: AddonShelves.Which, shelf: AddonShelf, shelves: AddonShelves, shown: () -> Int?) {
    val count = shelf.titles.size
    LaunchedEffect(which, count) {
        if (count == 0) return@LaunchedEffect
        snapshotFlow { (shown() ?: 0) >= count - AHEAD }.first { it }
        shelves.more(which)
    }
}

/** A title, or the place of one that is still on its way. */
@Composable
private fun AddonCard(title: AddonTitle?, onOpen: (AddonTitle) -> Unit) {
    PosterCard(
        title = title?.name.orEmpty(),
        posterUrl = title?.poster,
        subtitle = title?.years ?: " ",
        rating = title?.rating,
        whole = title?.posterIsWhole == true,
        onClick = { title?.let(onOpen) },
    )
}

@Composable
private fun NothingThere(search: String?) {
    Text(
        if (search != null) stringResource(R.string.search_no_results, search) else stringResource(R.string.addon_empty_list),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
    )
}

/** What went wrong with an add-on, and a button for trying again. */
@Composable
internal fun AddonTrouble(name: String, problem: AddonException, modifier: Modifier = Modifier, onRetry: () -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(addonProblem(name, problem), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRetry) { Text(stringResource(R.string.common_try_again)) }
    }
}

@Composable
internal fun addonProblem(name: String, problem: AddonException): String = when (problem.problem) {
    AddonProblem.ADDRESS, AddonProblem.UNREACHABLE -> stringResource(R.string.addon_unreachable, name)
    AddonProblem.REFUSED -> stringResource(R.string.addon_refused, name, problem.code ?: 0)
    AddonProblem.NOT_UNDERSTOOD -> stringResource(R.string.addon_not_understood, name)
}

/** How long nothing is typed before a search goes out by itself. */
private const val TYPING_MILLIS = 700L

/** How many titles before the end more are fetched. */
private const val AHEAD = 20

/** The cards that hold the place of titles on their way. */
private const val BLANKS = 8
