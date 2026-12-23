/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.radio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.radio.RadioPhase
import app.opentv.ui.theme.OwnHighlight

/**
 * What the radio is playing, along the bottom of the main screen for as long as it is on. The name
 * opens the radio's own screen; [focus] takes the remote to it.
 */
@Composable
internal fun RadioBar(isTelevision: Boolean, focus: FocusRequester, onOpen: () -> Unit) = OwnHighlight {
    val context = LocalContext.current
    val radio = remember { ServiceLocator.get(context).radio }
    val focusManager = LocalFocusManager.current
    val state = radio.state.collectAsState().value ?: return@OwnHighlight
    val colours = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(colours.surfaceVariant)
            // Some televisions cut off the edge of the picture.
            .padding(horizontal = if (isTelevision) 24.dp else 8.dp)
            .padding(top = 4.dp, bottom = if (isTelevision) 12.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        var focused by remember { mutableStateOf(false) }
        Row(
            Modifier
                .weight(1f)
                .focusRequester(focus)
                .onFocusChanged { focused = it.isFocused }
                .clip(RoundedCornerShape(10.dp))
                .background(if (focused) colours.primary else colours.surfaceVariant)
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StationLogo(state.station.logoUrl, corner = 6.dp, modifier = Modifier.size(40.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    state.station.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (focused) colours.onPrimary else colours.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val line = when (state.phase) {
                    RadioPhase.CONNECTING -> stringResource(R.string.sync_connecting)
                    RadioPhase.PLAYING -> state.song ?: state.now?.title
                    RadioPhase.PAUSED -> stringResource(R.string.ts_paused)
                    RadioPhase.INTERRUPTED -> stringResource(R.string.radio_interrupted)
                    RadioPhase.FAILED -> state.message
                }
                if (!line.isNullOrBlank()) {
                    Text(
                        line,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (focused) colours.onPrimary else colours.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(Modifier.width(4.dp))
        BarButton(
            if (state.wantsSound) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            stringResource(
                when {
                    state.wantsSound -> R.string.player_pause
                    state.phase == RadioPhase.FAILED -> R.string.common_try_again
                    else -> R.string.common_play
                },
            ),
        ) { radio.togglePlaying() }
        BarButton(Icons.Filled.PowerSettingsNew, stringResource(R.string.radio_switch_off)) { withRemote ->
            // The bar goes with the radio, and the remote would be left on nothing.
            if (withRemote) focusManager.moveFocus(FocusDirection.Up)
            radio.stop()
        }
    }
}

/** [onClick] is told whether the remote is on the button, rather than a finger. */
@Composable
private fun BarButton(icon: ImageVector, label: String, onClick: (withRemote: Boolean) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val colours = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(48.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(CircleShape)
            .background(if (focused) colours.primary else colours.surfaceVariant)
            .clickable(role = Role.Button) { onClick(focused) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = if (focused) colours.onPrimary else colours.onSurface)
    }
}
