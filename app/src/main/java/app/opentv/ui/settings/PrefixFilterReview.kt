/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.data.repo.PrefixFilter
import kotlinx.coroutines.launch

/** Lines shown per group before the rest is folded away. */
internal const val REVIEW_PREVIEW = 25

/** One group of the review: the categories that switch off ([code] null), or one tag's channels. */
internal data class ReviewSection(val key: String, val code: String?, val lines: List<String>) {
    val total: Int get() = lines.size

    /** True when some lines are folded away while collapsed. */
    val foldable: Boolean get() = lines.size > REVIEW_PREVIEW

    fun shown(expanded: Boolean): List<String> = if (expanded || !foldable) lines else lines.take(REVIEW_PREVIEW)

    /** Lazy-list rows this section takes: its header, its lines, and a "N more" row while folded. */
    fun rowCount(expanded: Boolean): Int = 1 + shown(expanded).size + if (foldable && !expanded) 1 else 0
}

/** Categories first, then one section per tag, biggest first. */
internal fun reviewSections(plan: PrefixFilter.Plan): List<ReviewSection> = buildList {
    if (plan.categories.isNotEmpty()) {
        add(ReviewSection("categories", null, plan.categories.map { it.name }))
    }
    plan.countByCode.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .forEach { (code, _) -> add(ReviewSection("tag|$code", code, plan.byCode[code].orEmpty().map { it.name })) }
}

/** The lazy-list index each section starts at, given which are expanded. */
internal fun sectionStarts(sections: List<ReviewSection>, expanded: Set<String>): List<Int> {
    var next = 0
    return sections.map { s -> next.also { next += s.rowCount(s.key in expanded) } }
}

/** The section the list is currently showing at its top: the last one that starts at or before [firstVisible]. */
internal fun activeSectionIndex(starts: List<Int>, firstVisible: Int): Int =
    starts.indexOfLast { it <= firstVisible }.coerceAtLeast(0)

/** How much of the visible list one Up or Down press moves, leaving a little overlap for orientation. */
private const val PAGE_FRACTION = 0.7f

/**
 * The review: a group per tag, each folded to its first [REVIEW_PREVIEW] lines.
 *
 * The whole list is ONE focus stop, and the group header pins to the top while its lines scroll under it.
 * Per-group buttons could not be focus stops: a button scrolled out of sight is dropped from the list, and
 * focus goes with it. So Right and Left act on the group whose header is pinned, which is always visible.
 *
 *  - Up / Down: scroll a page (held keys repeat). Up at the very top walks out to the buttons.
 *  - Right: show every line of the pinned group.
 *  - Left: fold the pinned group back; if it is already folded, jump to the buttons.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.ReviewList(plan: PrefixFilter.Plan, buttonsFocus: FocusRequester) {
    val sections = remember(plan) { reviewSections(plan) }
    var expanded by remember(plan) { mutableStateOf(emptySet<String>()) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var listFocused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)

    val starts = remember(sections, expanded) { sectionStarts(sections, expanded) }
    val active by remember(starts) {
        derivedStateOf { activeSectionIndex(starts, listState.firstVisibleItemIndex) }
    }

    val background = MaterialTheme.colorScheme.background
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .widthIn(max = 760.dp)
            .onFocusChanged { listFocused = it.isFocused }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val page = listState.layoutInfo.viewportSize.height * PAGE_FRACTION
                val section = sections.getOrNull(active)
                when (event.key) {
                    Key.DirectionDown -> {
                        scope.launch { listState.animateScrollBy(page) }
                        true
                    }
                    Key.DirectionUp -> if (listState.canScrollBackward) {
                        scope.launch { listState.animateScrollBy(-page) }
                        true
                    } else {
                        false // at the top: let focus move up to the buttons
                    }
                    Key.DirectionRight -> {
                        if (section != null && section.foldable && section.key !in expanded) {
                            expanded = expanded + section.key
                        }
                        true
                    }
                    Key.DirectionLeft -> {
                        if (section != null && section.key in expanded) {
                            val start = starts[active]
                            expanded = expanded - section.key
                            // The lines the viewport was sitting in are gone: bring the group's top back.
                            scope.launch { listState.scrollToItem(start) }
                        } else {
                            runCatching { buttonsFocus.requestFocus() }
                        }
                        true
                    }
                    else -> false
                }
            }
            // Same chain focused or not: the border is always present and only changes colour.
            .clip(shape)
            .border(2.dp, if (listFocused) MaterialTheme.colorScheme.primary else Color.Transparent, shape)
            .focusable(),
        // No gap between rows: a gap under the pinned header shows a sliver of the line scrolling beneath it.
        // The lines carry their own padding instead.
    ) {
        sections.forEachIndexed { index, section ->
            val isExpanded = section.key in expanded
            // Touch: tapping a header or "N more" does what Right and Left do on a remote. A tap gesture,
            // not clickable(): clickable would make each row a focus stop, which this list avoids (above).
            val toggle = {
                if (section.foldable) {
                    if (isExpanded) {
                        val start = starts[index]
                        expanded = expanded - section.key
                        scope.launch { listState.scrollToItem(start) }
                    } else {
                        expanded = expanded + section.key
                    }
                }
            }
            stickyHeader(key = "h|${section.key}") {
                ReviewHeader(
                    section = section,
                    expanded = isExpanded,
                    current = index == active,
                    modifier = Modifier
                        .background(background)
                        .pointerInput(section.key, isExpanded, starts) { detectTapGestures { toggle() } },
                )
            }
            items(section.shown(isExpanded), key = null) { line -> ReviewLine(line) }
            if (section.foldable && !isExpanded) {
                item(key = "m|${section.key}") {
                    ReviewMore(
                        section.total - REVIEW_PREVIEW,
                        Modifier.pointerInput(section.key) { detectTapGestures { toggle() } },
                    )
                }
            }
        }
    }
    Text(
        stringResource(R.string.prefix_review_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
private fun ReviewHeader(section: ReviewSection, expanded: Boolean, current: Boolean, modifier: Modifier = Modifier) {
    val title = if (section.code == null) {
        stringResource(R.string.prefix_categories_header, section.total)
    } else {
        stringResource(
            R.string.prefix_group_header,
            section.code,
            pluralStringResource(R.plurals.prefix_n_channels, section.total, section.total),
        )
    }
    val hint = when {
        !section.foldable -> null
        expanded -> stringResource(R.string.prefix_review_fewer_hint)
        else -> stringResource(R.string.prefix_review_more_hint)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        // Only the group Left and Right would act on says what they would do.
        if (hint != null && current) {
            Text(
                hint,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}

/** A read-only line of the review. Not focusable: the list around it is the single focus stop. */
@Composable
private fun ReviewLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp),
    )
}

@Composable
private fun ReviewMore(hidden: Int, modifier: Modifier = Modifier) {
    Text(
        pluralStringResource(R.plurals.prefix_n_more, hidden, hidden),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp),
    )
}
