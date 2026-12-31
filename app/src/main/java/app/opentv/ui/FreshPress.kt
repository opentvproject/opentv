/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/**
 * For what can open while OK is still held down: a button takes the release alone for a click, although the press was
 * meant for the page before. Holding OK can lead to another channel, for example, and that one may ask for the PIN.
 * So OK does nothing in here until it is pressed anew.
 */
@Composable
internal fun Modifier.onlyFreshPresses(): Modifier {
    val seen = remember { BooleanArray(1) }
    return onPreviewKeyEvent { event ->
        if (event.key != Key.DirectionCenter && event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) seen[0] = true
        !seen[0]
    }
}
