/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.media3.common.Tracks
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.SkipKind
import app.opentv.data.remote.server.ServerSkip
import app.opentv.player.skip.SkipChapters
import app.opentv.player.skip.SkipPlan
import app.opentv.player.skip.SkipSegment
import app.opentv.ui.formatDuration
import app.opentv.ui.player.ActionRow
import app.opentv.ui.player.SheetNote
import app.opentv.ui.player.SideSheet
import kotlinx.coroutines.launch

/**
 * What the Skip button is doing: which stretch it would jump over, whether it is on screen, and
 * where to go back to after a jump nobody pressed for.
 */
@Stable
internal class SkipControl(private val seekTo: (Long) -> Unit) {

    var plan: SkipPlan = SkipPlan.EMPTY

    /** What pressing the button would jump over. */
    var segment by mutableStateOf<SkipSegment?>(null)
        private set

    /** The button has only just appeared, so it shows without the rest of the controls. */
    var fresh by mutableStateOf(false)
        private set

    /** Where to return to, for a few seconds after skipping without being asked. */
    var undoTo by mutableStateOf<Long?>(null)
        private set

    private var shownSince = 0L
    private var undoUntil = 0L
    private val skippedUnasked = HashSet<SkipSegment>()

    /** Called a couple of times a second while a film or episode is on. */
    fun update(positionMillis: Long, nowMillis: Long, mode: AppSettings.SkipMode, playing: Boolean) {
        if (undoTo != null && nowMillis >= undoUntil) undoTo = null
        val next = if (mode == AppSettings.SkipMode.OFF) null else plan.offerAt(positionMillis)
        if (next != segment) {
            segment = next
            shownSince = nowMillis
        }
        fresh = next != null && nowMillis - shownSince < SHOWN_MILLIS
        if (mode == AppSettings.SkipMode.AUTOMATIC && playing) {
            // Once each: going back to an intro on purpose has to be able to show it.
            plan.startingAt(positionMillis)?.takeIf { skippedUnasked.add(it) }?.let {
                undoTo = it.startMillis
                undoUntil = nowMillis + UNDO_MILLIS
                segment = null
                fresh = false
                seekTo(it.endMillis)
            }
        }
    }

    /** OK or a tap on the button. False when there was nothing to press. */
    fun press(): Boolean {
        undoTo?.let {
            undoTo = null
            seekTo(it)
            return true
        }
        val skip = segment ?: return false
        segment = null
        fresh = false
        seekTo(skip.endMillis)
        return true
    }

    /** Whether the button is on screen; [withControls] keeps it there while the bar is up. */
    fun showing(withControls: Boolean): Boolean = undoTo != null || (segment != null && (fresh || withControls))

    /** Starts afresh for the next thing played. */
    fun reset() {
        plan = SkipPlan.EMPTY
        segment = null
        fresh = false
        undoTo = null
        skippedUnasked.clear()
    }

    companion object {
        /** Long enough to reach for the remote; after this it would only be in the way. */
        const val SHOWN_MILLIS = 10_000L
        const val UNDO_MILLIS = 7_000L
    }
}

/**
 * The stretches that can be skipped in what is playing, filled in as each source answers. The online
 * database is asked last, and only when nothing else says where the intro is.
 *
 * @param server what the title's own media server says, if it comes from one.
 * @param revision bumped when the viewer marks times by hand, to read them again.
 */
@Composable
internal fun rememberSkipPlan(
    mediaKey: String,
    tracks: Tracks,
    durationMs: Long,
    server: List<ServerSkip>,
    revision: Int,
): SkipPlan {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val lookup by graph.settings.skipLookup.collectAsState()
    var marked by remember(mediaKey) { mutableStateOf<List<SkipSegment>?>(null) }
    var online by remember(mediaKey) { mutableStateOf(emptyList<SkipSegment>()) }
    val chapters = remember(tracks, durationMs) { SkipChapters.segments(SkipChapters.from(tracks), durationMs) }
    val served = remember(server) { server.map { SkipSegment(it.kind, it.startMillis, it.endMillis) } }

    LaunchedEffect(mediaKey, revision) { marked = graph.skipRepository.marked(mediaKey) }

    // The length is known once the file has been opened, and by then so are its chapters.
    val ready = durationMs > 0 && marked != null
    LaunchedEffect(mediaKey, ready, lookup, server) {
        val known = marked.orEmpty() + chapters + served
        online = if (ready && lookup && known.none { it.kind == SkipKind.INTRO }) {
            graph.skipRepository.online(mediaKey)
        } else {
            emptyList()
        }
    }
    return remember(marked, chapters, served, online, durationMs) {
        SkipPlan.of(durationMs, marked.orEmpty(), chapters, served, online)
    }
}

/** "Skip intro", or the way back after it was skipped without asking. */
@Composable
internal fun SkipButton(
    control: SkipControl,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onPressed: () -> Unit = {},
) {
    val undo = control.undoTo != null
    val label = stringResource(
        when {
            undo -> R.string.skip_undo
            control.segment?.kind == SkipKind.RECAP -> R.string.skip_recap
            else -> R.string.skip_intro
        },
    )
    PromptButton(
        label = label,
        icon = if (undo) Icons.Filled.SkipPrevious else Icons.Filled.SkipNext,
        modifier = modifier,
        selected = selected,
    ) {
        control.press()
        onPressed()
    }
}

/**
 * A button offered over the picture at the right moment: skip the intro, play the next episode.
 *
 * @param selected drawn as if it had the focus, for when a remote's OK presses it without that.
 */
@Composable
internal fun PromptButton(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val lit = focused || selected
    val content = if (lit) MaterialTheme.colorScheme.onPrimary else Color.White
    Row(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(SHAPE)
            .background(if (lit) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.75f))
            .border(2.dp, if (lit) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.6f), SHAPE)
            .clickable(role = Role.Button, onClick = onClick)
            // After the clickable, as in VodChip: the other way round hides it from the OK button.
            .focusable()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = content)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, color = content, maxLines = 1)
    }
}

/**
 * Marks a season's intro and end credits by hand: play to the point, press the row. For the many
 * providers whose files say nothing about where the intro is.
 *
 * @param introStart the start marked so far, kept by the caller while the viewer plays on to the end.
 */
@Composable
internal fun SkipTimesSheet(
    mediaKey: String,
    position: () -> Long,
    duration: () -> Long,
    introStart: Long?,
    onIntroStart: (Long?) -> Unit,
    onChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val repository = remember { ServiceLocator.get(context).skipRepository }
    val scope = rememberCoroutineScope()
    var marked by remember(mediaKey) { mutableStateOf(emptyList<SkipSegment>()) }
    LaunchedEffect(mediaKey) { marked = repository.marked(mediaKey) }
    val intro = marked.firstOrNull { it.kind == SkipKind.INTRO }
    val credits = marked.firstOrNull { it.kind == SkipKind.CREDITS }
    val savedMessage = stringResource(R.string.skip_times_saved)
    val orderMessage = stringResource(R.string.skip_times_order)

    fun save(kind: SkipKind, start: Long, end: Long) {
        scope.launch {
            if (!repository.mark(mediaKey, kind, start, end)) return@launch
            marked = repository.marked(mediaKey)
            onChanged()
            Toast.makeText(context, savedMessage, Toast.LENGTH_SHORT).show()
        }
    }

    SideSheet(stringResource(R.string.skip_times_title), modifier) { first ->
        SheetNote(stringResource(R.string.skip_times_note))
        ActionRow(
            label = stringResource(R.string.skip_times_start),
            value = (introStart ?: intro?.startMillis)?.let(::formatDuration).orEmpty(),
            modifier = Modifier.focusRequester(first),
        ) { onIntroStart(position()) }
        ActionRow(
            label = stringResource(R.string.skip_times_end),
            value = intro?.takeIf { introStart == null }?.let { formatDuration(it.endMillis) }.orEmpty(),
        ) {
            // With no start marked, an intro that opens the episode is the likeliest thing meant.
            val start = introStart ?: intro?.startMillis ?: 0L
            val end = position()
            if (end - start in SkipPlan.MIN_LENGTH_MILLIS..MAX_MARKED_INTRO_MILLIS) {
                onIntroStart(null)
                save(SkipKind.INTRO, start, end)
            } else {
                Toast.makeText(context, orderMessage, Toast.LENGTH_LONG).show()
            }
        }
        ActionRow(
            label = stringResource(R.string.skip_times_credits),
            value = credits?.let { formatDuration((duration() + it.startMillis).coerceAtLeast(0)) }.orEmpty(),
        ) {
            val left = duration() - position()
            if (duration() > 0 && left > 0) save(SkipKind.CREDITS, -left, 0)
        }
        if (marked.isNotEmpty() || introStart != null) {
            ActionRow(label = stringResource(R.string.skip_times_forget), value = "") {
                onIntroStart(null)
                scope.launch {
                    repository.forgetMarked(mediaKey)
                    marked = emptyList()
                    onChanged()
                }
            }
        }
    }
}

private val SHAPE = RoundedCornerShape(12.dp)
private const val MAX_MARKED_INTRO_MILLIS = 10 * 60_000L
