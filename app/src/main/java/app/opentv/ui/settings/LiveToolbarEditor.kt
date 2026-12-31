/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.LiveTool
import app.opentv.core.LiveToolbarOrder
import app.opentv.ui.ScreenHeader
import app.opentv.ui.channels.RecordActionRow

@OptIn(ExperimentalFoundationApi::class)
/** Settings → Live TV → Live TV toolbar: which buttons the bar over a live channel has, and in what order (issue #201). */
@Composable
internal fun LiveToolbarEditor(onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { AppSettings.get(context) }
    val saved by settings.liveToolbar.collectAsState()
    var moving by remember { mutableStateOf<LiveTool?>(null) }
    var position by remember { mutableStateOf(0) }
    val layout = moving?.let { saved.move(it, position) } ?: saved
    var editing by remember { mutableStateOf<LiveTool?>(null) }
    // Not on Reset, where the page would open otherwise: with OK pressed once too often, the viewer's order would be gone.
    var returnTo by remember { mutableStateOf(saved.order.firstOrNull()) }
    fun finishMove(save: Boolean) {
        if (save) settings.setLiveToolbar(layout)
        returnTo = moving
        moving = null
    }

    BackHandler {
        if (moving != null) finishMove(false) else onBack()
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp)
            .onPreviewKeyEvent { event ->
                if (moving == null) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionUp, Key.DirectionDown -> if (event.type == KeyEventType.KeyDown) {
                        val step = if (event.key == Key.DirectionUp) -1 else 1
                        position = (position + step).coerceIn(layout.order.indices)
                    }
                    Key.Back, Key.Escape -> if (event.type == KeyEventType.KeyUp) finishMove(false)
                    Key.DirectionLeft, Key.DirectionRight -> Unit
                    else -> return@onPreviewKeyEvent false
                }
                true
            },
    ) {
        ScreenHeader(stringResource(R.string.live_toolbar_title)) {
            OutlinedButton(onClick = { if (moving == null) onBack() else finishMove(true) }) {
                Text(stringResource(if (moving == null) R.string.common_done else R.string.common_save))
            }
        }
        // Its words are about a remote's keys. A finger touches a button, and then the place where it should go.
        if (settings.appMode.collectAsState().value == AppSettings.AppMode.TV) {
            Text(stringResource(R.string.live_toolbar_hint), style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(8.dp))
        Column(Modifier.verticalScroll(rememberScrollState())) {
            RecordActionRow(stringResource(R.string.settings_size_reset)) {
                if (moving == null) settings.setLiveToolbar(LiveToolbarOrder.DEFAULT)
            }
            layout.order.forEachIndexed { index, tool ->
                key(tool) {
                    val reveal = remember { BringIntoViewRequester() }
                    val focus = remember { FocusRequester() }
                    val hidden = if (tool in layout.hidden) " · " + stringResource(R.string.categories_hidden_badge) else ""
                    val name = stringResource(tool.label())
                    val picked = tool == moving
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RecordActionRow(
                            (if (picked) "↕  " else "") + "${index + 1}. $name$hidden",
                            modifier = Modifier.weight(1f).focusRequester(focus).bringIntoViewRequester(reveal)
                                .onPreviewKeyEvent { event ->
                                    if (moving == null && (event.key == Key.Menu || event.key == Key.Info)) {
                                        if (event.type == KeyEventType.KeyUp) editing = tool
                                        true
                                    } else false
                                },
                            primary = picked,
                        ) {
                            when {
                                picked -> finishMove(true)
                                moving == null -> {
                                    position = index
                                    moving = tool
                                }
                                else -> position = index
                            }
                        }
                        if (moving == null) {
                            OutlinedButton(onClick = { editing = tool }) { Text(stringResource(R.string.common_edit)) }
                        }
                    }
                    if (picked || returnTo == tool && editing == null) {
                        LaunchedEffect(index, picked) {
                            // The same row can keep focus while moving completely off screen.
                            withFrameNanos { }
                            focus.requestFocus()
                            reveal.bringIntoView()
                            returnTo = null
                        }
                    }
                }
            }
        }
    }

    editing?.let { tool ->
        val index = layout.order.indexOf(tool)
        fun apply(change: LiveToolbarOrder) {
            settings.setLiveToolbar(change)
            returnTo = tool
            editing = null
        }
        Dialog(onDismissRequest = { editing = null }) {
            Column(
                Modifier.background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                    .verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(stringResource(tool.label()), style = MaterialTheme.typography.titleLarge)
                if (tool.canHide) {
                    val action = if (tool in layout.hidden) R.string.channels_show else R.string.settings_content_hide_confirm
                    RecordActionRow(stringResource(action)) { apply(layout.toggle(tool)) }
                }
                if (index > 0) {
                    RecordActionRow(stringResource(R.string.guide_favourite_move_top)) { apply(layout.move(tool, 0)) }
                    RecordActionRow(stringResource(R.string.categories_move_up)) { apply(layout.move(tool, index - 1)) }
                }
                if (index < layout.order.lastIndex) {
                    RecordActionRow(stringResource(R.string.categories_move_down)) { apply(layout.move(tool, index + 1)) }
                }
                RecordActionRow(stringResource(R.string.common_cancel)) { editing = null }
            }
        }
    }
}

private fun LiveTool.label() = when (this) {
    LiveTool.REWIND -> R.string.player_rewind
    LiveTool.PLAY_PAUSE -> R.string.player_pause
    LiveTool.FORWARD -> R.string.player_forward
    LiveTool.LIVE -> R.string.ts_live
    LiveTool.INFO -> R.string.player_info
    LiveTool.CHANNELS -> R.string.common_channels
    LiveTool.LAST -> R.string.zap_last_channel
    LiveTool.NUMBER -> R.string.zap_number
    LiveTool.FAVOURITE -> R.string.common_favourite
    LiveTool.SUBTITLES -> R.string.player_subtitles
    LiveTool.AUDIO -> R.string.player_audio
    LiveTool.QUALITY -> R.string.player_quality
    LiveTool.ASPECT -> R.string.player_aspect
    LiveTool.STATS -> R.string.player_stats
    LiveTool.RECORD -> R.string.player_record
    LiveTool.MULTIVIEW -> R.string.mv_title
    LiveTool.CAST -> R.string.cast_title
    LiveTool.POP_OUT -> R.string.player_pop_out
}
