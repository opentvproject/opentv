/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.ui.ScreenHeader
import app.opentv.ui.focusWhenReady

internal class TunerSetting(
    val id: String,
    val label: String,
    val help: String,
    val icon: ImageVector? = null,
    val value: String? = null,
    val checked: Boolean? = null,
    val chosen: Boolean? = null,
    val openOnRight: Boolean = true,
    val subtitle: String? = null,
    val panel: (@Composable () -> Unit)? = null,
    val okLabel: String? = null,
    val activate: () -> Unit,
)

/** A small, bounded list. Keep every destination attached so arrows never wait for a scroll. */
@Composable
internal fun TunerMenu(
    title: String,
    rows: List<TunerSetting>,
    onBack: () -> Unit,
    initial: String = rows.first().id,
    onRight: (() -> Unit)? = null,
) {
    val keys = rows.map { it.id }
    var active by rememberSaveable { mutableStateOf(initial) }
    val index = keys.indexOf(active).coerceAtLeast(0)
    val current = rows[index]
    val targets = remember(keys) { List(rows.size) { FocusRequester() } }

    BackHandler(onBack = onBack)
    LaunchedEffect(targets) { targets[index].focusWhenReady() }
    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 18.dp)) {
        ScreenHeader(title, icon = Icons.Filled.LiveTv) {
            HubTextButton(stringResource(R.string.common_back), onBack)
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())
                .onPreviewKeyEvent { event ->
                    if (event.key != Key.DirectionRight && event.key != Key.DirectionLeft) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        if (event.key == Key.DirectionLeft) onBack()
                        else if (onRight != null) onRight()
                        else if (current.checked == null && current.chosen == null && current.openOnRight) current.activate()
                    }
                    true
                }, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEachIndexed { i, row ->
                    key(row.id) {
                        val enabled = row.checked ?: row.chosen
                        val icon = if (enabled == true) Icons.Filled.Check else row.icon ?: Icons.Filled.LiveTv
                        val description = listOfNotNull(row.subtitle, row.value, row.okLabel).distinct()
                            .joinToString(" · ").ifBlank { row.help }
                        HubRow(HubEntry(icon, row.label, description, row.activate),
                            Modifier.focusRequester(targets[i]).onFocusChanged { if (it.isFocused) active = row.id })
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (current.panel != null) current.panel.invoke()
                else Text(current.help, Modifier.verticalScroll(rememberScrollState()))
            }
        }
    }
}
