/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.data.model.ChannelNumber
import app.opentv.player.PlaybackQueue

/**
 * Pure rules for changing channel by number and by "last channel", kept out of the player so
 * they can be tested.
 */
internal object ZapPolicy {

    /** Longest number a viewer can type; no line-up runs past four digits. */
    const val MAX_DIGITS = 4

    /**
     * The queue position a typed number means.
     *
     * A provider that numbers its channels is taken at its word. A list with no numbers at all
     * — most M3U playlists without `tvg-chno` — is numbered by position, the way a TV numbers a
     * line-up it tuned itself, so number entry still works there. A numbered list where the typed
     * number is missing finds nothing rather than guessing a position.
     *
     * There is no key for the point in 5.1, so there 5 means the first of the fives, and 51 the
     * 5.1 itself unless there is a channel 51 as well.
     */
    fun indexForNumber(numbers: List<ChannelNumber?>, typed: Int): Int? {
        if (typed <= 0) return null
        fun first(meant: (ChannelNumber) -> Boolean) = numbers.indexOfFirst { it != null && meant(it) }.takeIf { it >= 0 }
        return first { it == ChannelNumber(typed) }
            ?: first { it.major == typed }
            ?: first { it.minor != null && "${it.major}${it.minor}" == "$typed" }
            ?: (typed - 1).takeIf { typed <= numbers.size && countsPlaces(numbers) { it } }
    }

    /** Whether a list is numbered by position: none of its channels has a number of its own. */
    inline fun <T> countsPlaces(list: List<T>, number: (T) -> Any?): Boolean = list.all { number(it) == null }

    /**
     * What stands in front of the channel at [index] of a list, and what [indexForNumber] finds when it is
     * typed: its [own] number, or its place where the list [countsPlaces].
     */
    fun label(own: ChannelNumber?, index: Int, countsPlaces: Boolean): String? =
        own?.toString() ?: "${index + 1}".takeIf { countsPlaces }

    fun indexInQueue(queue: List<PlaybackQueue.Item>, typed: Int): Int? =
        indexForNumber(queue.map { it.number }, typed)

    /**
     * The channel "last channel" goes back to: the one watched before this one, when there is one
     * and it is not the channel already on. Pressing it again comes straight back, because
     * switching makes the channel just left the new "last".
     */
    fun lastChannelTarget(previousId: Long?, currentId: Long?): Long? =
        previousId?.takeIf { it != currentId }

    /** The keys that mean "last channel": the remote's own key, and Fire TV/old remotes' Recall. */
    fun isLastChannelKey(key: Key): Boolean = key == Key.LastChannel
}

/**
 * An on-screen number pad for touch screens and remotes without digit keys. Typing works exactly
 * as the remote's digits do — the number shows top-right and the channel changes when the typing
 * stops — and OK goes there at once.
 */
@Composable
internal fun ZapNumberPad(
    typed: String,
    onDigit: (Char) -> Unit,
    onDelete: () -> Unit,
    onGo: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(alpha = 0.85f))
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            typed.ifEmpty { stringResource(R.string.zap_pad_hint) },
            color = Color.White,
            style = MaterialTheme.typography.headlineSmall,
        )
        Spacer(Modifier.height(10.dp))
        val rows = listOf("123", "456", "789")
        for (row in rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in row) {
                    PadKey(c.toString(), Modifier.then(if (c == '1') Modifier.focusRequester(first) else Modifier)) { onDigit(c) }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PadKey("⌫") { onDelete() }
            PadKey("0") { onDigit('0') }
            PadKey(stringResource(R.string.zap_pad_go), accent = true) { onGo() }
        }
        Spacer(Modifier.height(8.dp))
        PadKey(stringResource(R.string.common_cancel), wide = true) { onClose() }
    }
}

@Composable
internal fun PadKey(
    label: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    wide: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .size(width = if (wide) 172.dp else 52.dp, height = 52.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    focused -> MaterialTheme.colorScheme.primary
                    accent -> MaterialTheme.colorScheme.primaryContainer
                    else -> Color.White.copy(alpha = 0.12f)
                },
            )
            .then(if (focused) Modifier.border(2.dp, Color.White, RoundedCornerShape(10.dp)) else Modifier)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White,
            style = MaterialTheme.typography.titleLarge,
        )
    }
}
