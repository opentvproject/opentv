/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.opentv.R
import app.opentv.core.PlayerAction
import app.opentv.core.PlayerButton
import app.opentv.core.ServiceLocator
import app.opentv.ui.ScreenHeader
import app.opentv.ui.channels.RecordActionRow

/** Settings → Live TV → Remote buttons: short and long presses in full-screen live TV. */
@Composable
fun RemoteButtonsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { ServiceLocator.get(context).settings }
    val actions by settings.playerButtons.collectAsState()
    val holds by settings.playerHolds.collectAsState()
    var holding by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf<PlayerButton?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        ScreenHeader(stringResource(R.string.buttons_title)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }
        Spacer(Modifier.height(12.dp))
        Column(
            Modifier.verticalScroll(rememberScrollState()).widthIn(max = 760.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ButtonsNote(stringResource(R.string.buttons_note))
            for (button in PlayerButton.entries.filterNot { it == PlayerButton.OK }) {
                val action = actions[button] ?: button.defaultAction
                RecordActionRow(
                    "${stringResource(button.label())}: ${action.label()}",
                ) { holding = false; choosing = button }
            }
            ButtonsNote(stringResource(R.string.buttons_controls_note))
            for (button in PlayerButton.entries) {
                val label = stringResource(R.string.buttons_hold, stringResource(button.label()))
                val action = holds[button]?.label() ?: stringResource(R.string.buttons_normal)
                RecordActionRow("$label: $action") { holding = true; choosing = button }
            }
            OutlinedButton(onClick = settings::resetPlayerButtons) { Text(stringResource(R.string.settings_size_reset)) }
            Spacer(Modifier.height(24.dp))
        }
    }

    choosing?.let { button ->
        ActionDialog(
            title = if (holding) stringResource(R.string.buttons_hold, stringResource(button.label()))
                else stringResource(button.label()),
            holding = holding,
            selected = if (holding) holds[button] else actions[button] ?: button.defaultAction,
            onSelect = {
                if (holding) settings.setPlayerHold(button, it) else if (it != null) settings.setPlayerButton(button, it)
                choosing = null
            },
            onDismiss = { choosing = null },
        )
    }
}

@Composable
private fun ActionDialog(
    title: String,
    holding: Boolean,
    selected: PlayerAction?,
    onSelect: (PlayerAction?) -> Unit,
    onDismiss: () -> Unit,
) {
    // Open on the current choice: the list is longer than the dialog on most TVs.
    val selectedFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        LaunchedEffect(Unit) { runCatching { selectedFocus.requestFocus() } }
        Column(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(20.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(12.dp))
            // Takes what height is left, so Cancel stays on screen at the larger interface sizes.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                val options = if (holding) listOf(null) + PlayerAction.entries else PlayerAction.entries
                for (action in options) {
                    val isSelected = action == selected
                    RecordActionRow(
                        action?.label() ?: stringResource(R.string.buttons_normal),
                        primary = isSelected,
                        modifier = Modifier
                            .then(if (isSelected) Modifier.focusRequester(selectedFocus) else Modifier)
                            .semantics { this.selected = isSelected },
                    ) { onSelect(action) }
                }
            }
            Spacer(Modifier.height(8.dp))
            RecordActionRow(stringResource(R.string.common_cancel)) { onDismiss() }
        }
    }
}

@Composable
private fun ButtonsNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@StringRes
private fun PlayerButton.label(): Int = when (this) {
    PlayerButton.UP -> R.string.buttons_up
    PlayerButton.DOWN -> R.string.buttons_down
    PlayerButton.LEFT -> R.string.buttons_left
    PlayerButton.RIGHT -> R.string.buttons_right
    PlayerButton.OK -> R.string.buttons_ok
    PlayerButton.MENU -> R.string.buttons_menu
}

@Composable
private fun PlayerAction.label(): String = when (this) {
    PlayerAction.PREVIOUS_CHANNEL -> stringResource(R.string.buttons_action_previous)
    PlayerAction.NEXT_CHANNEL -> stringResource(R.string.buttons_action_next)
    PlayerAction.CHANNEL_LIST -> stringResource(R.string.common_channels)
    PlayerAction.QUALITY -> stringResource(R.string.player_quality)
    PlayerAction.SHOW_CONTROLS -> stringResource(R.string.buttons_action_controls)
    PlayerAction.REWIND -> stringResource(R.string.player_rewind)
    PlayerAction.FORWARD -> stringResource(R.string.player_forward)
    PlayerAction.LAST_CHANNEL -> stringResource(R.string.zap_last_channel)
    PlayerAction.PLAY_PAUSE -> stringResource(R.string.common_play) + " / " + stringResource(R.string.player_pause)
    PlayerAction.INFO -> stringResource(R.string.player_info)
    PlayerAction.NOTHING -> stringResource(R.string.buttons_action_nothing)
}
