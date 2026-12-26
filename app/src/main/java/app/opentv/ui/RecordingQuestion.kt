/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.opentv.R
import app.opentv.ui.channels.RecordActionRow

/**
 * Asked before a stream is opened that a recording under way would be lost to: most accounts allow one
 * connection, and the recording is using it. The same question Live TV asks.
 *
 * @param keepFirst for one that comes up by itself, where somebody may be pressing OK at something else.
 */
@Composable
fun RecordingQuestion(text: String, goAhead: String, onGoAhead: () -> Unit, onKeep: () -> Unit, keepFirst: Boolean = false) {
    Dialog(onDismissRequest = onKeep) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        Column(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(20.dp),
        ) {
            Text(
                stringResource(R.string.rec_live_warn_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            RecordActionRow(goAhead, if (keepFirst) Modifier else Modifier.focusRequester(first), onClick = onGoAhead)
            RecordActionRow(
                stringResource(R.string.rec_live_warn_keep),
                if (keepFirst) Modifier.focusRequester(first) else Modifier,
                onClick = onKeep,
            )
        }
    }
}
