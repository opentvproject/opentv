/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.AddonTitle
import app.opentv.data.model.AddonTypes
import app.opentv.data.model.AddonVideo
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.remote.AddonException
import app.opentv.data.repo.Addons
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * A film, show or channel from a Stremio add-on. It starts out with what the list it was opened from
 * says of it ([listed]), and fills in as the add-on tells more.
 *
 * What it plays from is another matter: every add-on that has streams is asked for that, once the
 * viewer wants to watch.
 *
 * @param address of the add-on whose list it was.
 */
@Composable
fun AddonTitleScreen(
    address: String,
    listed: AddonTitle,
    onPlay: (mediaKey: String, url: String, title: String) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val addons = graph.addons
    val scope = rememberCoroutineScope()

    var details by remember(address, listed.id) { mutableStateOf(addons.known(address, listed)) }
    var problem by remember(address, listed.id) { mutableStateOf<AddonException?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(address, listed.id, attempt) {
        if (details != null) return@LaunchedEffect
        problem = null
        try {
            details = addons.details(address, listed)
        } catch (e: AddonException) {
            problem = e
        }
    }

    val title = details?.title ?: listed
    fun keyOf(video: AddonVideo) = Addons.keyOf(title.type, video.id)

    val profile by graph.settings.activeProfileId.collectAsState()
    val positions by remember(profile) {
        graph.playbackPositions.observeAddons(profile).map { list -> list.associateBy { it.mediaKey } }
    }.collectAsState(emptyMap())

    // What isn't out yet can't be watched.
    val episodes = remember(details) {
        val now = System.currentTimeMillis()
        details?.takeIf { it.isSeries }?.videos.orEmpty().filter { (it.releasedAtMillis ?: 0) <= now }
    }
    val next = remember(details, episodes, positions) {
        when {
            details?.isSeries ?: (listed.type != AddonTypes.MOVIE && !listed.isLive) -> nextOf(episodes, positions, ::keyOf)
            else -> {
                val itself = details?.itself ?: AddonVideo(listed.id, null)
                NextUp(itself, begun = positions[keyOf(itself)]?.isFinished == false)
            }
        }
    }

    /** What the streams are being looked for, and whether to go on with the one from the last time. */
    var choosing by remember { mutableStateOf<NextUp<AddonVideo>?>(null) }

    val playFocus = remember { FocusRequester() }
    LaunchedEffect(next == null) {
        delay(60)
        if (next != null) runCatching { playFocus.requestFocus() }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "header") {
            DetailBackdrop(title.name, title.backdrop, title.poster, metaOf(title), wholePoster = title.posterIsWhole) {
                if (next != null) {
                    val verb = stringResource(if (next.begun) R.string.vod_resume else R.string.vod_watch_now)
                    val number = next.episode.takeIf { details?.isSeries == true }?.copy(name = null)?.numberedName
                    DetailButton(
                        icon = Icons.Filled.PlayArrow,
                        label = listOfNotNull(verb, number).joinToString(" · "),
                        primary = true,
                        modifier = Modifier.focusRequester(playFocus),
                    ) { choosing = next }
                    if (next.begun) {
                        DetailButton(Icons.Filled.Extension, stringResource(R.string.vod_addon_pick_title)) {
                            choosing = next.copy(begun = false)
                        }
                    }
                }
            }
        }
        item(key = "info") {
            DetailInfo(
                plot = title.plot,
                cast = title.cast.joinToString(","),
                director = title.directors.joinToString(","),
                genre = title.genres.joinToString(","),
                onOpenPerson = null,
            )
        }
        val trouble = problem
        when {
            trouble != null -> item(key = "problem") {
                AddonTrouble(addons.nameOf(address), trouble) { attempt++ }
            }
            details == null && next == null -> note(R.string.vod_loading_episodes)
            details?.isSeries == true && episodes.isEmpty() -> note(R.string.addon_no_episodes)
        }
        for ((season, ofSeason) in episodes.groupBy { it.season }) {
            if (season != null) {
                item(key = "season:$season") {
                    Spacer(Modifier.height(8.dp))
                    SectionHeader(seasonName(season))
                }
            }
            items(ofSeason, key = { "video:${it.id}" }) { video ->
                val position = positions[keyOf(video)]
                EpisodeRow(
                    label = if (season == null) null else "S${season}E${video.number ?: "?"}",
                    title = video.name ?: video.number?.let { stringResource(R.string.vod_episode, it) } ?: title.name,
                    position = position,
                    onPlay = { choosing = NextUp(video, begun = position?.isFinished == false) },
                    onLongPress = null,
                    onToggleWatched = {
                        scope.launch {
                            addons.note(address, title, video)
                            graph.toggleWatched(keyOf(video), profile, position)
                        }
                    },
                )
            }
        }
    }

    choosing?.let { (video, begun) ->
        val before by produceState<Addons.Watched?>(null, video) { value = addons.watched(keyOf(video)) }
        AddonStreamPicker(
            title = listOfNotNull(title.name, video.numberedName.takeIf { details?.isSeries == true }).joinToString(" · "),
            find = { addons.streams(title.type, video) },
            wasPlayed = remember(before) { { stream -> before?.let { addons.isTheOne(it, stream) } == true } },
            carryOn = begun,
            onPick = { stream ->
                choosing = null
                scope.launch {
                    val entry = addons.starting(address, title, video, stream)
                    onPlay(entry.mediaKey, stream.url, entry.label)
                }
            },
            onDismiss = { choosing = null },
        )
    }
}

private fun LazyListScope.note(text: Int) = item(key = "note") {
    Text(
        stringResource(text),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
    )
}

/** The one to go on with. Without seasons they are no story but the latest of something, newest first. */
private fun nextOf(
    episodes: List<AddonVideo>,
    positions: Map<String, PlaybackPosition>,
    keyOf: (AddonVideo) -> String,
): NextUp<AddonVideo>? {
    val numbered = episodes.filter { it.season != null }
    if (numbered.isNotEmpty()) return nextUp(numbered, positions, keyOf, { it.season ?: 0 }, { it.number ?: 0 })
    val begun = episodes.filter { positions[keyOf(it)]?.isFinished == false }.maxByOrNull { positions.getValue(keyOf(it)).updatedAtMillis }
    return (begun ?: episodes.firstOrNull())?.let { NextUp(it, begun = it == begun) }
}

private fun metaOf(title: AddonTitle): String = listOfNotNull(
    title.years,
    title.rating?.let { "★ ${formatRating(it)}" },
    title.runtime,
).joinToString("  ·  ")
