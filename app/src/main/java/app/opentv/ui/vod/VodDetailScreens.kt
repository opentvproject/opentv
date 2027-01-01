/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import kotlinx.coroutines.flow.map
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.data.model.DownloadStatus
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Series
import app.opentv.data.parser.displayTitle
import app.opentv.player.ExternalPlayer
import androidx.compose.runtime.produceState
import androidx.compose.material.icons.filled.Folder
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.work.DownloadSizes
import app.opentv.data.work.Downloads
import app.opentv.ui.TakesHighlight
import app.opentv.ui.isCompactWidth
import app.opentv.ui.VodViewModel
import app.opentv.ui.theme.OwnHighlight
import coil3.compose.AsyncImage
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A film's cinematic detail page: a backdrop hero with title, meta and Watch/Resume + favourite
 * over a gradient scrim, then synopsis, cast and director, and a "more like this" shelf. Opening it
 * enriches the row from the provider (backdrop/cast/genre) if those fields are still bare, so a card
 * that was plain in a grid fills out here.
 */
@Composable
fun MovieDetailScreen(
    movieId: Long,
    onPlay: (Movie) -> Unit,
    onPlayUrl: (key: String, url: String, title: String) -> Unit,
    onDownload: (movie: Movie, copy: Movie) -> Unit,
    onStorageSettings: () -> Unit,
    onOpenMovie: (Movie) -> Unit,
    onOpenPerson: (String) -> Unit,
    onBack: () -> Unit,
    viewModel: VodViewModel = viewModel(),
) {
    BackHandler { onBack() }
    var movie by remember(movieId) { mutableStateOf<Movie?>(null) }
    var moreLike by remember(movieId) { mutableStateOf<List<Movie>>(emptyList()) }
    var resumeExists by remember(movieId) { mutableStateOf(false) }
    val playFocus = remember { FocusRequester() }
    val hasAddons by viewModel.hasAddons.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var choosingStream by remember(movieId) { mutableStateOf(false) }
    val downloadState by viewModel.downloadFlow("movie:$movieId").collectAsState(initial = null)
    var downloadPicker by remember(movieId) { mutableStateOf(false) }

    LaunchedEffect(movieId) {
        val loaded = viewModel.movieDetail(movieId)
        movie = loaded
        if (loaded != null) {
            resumeExists = viewModel.resumePosition("movie:${loaded.id}")?.let { !it.isFinished } == true
            moreLike = viewModel.moreLikeThis(loaded)
        }
    }

    val m = movie ?: run { LoadingDetail(); return }

    if (downloadPicker) {
        MovieDownloadDialog(
            movie = m,
            viewModel = viewModel,
            onPick = { copy -> downloadPicker = false; onDownload(m, copy) },
            onStorageSettings = { downloadPicker = false; onStorageSettings() },
            onDismiss = { downloadPicker = false },
        )
    }

    // Land focus on the primary action once the page is up, so a d-pad has somewhere to be.
    TakesHighlight(m.id) { playFocus.requestFocus() }

    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "header") {
            DetailBackdrop(title = m.displayTitle, backdropUrl = m.backdropUrl, posterUrl = m.posterUrl, meta = movieMeta(m)) {
                DetailButton(
                    icon = Icons.Filled.PlayArrow,
                    label = stringResource(if (resumeExists) R.string.vod_resume else R.string.vod_watch_now),
                    primary = true,
                    modifier = Modifier.focusRequester(playFocus),
                ) { onPlay(m) }
                val dl = downloadState
                DetailButton(
                    icon = when {
                        dl?.status == DownloadStatus.COMPLETED -> Icons.Filled.DownloadDone
                        dl?.status == DownloadStatus.DOWNLOADING || dl?.status == DownloadStatus.QUEUED -> Icons.Filled.Downloading
                        else -> Icons.Filled.Download
                    },
                    label = when {
                        dl?.status == DownloadStatus.COMPLETED -> stringResource(R.string.vod_downloaded)
                        dl?.status == DownloadStatus.DOWNLOADING -> stringResource(
                            R.string.vod_downloading_pct,
                            if (dl.totalBytes > 0) ((dl.downloadedBytes * 100L) / dl.totalBytes).toInt() else 0,
                        )
                        dl?.status == DownloadStatus.QUEUED -> stringResource(R.string.vod_download_queued)
                        else -> stringResource(R.string.vod_download)
                    },
                ) {
                    when {
                        dl?.status == DownloadStatus.COMPLETED ->
                            onPlayUrl("movie:${m.id}", Downloads.playbackUrl(dl.filePath), m.displayTitle)
                        dl?.status == DownloadStatus.DOWNLOADING || dl?.status == DownloadStatus.QUEUED -> Unit
                        else -> downloadPicker = true
                    }
                }
                DetailButton(
                    icon = if (m.favourite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    label = stringResource(if (m.favourite) R.string.common_remove_favourite else R.string.common_favourite),
                ) {
                    viewModel.toggleMovieFavourite(m)
                    movie = m.copy(favourite = !m.favourite)
                }
                DetailButton(
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    label = stringResource(R.string.guide_open_external),
                ) { ExternalPlayer.playVod(context, m.streamUrl, m.displayTitle, VOD_USER_AGENT) }
                // Only when the user has add-ons set up — queries them for this film's streams.
                if (hasAddons) {
                    DetailButton(
                        icon = Icons.Filled.Extension,
                        label = stringResource(R.string.vod_addon_sources),
                    ) { choosingStream = true }
                }
            }
        }
        item(key = "info") {
            DetailInfo(
                plot = m.plot,
                cast = m.cast,
                director = m.director,
                genre = m.genre,
                onOpenPerson = onOpenPerson,
            )
        }
        if (moreLike.isNotEmpty()) {
            item(key = "more") {
                Spacer(Modifier.height(4.dp))
                MoviePosterRow(stringResource(R.string.vod_more_like_this), moreLike, onOpenMovie)
            }
        }
    }

    if (choosingStream) {
        AddonStreamPicker(
            find = { viewModel.addonStreams(m) },
            onPick = { stream ->
                choosingStream = false
                viewModel.remember(stream)
                onPlayUrl("movie:${m.id}", stream.url, m.displayTitle)
            },
            onDismiss = { choosingStream = false },
        )
    }
}

/**
 * A show's detail page: the same cinematic header (backdrop, title, meta, synopsis, cast, favourite)
 * above the episode list grouped by season, with a "more like this" shelf at the bottom. Episodes
 * are fetched on demand — pulling every episode of every series up front is what makes a first sync
 * take twenty minutes on a large provider, and most of it is never looked at.
 */
@Composable
fun SeriesDetailScreen(
    seriesId: Long,
    onPlayEpisode: (mediaKey: String, url: String, title: String) -> Unit,
    onStorageSettings: () -> Unit,
    onOpenSeries: (Series) -> Unit,
    onOpenPerson: (String) -> Unit,
    onBack: () -> Unit,
    viewModel: VodViewModel = viewModel(),
) {
    BackHandler { onBack() }
    var series by remember(seriesId) { mutableStateOf<Series?>(null) }
    var moreLike by remember(seriesId) { mutableStateOf<List<Series>>(emptyList()) }
    val playFocus = remember { FocusRequester() }
    val favFocus = remember { FocusRequester() }

    LaunchedEffect(seriesId) {
        val loaded = viewModel.seriesDetail(seriesId)
        series = loaded
        if (loaded != null) {
            viewModel.loadEpisodes(loaded)
            moreLike = viewModel.moreLikeThisSeries(loaded)
        }
    }

    val s = series
    val episodes by (s?.let { viewModel.episodes(it) } ?: viewModel.noEpisodes)
        .collectAsState(initial = emptyList())

    if (s == null) { LoadingDetail(); return }

    // Group episodes by season (seasons ascending, episodes ordered within each) — the classic
    // "episode-by-season" list.
    val seasons = remember(episodes) {
        episodes.groupBy { it.season }
            .mapValues { (_, eps) -> eps.sortedBy { it.episodeNumber } }
            .toSortedMap()
    }

    var seasonToDownload by remember(s.id) { mutableStateOf<Int?>(null) }
    val downloads by viewModel.downloadsByKey().collectAsState(initial = emptyMap())
    // What has been watched, for the tick and the progress line on each episode.
    val watchContext = LocalContext.current
    val watchGraph = remember { app.opentv.core.ServiceLocator.get(watchContext) }
    val watchProfile by watchGraph.settings.activeProfileId.collectAsState()
    val watchScope = rememberCoroutineScope()
    val positions by remember(watchProfile) {
        watchGraph.playbackPositions.observeEpisodes(watchProfile).map { list -> list.associateBy { it.mediaKey } }
    }.collectAsState(initial = emptyMap())

    val next = remember(episodes, positions) { nextUp(episodes, positions) }
    // The remote's highlight belongs on the button that carries on with the show. That one isn't
    // there until the episodes are, so it waits on the next, unless the viewer has moved on by then.
    var placed by remember(s.id) { mutableStateOf(false) }
    var onFavourite by remember { mutableStateOf(false) }
    TakesHighlight(s.id, next == null) {
        val button = if (next == null) favFocus else playFocus.takeIf { !placed || onFavourite }
        placed = true
        button?.requestFocus()
    }

    seasonToDownload?.let { season ->
        // Only what isn't already in the Library (or on its way there) is counted and queued.
        val eps = seasons[season].orEmpty().filter { ep ->
            downloads["ep:${ep.id}"].let { it == null || it.status == DownloadStatus.FAILED }
        }
        SeasonDownloadDialog(
            season = season,
            episodes = eps,
            viewModel = viewModel,
            onConfirm = { seasonToDownload = null; viewModel.downloadSeason(eps, s) },
            onStorageSettings = { seasonToDownload = null; onStorageSettings() },
            onDismiss = { seasonToDownload = null },
        )
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "header") {
            DetailBackdrop(title = s.displayTitle, backdropUrl = s.backdropUrl, posterUrl = s.posterUrl, meta = seriesMeta(s)) {
                if (next != null) {
                    val verb = stringResource(if (next.begun) R.string.vod_resume else R.string.vod_watch_now)
                    val ep = next.episode
                    DetailButton(
                        icon = Icons.Filled.PlayArrow,
                        label = "$verb · S${ep.season}E${ep.episodeNumber}",
                        primary = true,
                        modifier = Modifier.focusRequester(playFocus),
                    ) { onPlayEpisode("ep:${ep.id}", ep.streamUrl, ep.numberedTitle) }
                }
                DetailButton(
                    icon = if (s.favourite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    label = stringResource(if (s.favourite) R.string.common_remove_favourite else R.string.common_favourite),
                    primary = next == null,
                    modifier = Modifier.focusRequester(favFocus).onFocusChanged { onFavourite = it.isFocused },
                ) {
                    viewModel.toggleSeriesFavourite(s)
                    series = s.copy(favourite = !s.favourite)
                }
            }
        }
        item(key = "info") {
            DetailInfo(
                plot = s.plot,
                cast = s.cast,
                director = null,
                genre = s.genre,
                onOpenPerson = onOpenPerson,
            )
        }

        if (episodes.isEmpty()) {
            item(key = "eploading") {
                Text(
                    stringResource(R.string.vod_loading_episodes),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                )
            }
        } else {
            seasons.forEach { (season, eps) ->
                item(key = "season:$season") {
                    SeasonHeader(season, watchedOf(eps, positions, { "ep:${it.id}" }, { it.episodeNumber })) {
                        SeasonDownloadButton { seasonToDownload = season }
                    }
                }
                val pictures = eps.any { it.stillUrl != null }
                items(eps, key = { it.id }) { ep ->
                    val key = "ep:${ep.id}"
                    val position = positions[key]
                    val playElsewhere = { ExternalPlayer.playVod(watchContext, ep.streamUrl, ep.numberedTitle, VOD_USER_AGENT) }
                    EpisodeRow(
                        label = "S${ep.season}E${ep.episodeNumber}",
                        // Some portals only have numbers for them.
                        title = ep.title.ifBlank { stringResource(R.string.vod_episode, ep.episodeNumber) },
                        position = position,
                        onPlay = { onPlayEpisode(key, ep.streamUrl, ep.numberedTitle) },
                        onLongPress = playElsewhere,
                        onToggleWatched = { watchScope.launch { watchGraph.toggleWatched(key, watchProfile, position) } },
                        look = EpisodeLook(ep.stillUrl, ep.plot?.ifBlank { null }, pictures),
                    ) {
                        // In sight, not only on a long press, which nobody found (#132).
                        EpisodeIconButton(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.guide_open_external), onClick = playElsewhere)
                        EpisodeDownloadButton(downloads[key]?.status) { viewModel.downloadEpisode(ep, s) }
                    }
                }
            }
        }

        if (moreLike.isNotEmpty()) {
            item(key = "more") {
                Spacer(Modifier.height(12.dp))
                SeriesPosterRow(stringResource(R.string.vod_more_like_this), moreLike, onOpenSeries)
            }
        }
    }
}

// ---- Shared detail pieces ----------------------------------------------------------------------

/**
 * The hero header, Plex-style: the poster always shown as an elevated card on the left, with the
 * title, meta line and action buttons beside it, over a backdrop background that falls back to the
 * poster and then to a plain gradient.
 *
 * Built so the hero is **never blank**. Two independent failure modes are covered: a provider that
 * ships a non-null but dead `backdropUrl` (real on the user's box — a good poster, a blank blue
 * hero) now falls the *background* through backdrop → poster → gradient via Coil's `onError`; and
 * the poster *card* falls back to a titled gradient tile if its own URL is missing or dead. So even
 * a title with no backdrop at all and a broken poster still shows its name over the app gradient
 * beside an intentional-looking placeholder card, never an empty rectangle.
 */
@Composable
internal fun DetailBackdrop(
    title: String,
    backdropUrl: String?,
    posterUrl: String?,
    meta: String,
    /** The picture is no poster, and is to be seen as a whole. */
    wholePoster: Boolean = false,
    actions: @Composable RowScope.() -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(360.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        // Background: try the backdrop, fall back to the poster on load error, then to the gradient
        // alone. Coil silently renders nothing on a failed load, so we drive the fallback from the
        // error callback rather than trusting a non-null URL to actually resolve.
        val bgCandidates = remember(backdropUrl, posterUrl) { listOfNotNull(backdropUrl, posterUrl).distinct() }
        var bgIndex by remember(bgCandidates) { mutableStateOf(0) }
        bgCandidates.getOrNull(bgIndex)?.let { model ->
            AsyncImage(
                model = model,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
                onError = { if (bgIndex < bgCandidates.lastIndex) bgIndex++ },
            )
        }
        // Scrim: keeps text readable over any art, and — with no art at all — is itself the tasteful
        // gradient the hero falls back to.
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.20f),
                    0.5f to Color.Black.copy(alpha = 0.45f),
                    1f to Color.Black.copy(alpha = 0.92f),
                ),
            ),
        )
        // A phone held upright can't fit the buttons beside the poster: they drop to their own
        // row underneath, which scrolls sideways if there are more than fit.
        if (isCompactWidth()) {
            Column(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    HeroPosterCard(posterUrl = posterUrl, title = title, whole = wholePoster)
                    Column(Modifier.weight(1f)) {
                        Text(
                            title,
                            style = MaterialTheme.typography.headlineSmall,
                            color = Color.White,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (meta.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(meta, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.85f))
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions,
                )
            }
            return@Box
        }
        Row(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            HeroPosterCard(posterUrl = posterUrl, title = title, whole = wholePoster)
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineLarge,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (meta.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(meta, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.85f))
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions,
                )
            }
        }
    }
}

/**
 * The poster shown as an elevated, rounded card in the hero — the piece that guarantees the header
 * always has real art. When the poster URL is missing or fails to load, it falls back to a gradient
 * tile carrying the title's initial, so the card still reads as intentional rather than broken. Not
 * focusable by design: it is decoration, and the Watch/Resume and favourite buttons remain the
 * hero's d-pad targets.
 */
@Composable
private fun HeroPosterCard(posterUrl: String?, title: String, whole: Boolean) {
    var posterFailed by remember(posterUrl) { mutableStateOf(false) }
    Box(
        Modifier
            .width(128.dp)
            .height(192.dp)
            .shadow(12.dp, RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (posterUrl != null && !posterFailed) {
            AsyncImage(
                model = posterUrl,
                contentDescription = title,
                contentScale = if (whole) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
                onError = { posterFailed = true },
            )
        } else {
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        0f to MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                        1f to MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    title.trim().take(1).uppercase(),
                    style = MaterialTheme.typography.displaySmall,
                    color = Color.White,
                )
            }
        }
    }
}

/**
 * The body under the hero: a genre chip row, the synopsis, and Plex-style **clickable** Cast and
 * Director rows. Tapping a person opens the Person screen ([onOpenPerson]) — everything else in the
 * library featuring them. Each block appears only when the provider gave us something for it.
 *
 * Rows bleed to the screen edge (their own 24dp content padding) rather than sitting inside a padded
 * Column, so a long cast list scrolls cleanly to the edge on a d-pad instead of stopping short.
 *
 * Without [onOpenPerson] the people are plain text, for titles that aren't from the library.
 */
@Composable
internal fun DetailInfo(
    plot: String?,
    cast: String?,
    director: String?,
    genre: String?,
    onOpenPerson: ((String) -> Unit)?,
) {
    val genres = remember(genre) { splitNames(genre, ',', '|', '/') }
    val castList = remember(cast) { splitNames(cast, ',') }
    val directors = remember(director) { splitNames(director, ',') }

    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
        if (genres.isNotEmpty()) {
            ChipRow(genres.size, key = { genres[it] }) { GenreChip(genres[it]) }
            Spacer(Modifier.height(16.dp))
        }
        plot?.takeIf { it.isNotBlank() }?.let { LabeledBlock(stringResource(R.string.vod_synopsis), it, reachable = onOpenPerson == null) }
        if (onOpenPerson == null) {
            if (castList.isNotEmpty()) LabeledBlock(stringResource(R.string.vod_cast), castList.joinToString(", "), reachable = true)
            if (directors.isNotEmpty()) LabeledBlock(stringResource(R.string.vod_director), directors.joinToString(", "), reachable = true)
            return@Column
        }
        if (castList.isNotEmpty()) {
            Spacer(Modifier.height(18.dp))
            SectionLabel(stringResource(R.string.vod_cast))
            Spacer(Modifier.height(8.dp))
            ChipRow(castList.size, key = { castList[it] }) {
                PersonChip(castList[it]) { onOpenPerson(castList[it]) }
            }
        }
        if (directors.isNotEmpty()) {
            Spacer(Modifier.height(18.dp))
            SectionLabel(stringResource(R.string.vod_director))
            Spacer(Modifier.height(8.dp))
            ChipRow(directors.size, key = { directors[it] }) {
                PersonChip(directors[it]) { onOpenPerson(directors[it]) }
            }
        }
    }
}

/** Splits a provider multi-value string (comma/pipe/slash) into trimmed, de-duplicated, non-blank names. */
private fun splitNames(raw: String?, vararg delimiters: Char): List<String> =
    raw?.split(*delimiters)
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        ?.distinct()
        .orEmpty()

/** A section label ("Cast", "Director") aligned with the page's 24dp gutter. */
@Composable
private fun SectionLabel(label: String) {
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 24.dp),
    )
}

/** @param reachable a remote can go there, where there is nothing else below to bring it into view. */
@Composable
private fun LabeledBlock(label: String, value: String, reachable: Boolean = false) {
    var focused by remember { mutableStateOf(false) }
    Column(
        if (!reachable) Modifier.fillMaxWidth().padding(horizontal = 24.dp) else Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .focusable()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(4.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A horizontal, edge-bleeding shelf of chips — genres or people. */
@Composable
private fun ChipRow(count: Int, key: (Int) -> Any, chip: @Composable (Int) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(count, key = key) { chip(it) }
    }
}

/** A static genre pill. */
@Composable
private fun GenreChip(label: String) {
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

/**
 * A focusable, clickable name chip — a cast member or the director. Focus mirrors the app's cue
 * (primary fill + border), and it is padded to a comfortable d-pad target. Clicking opens the
 * Person screen for that name.
 */
@Composable
private fun PersonChip(name: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val container = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val content = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Text(
        name,
        style = MaterialTheme.typography.titleSmall,
        color = content,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(22.dp))
            .background(container)
            .then(
                if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(22.dp))
                else Modifier,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

/** A focusable pill button for the hero — Watch/Resume and the favourite toggle. */
@Composable
internal fun DetailButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val container = when {
        focused -> MaterialTheme.colorScheme.primary
        primary -> MaterialTheme.colorScheme.primaryContainer
        else -> Color.White.copy(alpha = 0.16f)
    }
    val content = when {
        focused -> MaterialTheme.colorScheme.onPrimary
        primary -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> Color.White
    }
    Row(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .then(
                if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                else Modifier,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = content)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, color = content)
    }
}

/** What a season is called. The first ones have the number 0 for what isn't part of the story. */
@Composable
internal fun seasonName(season: Int): String =
    if (season == 0) stringResource(R.string.vod_specials) else stringResource(R.string.vod_season, season)

/**
 * What stands above the episodes of a season: its name, and how many of them have been watched.
 *
 * @param watched how many, and of how many.
 * @param button beside the rest rather than at the far edge: a remote's Up/Down only finds it when it sits
 *   in line with the episode rows and the chips above.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SeasonHeader(season: Int, watched: Pair<Int, Int>, button: @Composable () -> Unit = {}) {
    val (seen, all) = watched
    Spacer(Modifier.height(8.dp))
    // In some languages a narrow phone hasn't the room for it in one line.
    FlowRow {
        Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
            SectionHeader(seasonName(season))
            // As high as the name, which has its padding below it.
            if (seen > 0) WatchedMark(Modifier.padding(bottom = 4.dp), "$seen/$all".takeIf { seen < all })
        }
        Box(Modifier.align(Alignment.CenterVertically).padding(start = if (seen > 0) 16.dp else 0.dp)) { button() }
    }
}

/** Ticks an episode off as watched, or takes the tick away again, and tells whoever keeps track of that as well. */
internal suspend fun ServiceLocator.Graph.toggleWatched(key: String, profileId: Long, position: PlaybackPosition?) {
    val watched = position?.isFinished != true
    if (watched) playbackPositions.upsert(PlaybackPosition.watched(profileId, key, System.currentTimeMillis()))
    else playbackPositions.delete(profileId, key)
    watchReporter.marked(key, profileId, watched)
}

/** What a list of episodes has to show beside their names. */
internal data class EpisodeLook(
    val picture: String? = null,
    val plot: String? = null,
    /** Others in the list have a picture, so there is a place for one. All the names begin at the same height. */
    val hasPlace: Boolean = picture != null,
)

/**
 * One episode row: season/episode marker, title, and a focus highlight; plays on click. A long
 * press, or held OK on a remote, does the same as one of the [buttons].
 *
 * One that has been watched says so, and steps back, so that the next one to watch stands out.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EpisodeRow(
    label: String?,
    title: String,
    position: PlaybackPosition?,
    onPlay: () -> Unit,
    onLongPress: (() -> Unit)?,
    onToggleWatched: () -> Unit,
    modifier: Modifier = Modifier,
    look: EpisodeLook = EpisodeLook(),
    buttons: @Composable RowScope.() -> Unit = {},
) = OwnHighlight {
    var focused by remember { mutableStateOf(false) }
    val watched = position?.isFinished == true
    val faded = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f).takeIf { watched && !focused }
    // The colour of the highlight is too close to the usual one.
    val accent = MaterialTheme.colorScheme.run { if (focused) onPrimaryContainer else primary }
    val narrow = isCompactWidth()
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 3.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .onFocusChanged { focused = it.isFocused }
                .clip(shape)
                .background(if (focused) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .then(if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
                .combinedClickable(onClick = onPlay, onLongClick = onLongPress)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // On a phone the picture is above the number, which leaves the title the room it had.
            if (look.hasPlace && !narrow) {
                EpisodePicture(look.picture, faded != null, Modifier.width(128.dp))
                Spacer(Modifier.width(16.dp))
            }
            if (label != null || look.hasPlace && narrow) {
                Column(Modifier.width(72.dp)) {
                    if (look.hasPlace && narrow) {
                        EpisodePicture(look.picture, faded != null, Modifier.fillMaxWidth().padding(end = 8.dp, bottom = 4.dp))
                    }
                    if (label != null) Text(label, style = MaterialTheme.typography.titleMedium, color = faded ?: accent)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = faded ?: Color.Unspecified,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                look.plot?.let { plot ->
                    Text(
                        plot,
                        style = MaterialTheme.typography.bodySmall,
                        color = faded ?: MaterialTheme.colorScheme.run { if (focused) onPrimaryContainer else onSurfaceVariant },
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // On a phone there is no room for it beside the title.
                if (watched && narrow) WatchedWord(accent)
                // Part-way through: a thin line shows how far.
                if (position != null && !watched && position.fraction > 0.01f) {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { position.fraction },
                        modifier = Modifier.fillMaxWidth(0.6f).height(3.dp).clip(RoundedCornerShape(2.dp)),
                    )
                }
            }
            if (watched && !narrow) {
                Spacer(Modifier.width(12.dp))
                WatchedWord(accent)
            }
        }
        // Beside the part that plays and not in it: a remote doesn't get at a button within another one.
        Spacer(Modifier.width(6.dp))
        EpisodeIconButton(
            // Ticks are for the watched ones only: those are to be found at a glance.
            if (watched) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
            stringResource(if (watched) R.string.vod_mark_unwatched else R.string.vod_mark_watched),
            tint = if (watched) MaterialTheme.colorScheme.primary else null,
            onClick = onToggleWatched,
        )
        buttons()
        Spacer(Modifier.width(6.dp))
    }
}

/** A picture from an episode. The place stays as it is if there is none, or if it can't be loaded. */
@Composable
private fun EpisodePicture(address: String?, faded: Boolean, modifier: Modifier) = AsyncImage(
    model = address,
    contentDescription = null,
    contentScale = ContentScale.Crop,
    alpha = if (faded) 0.5f else 1f,
    modifier = modifier
        .aspectRatio(16f / 9f)
        .clip(RoundedCornerShape(6.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant),
)

@Composable
private fun WatchedWord(color: Color) = Text(
    stringResource(R.string.vod_watched),
    style = MaterialTheme.typography.labelLarge,
    color = color,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
)

/** A tick with the word for it, or with [count] in its place where only a part has been watched. */
@Composable
internal fun WatchedMark(modifier: Modifier = Modifier, count: String? = null) {
    val word = stringResource(R.string.vod_watched)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Filled.Check,
            contentDescription = word.takeIf { count != null },
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(count ?: word, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1)
    }
}

/** A small icon button on an episode row, styled like its download button. */
@Composable
private fun EpisodeIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = if (focused) MaterialTheme.colorScheme.primary else Color.Transparent
    val fg = if (focused) MaterialTheme.colorScheme.onPrimary else tint ?: MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(8.dp),
    ) {
        Icon(icon, contentDescription = label, tint = fg)
    }
}

/** "Download season" beside a season's heading: queues every episode in it after a confirmation. */
@Composable
private fun SeasonDownloadButton(onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bg = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Download, contentDescription = null, tint = fg, modifier = Modifier.height(18.dp).width(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.vod_download_season), style = MaterialTheme.typography.labelLarge, color = fg)
    }
}

/**
 * Asked before a film downloads: which of the provider's copies to take (when it lists the film in
 * more than one quality) and how big each is, with the free space it has to fit in. The sizes are
 * the provider's real file sizes; a provider that won't report one still downloads fine.
 */
@Composable
private fun MovieDownloadDialog(
    movie: Movie,
    viewModel: VodViewModel,
    onPick: (Movie) -> Unit,
    onStorageSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val options by remember(movie.id) { viewModel.downloadOptions(movie) }
        .collectAsState(initial = listOf(VodViewModel.DownloadOption(movie, "", null)))
    var settled by remember(movie.id) { mutableStateOf(false) }
    val free by produceState<Long?>(null) { value = viewModel.downloadFreeSpace() }
    // "Checking…" only for a moment: a provider that never answers shouldn't look busy forever.
    LaunchedEffect(movie.id) { delay(12_000); settled = true }

    DownloadDialogFrame(stringResource(R.string.vod_download_title, movie.displayTitle), onDismiss) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { delay(60); runCatching { first.requestFocus() } }
        options.forEachIndexed { index, option ->
            val size = option.sizeBytes
            val room = free
            DownloadChoiceRow(
                title = option.qualityLabel.ifBlank { stringResource(R.string.vod_download_original) },
                subtitle = when {
                    size != null && room != null && size > room ->
                        stringResource(R.string.vod_download_too_big, DownloadSizes.format(size))
                    size != null -> DownloadSizes.format(size)
                    settled -> stringResource(R.string.vod_download_size_unknown)
                    else -> stringResource(R.string.vod_download_checking)
                },
                modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
            ) { onPick(option.movie) }
            Spacer(Modifier.height(4.dp))
        }
        DownloadStorageRow(viewModel, free, onStorageSettings)
        DownloadFootnote(stringResource(R.string.vod_download_note))
    }
}

/** Confirms a whole-season download, with the episode count and a size estimate from one episode. */
@Composable
private fun SeasonDownloadDialog(
    season: Int,
    episodes: List<Episode>,
    viewModel: VodViewModel,
    onConfirm: () -> Unit,
    onStorageSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    var estimate by remember(season) { mutableStateOf<Long?>(null) }
    val free by produceState<Long?>(null) { value = viewModel.downloadFreeSpace() }
    LaunchedEffect(season, episodes.size) {
        estimate = viewModel.seasonSizeEstimate(episodes)
    }

    DownloadDialogFrame(stringResource(R.string.vod_download_season_title, season), onDismiss) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { delay(60); runCatching { first.requestFocus() } }
        val size = estimate
        val room = free
        if (episodes.isEmpty()) {
            DownloadChoiceRow(
                title = stringResource(R.string.vod_download_season_done),
                subtitle = null,
                icon = Icons.Filled.DownloadDone,
                modifier = Modifier.focusRequester(first),
                onClick = onDismiss,
            )
            DownloadStorageRow(viewModel, free, onStorageSettings)
            return@DownloadDialogFrame
        }
        DownloadChoiceRow(
            title = stringResource(R.string.vod_download_season_confirm),
            subtitle = when {
                size != null && room != null && size > room ->
                    pluralStringResource(R.plurals.vod_download_season_too_big_n, episodes.size, episodes.size, DownloadSizes.format(size))
                size != null ->
                    pluralStringResource(R.plurals.vod_download_season_size_n, episodes.size, episodes.size, DownloadSizes.format(size))
                else -> pluralStringResource(R.plurals.vod_download_season_count_n, episodes.size, episodes.size)
            },
            modifier = Modifier.focusRequester(first),
            onClick = onConfirm,
        )
        Spacer(Modifier.height(4.dp))
        DownloadChoiceRow(
            title = stringResource(R.string.common_cancel),
            subtitle = null,
            icon = null,
            onClick = onDismiss,
        )
        DownloadStorageRow(viewModel, free, onStorageSettings)
        DownloadFootnote(stringResource(R.string.vod_download_season_note))
    }
}

@Composable
private fun DownloadDialogFrame(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth().widthIn(max = 480.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(20.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

/**
 * Where the download will be saved and how much room is there; selecting it opens the storage
 * settings, where this device, a USB drive or a NAS share can be chosen instead.
 */
@Composable
private fun DownloadStorageRow(viewModel: VodViewModel, freeBytes: Long?, onChange: () -> Unit) {
    val destination = remember { viewModel.downloadDestination() }
    val place = when (destination.target) {
        AppSettings.RecordingTarget.INTERNAL -> stringResource(R.string.vod_download_to_device)
        AppSettings.RecordingTarget.SMB, AppSettings.RecordingTarget.NFS -> stringResource(R.string.vod_download_to_nas, destination.name)
        AppSettings.RecordingTarget.USB -> stringResource(R.string.vod_download_to_usb, destination.name)
    }.trim()
    Spacer(Modifier.height(4.dp))
    DownloadChoiceRow(
        title = stringResource(R.string.vod_download_saving_to, place),
        subtitle = listOfNotNull(
            freeBytes?.let { stringResource(R.string.vod_download_free, DownloadSizes.format(it)) },
            stringResource(R.string.vod_download_change_storage),
        ).joinToString(" · "),
        icon = Icons.Filled.Folder,
        onClick = onChange,
    )
}

@Composable
private fun DownloadFootnote(note: String) {
    Spacer(Modifier.height(8.dp))
    Text(
        note,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun DownloadChoiceRow(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = Icons.Filled.Download,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/** A trailing "download this episode" affordance; the row itself still plays on click. */
@Composable
private fun EpisodeDownloadButton(status: DownloadStatus?, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bg = if (focused) MaterialTheme.colorScheme.primary else Color.Transparent
    val fg = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(8.dp),
    ) {
        val (icon, label) = when (status) {
            DownloadStatus.COMPLETED -> Icons.Filled.DownloadDone to R.string.vod_downloaded
            DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> Icons.Filled.Downloading to R.string.vod_download_queued
            else -> Icons.Filled.Download to R.string.vod_download
        }
        Icon(icon, contentDescription = stringResource(label), tint = fg)
    }
}

@Composable
private fun LoadingDetail() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.vod_detail_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---- Meta lines --------------------------------------------------------------------------------

/** "2021  ·  ★ 7.8  ·  1h 52m" — each part dropped when the provider didn't give it. Genre is shown
 *  separately as its own chip row (see [DetailInfo]), so it stays off this line. */
private fun movieMeta(m: Movie): String = listOfNotNull(
    m.year?.toString(),
    m.rating?.takeIf { it > 0.0 }?.let { "★ ${formatRating(it)}" },
    m.durationSeconds?.takeIf { it > 0 }?.let { formatRuntime(it) },
).joinToString("  ·  ")

/** "2021  ·  ★ 8.1" — series carry no runtime; genre is its own chip row. */
private fun seriesMeta(s: Series): String = listOfNotNull(
    s.year?.toString(),
    s.rating?.takeIf { it > 0.0 }?.let { "★ ${formatRating(it)}" },
).joinToString("  ·  ")

/** Seconds to a compact "1h 52m" / "45m". */
private fun formatRuntime(seconds: Int): String {
    val totalMinutes = seconds / 60
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"
}

/** The user agent on-demand playback uses in the app's own player (see MainActivity's VOD routes). */
private const val VOD_USER_AGENT = "OpenTV/0.1 (Android)"
