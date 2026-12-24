/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * The inside of the dialog about one programme of the guide: what it is at the top, and below that
 * the [actions]. However long the description, there is room for actions beside it: each scrolls by itself.
 */
@Composable
internal fun ProgrammeBox(
    title: String,
    line: String,
    description: String?,
    actions: @Composable ColumnScope.() -> Unit,
) {
    // A description that has to be scrolled can have the remote too. It doesn't start there: OK is for the actions.
    val firstAction = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstAction.requestFocus() } }
    BoxWithConstraints {
        // On a phone on its side there is too little left for the actions, so there the whole box scrolls.
        val low = maxHeight < LOW_DP.dp
        Column(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .then(if (low) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(24.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                line,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!description.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                LongText(description, Modifier.heightIn(max = this@BoxWithConstraints.maxHeight * DESCRIPTION_SHARE))
            }
            Spacer(Modifier.height(16.dp))
            // With the chips above them the actions can be taller than a television.
            Column(
                (if (low) Modifier else Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()))
                    .focusRequester(firstAction)
                    .focusGroup(),
                content = actions,
            )
        }
    }
}

/** Buttons to choose from: side by side as far as they fit, and the others below. In a row the last ones had no room. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProgrammeBoxChoices(chips: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { chips() }
}

/** A text that can be longer than its place. A remote goes up to it, and scrolls it until it is at an end. */
@Composable
private fun LongText(text: String, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    fun turn(way: Int): Boolean {
        if (!(if (way > 0) scroll.canScrollForward else scroll.canScrollBackward)) return false
        scope.launch { scroll.animateScrollBy(way * scroll.viewportSize * PAGE_SHARE) }
        return true
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .onKeyEvent { event ->
                event.type == KeyEventType.KeyDown && when (event.key) {
                    Key.DirectionDown -> turn(1)
                    Key.DirectionUp -> turn(-1)
                    else -> false
                }
            }
            // Only if some of it is out of sight. Until it has been measured, that is anybody's guess.
            .focusable(enabled = scroll.maxValue in 1 until Int.MAX_VALUE)
            .verticalScroll(scroll),
    )
}

/** Below this height the description and two actions don't fit under a title. */
private const val LOW_DP = 400

/** How much of the height a long description gets at the most. */
private const val DESCRIPTION_SHARE = 0.4f

/** How far one press scrolls it: the last lines are still there, to find the place again. */
private const val PAGE_SHARE = 0.6f
