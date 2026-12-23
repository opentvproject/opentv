/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.opentv.R
import app.opentv.data.model.StremioStream
import app.opentv.data.repo.Addons
import app.opentv.ui.theme.OwnHighlight
import kotlinx.coroutines.flow.Flow

/**
 * What the viewer's Stremio add-ons have to play for a title. They are all asked at once, and the list
 * grows as the answers come.
 *
 * @param find asks them. Null if they can't be told which title it is.
 * @param title what is being looked for, if the page behind doesn't make that plain.
 * @param wasPlayed whether a stream is the one that was played the last time. It comes first.
 * @param carryOn goes on with that one, without waiting to be told.
 */
@Composable
internal fun AddonStreamPicker(
    find: suspend () -> Flow<Addons.Found>?,
    onPick: (StremioStream) -> Unit,
    onDismiss: () -> Unit,
    title: String? = null,
    wasPlayed: (StremioStream) -> Boolean = { false },
    carryOn: Boolean = false,
) {
    var found by remember { mutableStateOf<Addons.Found?>(null) }
    var streams by remember { mutableStateOf(emptyList<StremioStream>()) }
    var isUnknown by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val isLast by rememberUpdatedState(wasPlayed)
    LaunchedEffect(attempt) {
        found = null
        streams = emptyList()
        val answers = find()
        if (answers == null) isUnknown = true
        else answers.collect { now ->
            // Whatever comes later goes to the end: nothing may move under a thumb.
            streams = if (streams.isEmpty()) now.streams.sortedByDescending(isLast) else streams + now.streams.drop(streams.size)
            found = now
        }
    }

    val done = isUnknown || found?.done == true
    LaunchedEffect(streams, done, wasPlayed) {
        val last = streams.firstOrNull(wasPlayed).takeIf { carryOn }
        // Nobody needs asking which of one.
        val only = streams.singleOrNull().takeIf { done && found?.problem == null }
        (last ?: only)?.let(onPick)
    }

    // As wide as there is room for: what tells streams apart is long.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .padding(20.dp)
                .widthIn(max = 640.dp).fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(20.dp),
        ) {
            Text(stringResource(R.string.vod_addon_pick_title), style = MaterialTheme.typography.titleLarge)
            if (title != null) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(12.dp))
            when {
                // It may start by itself any moment.
                !done && (carryOn || streams.isEmpty()) -> Finding()
                streams.isEmpty() -> {
                    Text(
                        stringResource(whyNone(found, isUnknown)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    if (found?.problem != null) Button(onClick = { attempt++ }) { Text(stringResource(R.string.common_try_again)) }
                    else Button(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
                }
                else -> Streams(streams, wasPlayed, done, onPick, Modifier.weight(1f, fill = false))
            }
        }
    }
}

private fun whyNone(found: Addons.Found?, isUnknown: Boolean): Int = when {
    isUnknown || found == null -> R.string.vod_addon_none
    found.asked == 0 -> R.string.addon_none_plays
    found.problem != null -> R.string.addon_none_answered
    found.elsewhere > 0 -> R.string.addon_only_torrents
    else -> R.string.addon_no_streams
}

@Composable
private fun Finding() {
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.vod_addon_loading), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Streams(
    streams: List<StremioStream>,
    wasPlayed: (StremioStream) -> Boolean,
    done: Boolean,
    onPick: (StremioStream) -> Unit,
    modifier: Modifier,
) {
    // The highlight of a remote goes to the first one, as there is nothing else here.
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos {}
        runCatching { first.requestFocus() }
    }
    val fromSeveral = remember(streams) { streams.distinctBy { it.addonName }.size > 1 }
    OwnHighlight {
        LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(streams) { index, stream ->
                StreamRow(
                    stream,
                    addonName = stream.addonName.takeIf { fromSeveral },
                    wasPlayed = wasPlayed(stream),
                    modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                    onClick = { onPick(stream) },
                )
            }
            if (!done) item(key = "finding") { Finding() }
        }
    }
}

@Composable
private fun StreamRow(
    stream: StremioStream,
    addonName: String?,
    wasPlayed: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val quiet = if (focused) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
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
        Icon(
            if (wasPlayed) Icons.Filled.History else Icons.Filled.PlayArrow,
            contentDescription = null,
            tint = if (focused) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                stream.title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (focused) MaterialTheme.colorScheme.onPrimaryContainer else Color.Unspecified,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            stream.details?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = quiet,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            addonName?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelMedium,
                    color = quiet,
                    maxLines = 1,
                )
            }
        }
    }
}
