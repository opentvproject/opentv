/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/*
 * D-pad steps through a long lazy list that never lay out more than a screenful.
 *
 * When UP or DOWN finds nothing to move to among the items a LazyColumn has composed, Compose's
 * focus search asks the list to compose one more item, re-measures the whole list, searches again,
 * and repeats until it finds a target or runs out of items ("beyond-bounds layout"). Normally that
 * is one item. But if the search keeps missing, a single key press lays out every remaining item:
 * on a big provider's category rail that is hundreds of entries, each a fresh re-measure, and on a
 * slow TV box the key was not handled within five seconds and Android reported the app as not
 * responding (0.15.1, Chromecast with Google TV traces).
 *
 * Two levels of protection:
 *  - [ownedDpadSteps]: the list moves focus itself on UP/DOWN, straight to the neighbouring item's
 *    FocusRequester. Compose's focus search never runs inside the list, so nothing beyond bounds is
 *    ever laid out. Used for the category rail, a plain column of entries.
 *  - [boundedDpadSteps]: Compose still chooses the target (the guide needs that: DOWN from a
 *    programme lands on the programme below it), but only once the next row is already composed.
 *    When the focused row is off screen, or the next row is further away than one item, the list
 *    first scrolls the next row in and then moves focus.
 */

/** Pure stepping rules, kept apart from Compose so they can be unit-tested. */
internal object LazyListDpadPolicy {

    /** What a list does with one UP/DOWN press. */
    sealed interface Step {
        /** Let the press through untouched: Compose's own search, or a boundary handler further in. */
        data object PassThrough : Step

        /** Swallow the press: the list is closed at this end. */
        data object Stop : Step

        /** Move focus to [index], which is composed now. */
        data class Focus(val index: Int) : Step

        /** Scroll [index] into the viewport first, then move focus to it. */
        data class Reveal(val index: Int) : Step
    }

    /**
     * The next index from [from] in [step] direction (+1 down, -1 up) that can take focus, or null
     * when there is none before the end of the list. Non-focusable items (headers, spacers) are
     * skipped; at most [MAX_SKIP] of them, so a long run of them can never turn into a long walk.
     */
    fun nextFocusable(from: Int, step: Int, count: Int, canFocus: (Int) -> Boolean): Int? {
        var index = from + step
        var skipped = 0
        while (index in 0 until count) {
            if (canFocus(index)) return index
            if (++skipped > MAX_SKIP) return null
            index += step
        }
        return null
    }

    /**
     * For a list that moves focus itself ([ownedDpadSteps]). [isComposed] says whether an item is
     * laid out right now, so its requester is attached.
     */
    fun owned(from: Int, step: Int, count: Int, isComposed: (Int) -> Boolean, canFocus: (Int) -> Boolean): Step {
        if (from < 0) return Step.PassThrough
        val target = nextFocusable(from, step, count, canFocus) ?: return Step.Stop
        return if (isComposed(target)) Step.Focus(target) else Step.Reveal(target)
    }

    /**
     * For a list where Compose picks the target ([boundedDpadSteps]). [onScreen] is the range of
     * items inside the viewport. The press goes through when the focused item is on screen and the
     * next one is too, or directly beside it — the most Compose then lays out is that one item.
     * Anything else (focus scrolled away, a jump of more than one) is revealed first.
     */
    fun bounded(from: Int, step: Int, count: Int, onScreen: IntRange): Step {
        if (from < 0) return Step.PassThrough
        val target = from + step
        // Past either end the row's own boundary handler decides, as it always has.
        if (target !in 0 until count) return Step.PassThrough
        if (onScreen.isEmpty() || from !in onScreen) return Step.Reveal(target)
        return if (target in (onScreen.first - 1)..(onScreen.last + 1)) Step.PassThrough else Step.Reveal(target)
    }

    /** One viewport of selectable rows, clamped to the last reachable row at either edge. */
    fun page(from: Int, direction: Int, rows: Int, count: Int, canFocus: (Int) -> Boolean): Int {
        var target = from
        repeat(rows.coerceAtLeast(1)) {
            target = nextFocusable(target, direction, count, canFocus) ?: return target
        }
        return target
    }

    private const val MAX_SKIP = 8
}

/** Remembers which item of one lazy list holds focus, and a FocusRequester for each index. */
@Stable
internal class LazyListDpadFocus {
    /** Index of the item that has focus, or -1 when focus is elsewhere. Not state: read on key press. */
    var focusedIndex: Int = -1
        private set

    private val requesters = HashMap<Int, FocusRequester>()

    fun requester(index: Int): FocusRequester = requesters.getOrPut(index) { FocusRequester() }

    fun onItemFocus(index: Int, hasFocus: Boolean) {
        if (hasFocus) {
            focusedIndex = index
        } else if (focusedIndex == index) {
            focusedIndex = -1
        }
    }
}

/** Tags item [index] of a list using [ownedDpadSteps]: its requester, and focus tracking. */
@Composable
internal fun Modifier.ownedDpadItem(dpad: LazyListDpadFocus, index: Int): Modifier {
    // A keyed item can move without another focus event, e.g. when Sports appears above it.
    val focused = remember(dpad) { mutableStateOf(false) }
    SideEffect {
        if (focused.value) dpad.onItemFocus(index, true)
    }
    return focusRequester(dpad.requester(index)).onFocusChanged {
        focused.value = it.hasFocus
        dpad.onItemFocus(index, it.hasFocus)
    }
}

/** Tags item [index] of a list using [boundedDpadSteps]: focus tracking only. */
internal fun Modifier.trackDpadItem(dpad: LazyListDpadFocus, index: Int): Modifier =
    onFocusChanged { dpad.onItemFocus(index, it.hasFocus) }

/** Page keys must move focus too. Otherwise the next arrow scrolls back to the old selection. */
private fun pageKey(
    key: Key,
    state: LazyListState,
    dpad: LazyListDpadFocus,
    scope: CoroutineScope,
    canFocus: (Int) -> Boolean = { true },
): Boolean {
    val direction = when (key) {
        Key.PageDown -> 1
        Key.PageUp -> -1
        else -> return false
    }
    val info = state.layoutInfo
    val rows = info.visibleItemsInfo.count {
        it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset
    }
    val from = dpad.focusedIndex
    if (from !in 0 until info.totalItemsCount) return false
    val target = LazyListDpadPolicy.page(from, direction, rows, info.totalItemsCount, canFocus)
    if (target != from) scope.launch {
        if (target !in 0 until state.layoutInfo.totalItemsCount) return@launch
        state.scrollToItem(target)
        runCatching { dpad.requester(target).requestFocus() }
    }
    return true
}

/**
 * On the LazyColumn: UP/DOWN move focus to the neighbouring item that [canFocus], through each
 * item's [ownedDpadItem] requester. Page keys also move focus. Both ends are closed.
 */
internal fun Modifier.ownedDpadSteps(
    state: LazyListState,
    dpad: LazyListDpadFocus,
    scope: CoroutineScope,
    canFocus: (Int) -> Boolean = { true },
): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    if (pageKey(event.key, state, dpad, scope, canFocus)) return@onPreviewKeyEvent true
    val step = event.key.verticalStep() ?: return@onPreviewKeyEvent false
    val info = state.layoutInfo
    val composed = info.visibleItemsInfo.mapTo(HashSet()) { it.index }
    when (val plan = LazyListDpadPolicy.owned(dpad.focusedIndex, step, info.totalItemsCount, composed::contains, canFocus)) {
        LazyListDpadPolicy.Step.PassThrough -> false
        LazyListDpadPolicy.Step.Stop -> true
        is LazyListDpadPolicy.Step.Focus -> {
            // A composed item whose requester somehow is not attached yet: reveal it instead.
            if (runCatching { dpad.requester(plan.index).requestFocus() }.isFailure) {
                scope.launch {
                    state.reveal(plan.index)
                    runCatching { dpad.requester(plan.index).requestFocus() }
                }
            }
            true
        }
        is LazyListDpadPolicy.Step.Reveal -> {
            scope.launch {
                state.reveal(plan.index)
                runCatching { dpad.requester(plan.index).requestFocus() }
            }
            true
        }
    }
}

/**
 * On the LazyColumn: UP/DOWN go to Compose's own focus search only when the next item is composed
 * or right beside what is; otherwise the list scrolls it in first, then moves focus the same way.
 */
internal fun Modifier.boundedDpadSteps(
    state: LazyListState,
    dpad: LazyListDpadFocus,
    scope: CoroutineScope,
    focusManager: FocusManager,
    pageKeys: Boolean = false,
): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    if (pageKeys && pageKey(event.key, state, dpad, scope)) return@onPreviewKeyEvent true
    val step = event.key.verticalStep() ?: return@onPreviewKeyEvent false
    val info = state.layoutInfo
    when (val plan = LazyListDpadPolicy.bounded(dpad.focusedIndex, step, info.totalItemsCount, info.onScreenRange())) {
        is LazyListDpadPolicy.Step.Reveal -> {
            scope.launch {
                state.reveal(plan.index)
                focusManager.moveFocus(if (step > 0) FocusDirection.Down else FocusDirection.Up)
            }
            true
        }
        else -> false
    }
}

private fun Key.verticalStep(): Int? = when (this) {
    Key.DirectionDown -> 1
    Key.DirectionUp -> -1
    else -> null
}

/** Items actually inside the viewport — not ones kept composed off screen (a pinned, focused item). */
private fun LazyListLayoutInfo.onScreenItems() = visibleItemsInfo.filter {
    it.offset + it.size > viewportStartOffset && it.offset < viewportEndOffset
}

private fun LazyListLayoutInfo.onScreenRange(): IntRange {
    val items = onScreenItems()
    if (items.isEmpty()) return IntRange.EMPTY
    return items.minOf { it.index }..items.maxOf { it.index }
}

/**
 * Brings [index] into the viewport with the least movement that composes it: an item just past an
 * edge is scrolled in by a pixel, so the focus change that follows animates the rest exactly as a
 * normal d-pad step does. Anything further away is jumped to directly.
 */
private suspend fun LazyListState.reveal(index: Int) {
    val info = layoutInfo
    val items = info.onScreenItems()
    val first = items.minByOrNull { it.index }
    val last = items.maxByOrNull { it.index }
    when {
        first == null || last == null -> scrollToItem(index)
        index in first.index..last.index -> Unit
        index == last.index + 1 -> {
            val nextStart = last.offset + last.size + info.mainAxisItemSpacing
            scrollBy((nextStart - info.viewportEndOffset + 1).coerceAtLeast(1).toFloat())
        }
        index == first.index - 1 -> {
            val previousEnd = first.offset - info.mainAxisItemSpacing
            scrollBy(-(info.viewportStartOffset - previousEnd + 1).coerceAtLeast(1).toFloat())
        }
        else -> scrollToItem(index)
    }
}
