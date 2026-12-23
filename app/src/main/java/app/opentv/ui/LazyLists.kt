/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first

/**
 * The state of a list that fills in bit by bit, or whose first item changes.
 *
 * A list keeps what it shows where it is when something is put in front of it, and the newcomer ends
 * up out of sight beyond the edge: "Continue watching" above a page that seemed to be at its top. A
 * list with this state that stands at its start stays there. To be called where the content of the
 * list is read, so that it runs again when that changes.
 */
@Composable
fun rememberListStateAtStart(): LazyListState {
    val state = rememberLazyListState()
    SideEffect {
        if (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) state.requestScrollToItem(0)
    }
    return state
}

/** Brings the item at [index] of a strip of chips into view, if there is one: which is chosen has to be seen. */
@Composable
fun KeepInView(state: LazyListState, index: Int) {
    if (index < 0) return
    LaunchedEffect(state, index) {
        val strip = snapshotFlow { state.layoutInfo }.first { it.totalItemsCount > index && it.visibleItemsInfo.isNotEmpty() }
        val item = strip.visibleItemsInfo.firstOrNull { it.index == index } ?: return@LaunchedEffect state.scrollToItem(index)
        val before = item.offset
        val after = item.offset + item.size - (strip.viewportEndOffset - strip.afterContentPadding)
        when {
            before < 0 -> state.animateScrollBy(before.toFloat())
            after > 0 -> state.animateScrollBy(after.toFloat())
        }
    }
}
