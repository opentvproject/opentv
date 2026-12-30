/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.withStarted
import kotlinx.coroutines.delay

/** Which of the page's [card]s led away from it. */
private class LeftFrom(val card: MutableState<Int?>) {
    /** True once a card has been opened since the page came up. */
    var again = false
}

private val LocalLeftFrom = compositionLocalOf<LeftFrom?> { null }

/**
 * A page that a remote's highlight comes back to. Going back to a page builds it anew, and the
 * highlight would start again in the menu, a long way from the film that was looked at. Whatever was
 * opened by way of [rememberWayBack] has it again instead.
 */
@Composable
fun ComesBack(patienceMillis: Long = 1_500, content: @Composable () -> Unit) {
    val card = rememberSaveable { mutableStateOf<Int?>(null) }
    val left = remember(card) { LeftFrom(card) }
    LaunchedEffect(left) {
        // What isn't there again by now has gone, and later on nobody wants the highlight taken from them.
        delay(patienceMillis)
        // A card opened in the meantime is the one to come back to, and the page is on its way out.
        if (!left.again) card.value = null
    }
    CompositionLocalProvider(LocalLeftFrom provides left, content = content)
}

class WayBack internal constructor(
    /** For the card: it takes the highlight by this. */
    val focus: FocusRequester,
    /** To be called as the card opens something. */
    val leave: () -> Unit,
)

/** See [ComesBack]. Works in the items of lazy lists too, as long as they can be told apart by their keys. */
@Composable
fun rememberWayBack(): WayBack {
    val left = LocalLeftFrom.current
    // Stands for this place on the page, the same each time the page is built. Saved state goes by it too.
    val here = currentCompositeKeyHash
    val focus = remember { FocusRequester() }
    val page = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        if (left == null || left.card.value != here) return@LaunchedEffect
        left.card.value = null
        // It has to be laid out first.
        withFrameNanos { }
        page.withStarted { runCatching { focus.requestFocus() } }
    }
    return remember(left, here) {
        WayBack(focus) {
            left?.again = true
            left?.card?.value = here
        }
    }
}

/**
 * Puts a remote's highlight where the page wants it, by [take], a moment after the page has come up and again
 * whenever one of [keys] changes. A page on its way out leaves it alone: with Back pressed twice in a row, what
 * the page in between was waiting for comes when the one below is back already, and has the highlight.
 */
@Composable
fun TakesHighlight(vararg keys: Any?, take: () -> Unit) {
    val page = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(*keys) {
        delay(60)
        page.withStarted { runCatching(take) }
    }
}
