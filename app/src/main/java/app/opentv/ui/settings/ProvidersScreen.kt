/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.LiveStreamFormat
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.servers
import app.opentv.data.remote.AddressLogin
import app.opentv.data.repo.SourceRepository
import app.opentv.ui.ScreenHeader
import app.opentv.ui.SourcesViewModel
import app.opentv.ui.onboarding.productName
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The provider list: what's connected, with the plumbing to add another or remove one. Removing
 * a source deletes its channels and guide with it — the confirm step is here because that is a
 * lot of data to lose to a stray click on a remote.
 */
@Composable
fun ProvidersScreen(
    onAddSource: () -> Unit,
    onEditSource: (Source) -> Unit,
    onBack: () -> Unit,
    viewModel: SourcesViewModel = viewModel(),
) {
    val ui by viewModel.ui.collectAsState()
    val signedOut by viewModel.signedOutServers.collectAsState()
    var pendingRemove by remember { mutableStateOf<Source?>(null) }
    // The provider whose own page was opened, to put the remote's highlight back where it was.
    var opened by rememberSaveable { mutableStateOf<Long?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        ScreenHeader(stringResource(R.string.settings_providers_title)) {
            OutlinedButton(onClick = onAddSource) { Text(stringResource(R.string.providers_add)) }
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }

        Spacer(Modifier.height(16.dp))

        if (ui.sources.isEmpty()) {
            Text(
                stringResource(R.string.providers_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.widthIn(max = 760.dp),
        ) {
            items(ui.sources, key = { it.id }) { source ->
                ProviderRow(
                    source = source,
                    signedOut = source.id in signedOut,
                    confirming = pendingRemove?.id == source.id,
                    returnedTo = opened == source.id,
                    onReturned = { opened = null },
                    onEdit = {
                        opened = source.id
                        onEditSource(source)
                    },
                    onAskRemove = { pendingRemove = source },
                    onCancelRemove = { pendingRemove = null },
                    onConfirmRemove = {
                        viewModel.delete(source)
                        pendingRemove = null
                    },
                    onSetLiveFormat = { viewModel.setLiveFormat(source, it) },
                    onSetEnabled = { viewModel.setEnabled(source, it) },
                    onSetContent = { live, movies, series -> viewModel.setContent(source, live, movies, series) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderRow(
    source: Source,
    signedOut: Boolean,
    confirming: Boolean,
    returnedTo: Boolean,
    onReturned: () -> Unit,
    onEdit: () -> Unit,
    onAskRemove: () -> Unit,
    onCancelRemove: () -> Unit,
    onConfirmRemove: () -> Unit,
    onSetLiveFormat: (LiveStreamFormat) -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onSetContent: (live: Boolean, movies: Boolean, series: Boolean) -> Unit,
) {
    // The question takes the place of the button that asked it. The remote's highlight has to be
    // led there and back, or the next press lands on something else: on Cancel, so that pressing
    // twice removes nothing.
    val editButton = remember { FocusRequester() }
    val removeButton = remember { FocusRequester() }
    val cancelButton = remember { FocusRequester() }
    var cancelled by remember { mutableStateOf(false) }
    LaunchedEffect(confirming) {
        if (confirming) runCatching { cancelButton.requestFocus() }
        else if (cancelled) runCatching { removeButton.requestFocus() }
        cancelled = false
    }
    LaunchedEffect(Unit) {
        if (returnedTo) {
            runCatching { editButton.requestFocus() }
            onReturned()
        }
    }

    Card {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            // Name on the left, its buttons on the right; on a narrow phone the buttons take a
            // line of their own rather than crushing the name.
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.align(Alignment.CenterVertically)) {
                    Text(source.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (source.enabled) "${source.kind.productName} · ${whereIs(source)}"
                        else stringResource(R.string.provider_off_line, source.kind.productName, whereIs(source)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (signedOut) {
                        Text(
                            stringResource(R.string.server_signed_out),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                FlowRow(Modifier.align(Alignment.CenterVertically)) {
                    if (confirming) {
                        Text(
                            stringResource(R.string.providers_remove_confirm),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.align(Alignment.CenterVertically).padding(end = 8.dp),
                        )
                        TextButton(onClick = onConfirmRemove) { Text(stringResource(R.string.providers_yes_remove)) }
                        TextButton(
                            onClick = {
                                cancelled = true
                                onCancelRemove()
                            },
                            modifier = Modifier.focusRequester(cancelButton),
                        ) { Text(stringResource(R.string.common_cancel)) }
                    } else {
                        TextButton(onClick = onEdit, modifier = Modifier.focusRequester(editButton)) {
                            Text(stringResource(if (signedOut) R.string.server_sign_in_again else R.string.common_edit))
                        }
                        TextButton(onClick = onAskRemove, modifier = Modifier.focusRequester(removeButton)) {
                            Text(stringResource(R.string.common_remove))
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(
                stringResource(R.string.provider_show),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FormatSegment(
                    label = stringResource(if (source.enabled) R.string.provider_on else R.string.provider_off),
                    selected = source.enabled,
                    onClick = { onSetEnabled(!source.enabled) },
                )
                if (source.enabled) {
                    // A playlist and a tuner only have channels, so there's nothing to pick. Plex has none.
                    val vod = source.kind.hasVod
                    ContentToggle(R.string.provider_show_channels, source.syncLive, vod && source.kind.hasLive) {
                        onSetContent(it, source.syncMovies, source.syncSeries)
                    }
                    if (vod) {
                        ContentToggle(R.string.provider_show_movies, source.syncMovies, true) {
                            onSetContent(source.syncLive, it, source.syncSeries)
                        }
                        ContentToggle(R.string.provider_show_series, source.syncSeries, true) {
                            onSetContent(source.syncLive, source.syncMovies, it)
                        }
                    }
                }
            }

            // Stream format is an Xtream-panel concept — M3U sources carry their own URLs, so the
            // choice is meaningless there and hidden.
            if (source.kind == SourceKind.XTREAM) {
                Spacer(Modifier.height(14.dp))
                StreamFormatSelector(selected = source.liveFormat, onSelect = onSetLiveFormat)
            }
        }
    }
}

/**
 * The per-source HLS / MPEG-TS picker. A compact two-option segmented control (the selected
 * container is a filled button, the other outlined) with a one-line hint on when to reach for it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StreamFormatSelector(
    selected: LiveStreamFormat,
    onSelect: (LiveStreamFormat) -> Unit,
) {
    Column {
        Text(
            stringResource(R.string.provider_stream_format),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FormatSegment(
                label = stringResource(R.string.provider_stream_format_hls),
                selected = selected == LiveStreamFormat.HLS,
                onClick = { onSelect(LiveStreamFormat.HLS) },
            )
            FormatSegment(
                label = stringResource(R.string.provider_stream_format_ts),
                selected = selected == LiveStreamFormat.MPEG_TS,
                onClick = { onSelect(LiveStreamFormat.MPEG_TS) },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.provider_stream_format_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * One content type's on/off button — filled with a tick when it's shown. [canToggle] is false for
 * a provider's only content type (an M3U playlist's channels), which the provider switch covers.
 */
@Composable
private fun ContentToggle(label: Int, on: Boolean, canToggle: Boolean, onChange: (Boolean) -> Unit) {
    if (!canToggle) return
    FormatSegment(
        label = (if (on) "✓ " else "") + stringResource(label),
        selected = on,
        onClick = { onChange(!on) },
    )
}

/** One option of the stream-format control: filled when chosen, outlined otherwise. */
/** One button that changes its looks. Were it two that take turns, a press would lose the remote's highlight. */
@Composable
private fun FormatSegment(label: String, selected: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        colors = if (selected) ButtonDefaults.buttonColors() else ButtonDefaults.outlinedButtonColors(),
        border = if (selected) null else ButtonDefaults.outlinedButtonBorder(enabled = true),
        elevation = null,
    ) { Text(label) }
}

/**
 * Of several servers, the one in use, and how many more there are. A Plex address is a string of numbers and letters
 * that means nothing to anyone, so there it's whose login it is.
 */
@Composable
private fun whereIs(source: Source): String {
    if (source.otherUrls != null) {
        val catalog = ServiceLocator.get(LocalContext.current).catalogRepository
        return "${hostOf(catalog.serverInUse(source))} +${source.servers.size - 1}"
    }
    return source.username?.ifBlank { null }?.takeIf { source.kind == SourceKind.PLEX } ?: hostOf(source.url)
}

/** Host only — the full URL carries the login and has no place on a settings list. Of a playlist on the device, its name. */
internal fun hostOf(url: String): String = when {
    SourceRepository.isChosen(url) -> SourceRepository.fileName(url)
    SourceRepository.isLocal(url) -> SourceRepository.localFile(url)?.name ?: url
    else -> runCatching { java.net.URI(url).host }.getOrNull()
        // Java finds none if there is a _ in it, or a | in the password.
        ?: url.toHttpUrlOrNull()?.host
        ?: AddressLogin.withoutLogin(url)
}
