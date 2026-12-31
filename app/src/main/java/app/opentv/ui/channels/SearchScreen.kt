/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import android.app.Activity
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backspace
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Checkbox
import androidx.compose.material3.IconButton
import android.widget.Toast
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import app.opentv.ui.RemoteTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.opentv.core.ServiceLocator
import app.opentv.player.ExternalPlayer
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.core.DeepLinks
import app.opentv.core.VoiceSearch
import app.opentv.data.model.Channel
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.shownName
import app.opentv.data.parser.displayTitle
import app.opentv.ui.ChannelsViewModel
import app.opentv.ui.ChoiceChip
import app.opentv.ui.ComesBack
import app.opentv.ui.VodViewModel
import app.opentv.ui.isCompactWidth
import app.opentv.ui.rememberWayBack
import app.opentv.ui.settings.languageLabel
import coil3.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Channel search with an on-screen keyboard.
 *
 * Android TV's default text field punts to "type on your phone", which is useless if your phone
 * isn't to hand. This screen draws its own d-pad keyboard so search works with the remote alone,
 * and shows matching channels live as you type.
 */
@Composable
fun SearchScreen(
    onPlayChannel: (Channel) -> Unit,
    onOpenMovie: (Movie) -> Unit,
    onOpenSeries: (Series) -> Unit,
    onBack: () -> Unit,
    initialQuery: String = "",
    // Opened by the remote's search key: start listening straight away, where the device can.
    startWithVoice: Boolean = false,
    viewModel: ChannelsViewModel = viewModel(),
    vodViewModel: VodViewModel = viewModel(),
    guideViewModel: GuideSearchViewModel = viewModel(),
) = ComesBack {
    // Starts with whatever a deep link (opentv://search?q=…) asked for; empty otherwise. Still there after
    // Back from what was found: often the first film of that name isn't the right one. (#255)
    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val externalDefault by remember { ServiceLocator.get(context).settings.externalPlayerDefault }.collectAsState()
    val settings = remember { ServiceLocator.get(context).settings }
    val includeHidden by settings.searchIncludeHidden.collectAsState()
    val channelResults by viewModel.searchResults.collectAsState()
    val movieResults by vodViewModel.movieResults.collectAsState()
    val seriesResults by vodViewModel.seriesResults.collectAsState()
    val programmeResults by guideViewModel.results.collectAsState()
    val anyResults = channelResults.isNotEmpty() || movieResults.isNotEmpty() || seriesResults.isNotEmpty() ||
        programmeResults.isNotEmpty()
    val languages by vodViewModel.resultLanguages.collectAsState()
    // Stays chosen for the next search, too. Where nothing is in that language, everything is shown.
    var chosenLanguage by rememberSaveable { mutableStateOf<String?>(null) }
    val language = chosenLanguage?.takeIf { it in languages.all }

    LaunchedEffect(query) {
        viewModel.setSearchQuery(query)
        vodViewModel.setVodSearchQuery(query)
        guideViewModel.setQuery(query)
    }
    BackHandler { onBack() }

    // Voice search (#32): the device's own recogniser listens and its best guess becomes the
    // query. The button only exists where a recogniser does.
    val voiceAvailable = remember { VoiceSearch.isAvailable(context) }
    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        VoiceSearch.queryFrom(result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))
            ?.let { query = it }
    }
    fun listen() {
        // Listed is not the same as willing: a recogniser can vanish between the check and the press.
        runCatching { voiceLauncher.launch(VoiceSearch.intent()) }
    }
    // Saveable, so coming back to Search from a channel does not start listening all over again.
    var voiceStarted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (startWithVoice && voiceAvailable && !voiceStarted) {
            voiceStarted = true
            listen()
        }
    }
    val includeHiddenToggle: @Composable () -> Unit = {
        IncludeHiddenToggle(checked = includeHidden, onToggle = { settings.setSearchIncludeHidden(!includeHidden) })
    }
    val micButton: @Composable () -> Unit = {
        if (voiceAvailable) {
            IconButton(onClick = { listen() }) {
                Icon(Icons.Filled.Mic, contentDescription = stringResource(R.string.search_voice))
            }
        }
    }

    val results: @Composable () -> Unit = {
        when {
            query.isBlank() -> Hint(stringResource(R.string.search_start_hint))
            query.trim().length < 2 -> Hint(stringResource(R.string.common_keep_typing))
            !anyResults -> Hint(stringResource(R.string.search_no_results, query))
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (channelResults.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.common_channels)) }
                    items(channelResults, key = { "c${it.key}" }) { row ->
                        val toggleFavourite = {
                            val adding = !row.primary.favourite
                            viewModel.toggleFavourite(row)
                            Toast.makeText(
                                context,
                                context.getString(
                                    if (adding) R.string.guide_favourite_added else R.string.guide_favourite_removed,
                                    row.shownName,
                                ),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        SearchResultRow(
                            row = row,
                            onClick = {
                                // The "external player" setting applies here too.
                                if (externalDefault) scope.launch { ExternalPlayer.play(context, row.primary, chooser = false) }
                                else onPlayChannel(row.primary)
                            },
                            onToggleFavourite = toggleFavourite,
                        )
                    }
                }
                // What's on: programmes in the guide whose title or description matches.
                if (programmeResults.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.guide_search_section)) }
                    items(programmeResults, key = { "p${it.programme.epgChannelId}:${it.programme.startUtcMillis}" }) { hit ->
                        GuideSearchRow(hit) { channel ->
                            if (externalDefault) scope.launch { ExternalPlayer.play(context, channel, chooser = false) }
                            else onPlayChannel(channel)
                        }
                    }
                }
                // The same film can be there once for every language it was dubbed in.
                if (languages.all.size > 1) {
                    item(key = "languages") {
                        LazyRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item(key = "all") { ChoiceChip(language == null, { chosenLanguage = null }, stringResource(R.string.vod_all)) }
                            items(languages.all, key = { it }) { ChoiceChip(language == it, { chosenLanguage = it }, languageLabel(it)) }
                        }
                    }
                }
                val movies = if (language == null) movieResults else movieResults.filter { languages.ofMovies[it.id] == language }
                val shows = if (language == null) seriesResults else seriesResults.filter { languages.ofShows[it.id] == language }
                if (movies.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.nav_movies)) }
                    items(movies, key = { "m${it.id}" }) { movie ->
                        // Opens the film's page, as a category does, so Download, Favourite and
                        // the external player are all one step away.
                        VodResultRow(movie.displayTitle, movie.posterUrl, movie.year, languages.ofMovies[movie.id]) {
                            onOpenMovie(movie)
                        }
                    }
                }
                if (shows.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.nav_shows)) }
                    items(shows, key = { "s${it.id}" }) { show ->
                        VodResultRow(show.displayTitle, show.posterUrl, show.year, languages.ofShows[show.id]) {
                            onOpenSeries(show)
                        }
                    }
                }
            }
        }
    }

    // A phone held upright has a real keyboard and no room for a d-pad one beside the results:
    // an ordinary text field on top, results underneath.
    if (isCompactWidth()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.nav_search),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f),
                )
                micButton()
                OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
            }
            Spacer(Modifier.height(12.dp))
            // Open ready to type; a search that arrived with its query, or is come back to, has what it needs.
            val fieldFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                // Listening instead, when the search key opened this and there is something to listen.
                if (query.isBlank() && !(startWithVoice && voiceAvailable)) {
                    runCatching { fieldFocus.requestFocus() }
                }
            }
            RemoteTextField(
                value = query,
                onValueChange = { query = it.take(DeepLinks.MAX_QUERY) },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.search_type_name)) },
                modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus),
            )
            // On a line of its own: beside the title it leaves no room for Done in many languages.
            Spacer(Modifier.height(4.dp))
            includeHiddenToggle()
            Spacer(Modifier.height(4.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) { results() }
        }
        return@ComesBack
    }

    // A television has it. A small tablet, or a phone on its side, may not.
    val roomInHeader = LocalConfiguration.current.screenWidthDp >= ROOMY_HEADER_DP
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.nav_search), style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.width(20.dp))
            Text(
                query.ifEmpty { stringResource(R.string.search_type_name) },
                style = MaterialTheme.typography.titleLarge,
                color = if (query.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            // Beside the mic and Done, in the row above the keyboard: Up from the keyboard reaches them all.
            if (roomInHeader) {
                includeHiddenToggle()
                Spacer(Modifier.width(8.dp))
            }
            micButton()
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }

        Spacer(Modifier.height(20.dp))

        Row(Modifier.fillMaxSize()) {
            OnScreenKeyboard(
                onKey = { if (query.length < 40) query += it },
                onSpace = { if (query.length < 40) query += " " },
                onBackspace = { query = query.dropLast(1) },
                onClear = { query = "" },
            value = query,
            )

            Spacer(Modifier.width(28.dp))

            Column(Modifier.weight(1f).fillMaxSize()) {
                // Not under the header: a phone on its side has no height to spare for the keyboard.
                if (!roomInHeader) {
                    includeHiddenToggle()
                    Spacer(Modifier.height(8.dp))
                }
                results()
            }
        }
    }
}

/**
 * "Include hidden": search what the viewer hid as well (#145). Remembered, off by default. A row of
 * its own rather than the Checkbox's own click, so the remote focuses one thing with a label, and a
 * screen reader says label and tick together. Focus changes only colours: the modifier chain keeps its
 * shape while focused.
 */
@Composable
private fun IncludeHiddenToggle(checked: Boolean, onToggle: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .border(2.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(8.dp))
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(6.dp))
        Text(stringResource(R.string.search_include_hidden), style = MaterialTheme.typography.bodyLarge)
    }
}

/** From this width on, the header has room for "Include hidden" beside what is typed and Done. */
private const val ROOMY_HEADER_DP = 840

@Composable
private fun Hint(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
    )
}

@Composable
private fun VodResultRow(name: String, posterUrl: String?, year: Int?, language: String?, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val wayBack = rememberWayBack()
    Row(
        Modifier
            .fillMaxWidth()
            .focusRequester(wayBack.focus)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
            .then(
                if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp))
                else Modifier,
            )
            .clickable { wayBack.leave(); onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = posterUrl,
            contentDescription = null,
            modifier = Modifier.size(width = 34.dp, height = 48.dp).clip(RoundedCornerShape(6.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val about = listOfNotNull(year?.toString(), language?.let { languageLabel(it) })
            if (about.isNotEmpty()) {
                Text(about.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * A channel in the results. OK plays it; a long press, or Right to the star and OK, adds it to
 * favourites or takes it off, without leaving the search. (#60)
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchResultRow(row: ChannelsViewModel.Row, onClick: () -> Unit, onToggleFavourite: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val wayBack = rememberWayBack()
    Row(verticalAlignment = Alignment.CenterVertically) {
    Row(
        Modifier
            .weight(1f)
            .focusRequester(wayBack.focus)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
            .then(
                if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp))
                else Modifier,
            )
            .combinedClickable(onClick = { wayBack.leave(); onClick() }, onLongClick = onToggleFavourite)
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
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                row.now?.let { "${searchTime(it.startUtcMillis)}  ${it.title}" } ?: stringResource(R.string.guide_no_info),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Spacer(Modifier.width(6.dp))
    IconButton(onClick = onToggleFavourite) {
        Icon(
            if (row.primary.favourite) Icons.Filled.Star else Icons.Outlined.StarOutline,
            contentDescription = stringResource(R.string.common_favourite),
            tint = if (row.primary.favourite) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    }
}

private val searchTimeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
private fun searchTime(utcMillis: Long): String = searchTimeFormat.format(Date(utcMillis))
