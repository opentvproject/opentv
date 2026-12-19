/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.FocusRequester

/**
 * The way into the guide from outside it, for explicit focus routes:
 * `focusProperties { right = entry.target() }` on the category rail and the side rail, and
 * `down = entry.target()` on the preview pane's buttons. [target] picks the row by
 * [GuideEntryPolicy] each time it is asked, so it follows the highlight and the scroll.
 *
 * Each guide row's channel cell carries [requester] for its index while it is composed. Only rows
 * already on screen are ever chosen, so following a route never asks the lazy list to lay out
 * anything (see LazyListDpad.kt for why that matters on a big provider).
 */
@Stable
class GuideEntryFocus {
    private val requesters = HashMap<Int, FocusRequester>()

    // How many composed rows hold each index's requester. A count, not a flag: when rows shift,
    // one row can pick an index up before the row that had it lets it go.
    private val holders = HashMap<Int, Int>()
    private var pick: (() -> Int?)? = null

    /** The row focus should enter at, or [FocusRequester.Default] (Compose decides) when none is showing. */
    fun target(): FocusRequester {
        val index = pick?.invoke() ?: return FocusRequester.Default
        return requesters[index] ?: FocusRequester.Default
    }

    internal fun requester(index: Int): FocusRequester = requesters.getOrPut(index) { FocusRequester() }

    internal fun isHeld(index: Int): Boolean = (holders[index] ?: 0) > 0

    internal fun hold(index: Int) {
        holders[index] = (holders[index] ?: 0) + 1
    }

    internal fun release(index: Int) {
        val left = (holders[index] ?: 0) - 1
        if (left > 0) holders[index] = left else holders.remove(index)
    }

    internal fun connect(picker: () -> Int?) {
        pick = picker
    }

    internal fun disconnect(picker: () -> Int?) {
        if (pick === picker) pick = null
    }
}

/** Points [entry] at this list: its on-screen rows, and the highlighted one ([selectedKey]). */
@Composable
internal fun ConnectGuideEntry(entry: GuideEntryFocus, listState: LazyListState, selectedKey: Any?) {
    val currentKey by rememberUpdatedState(selectedKey)
    DisposableEffect(entry, listState) {
        val picker: () -> Int? = {
            GuideEntryPolicy.target(listState.layoutInfo.entryRows(), currentKey, entry::isHeld)
        }
        entry.connect(picker)
        onDispose { entry.disconnect(picker) }
    }
}

/** Marks row [index] as composed, so its requester is attached and [GuideEntryFocus.target] may use it. */
@Composable
internal fun HoldGuideEntryRow(entry: GuideEntryFocus, index: Int) {
    DisposableEffect(entry, index) {
        entry.hold(index)
        onDispose { entry.release(index) }
    }
}

/** Rows inside the viewport; not ones kept composed off screen. */
private fun LazyListLayoutInfo.entryRows(): List<GuideEntryPolicy.Row> =
    visibleItemsInfo
        .filter { it.offset + it.size > viewportStartOffset && it.offset < viewportEndOffset }
        .map { GuideEntryPolicy.Row(it.index, it.key, topVisible = it.offset >= viewportStartOffset) }
