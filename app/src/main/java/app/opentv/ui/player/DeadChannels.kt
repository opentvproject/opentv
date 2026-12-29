/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.net.ConnectivityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.shownName
import app.opentv.player.PlaybackErrors.Reach
import app.opentv.player.PlayerController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where to go from a channel that doesn't start, for viewers who don't want to be left with it: to another
 * copy of it if there is one, and else along the list, the way they were going, until something plays.
 */
@Stable
internal class DeadChannels {
    sealed interface Move {
        data class Copy(val channel: Channel) : Move
        data class Step(val by: Int) : Move
    }

    /** What the viewer is told: [name] has been skipped, or another copy of it is on. */
    data class Notice(val name: String, val copy: Boolean)

    var notice by mutableStateOf<Notice?>(null)

    /** On the way to another channel: what is wrong with this one needn't be read any more. */
    var goesOn by mutableStateOf(false)

    /** The channel that is on has yet to start, and what happens if it doesn't is decided here alone. */
    var minds by mutableStateOf(false)

    /** The next channel is one that this has picked. */
    private var isOurs = false
    private var way = 1
    private var opened: Long? = null
    private val tried = mutableSetOf<Long>()
    private var copies = 0
    private var skipped = 0
    private var turnedAway = 0

    /** [by] so many places along the list. */
    fun walks(by: Int) {
        way = if (by < 0) -1 else 1
    }

    fun opens(channel: Long) {
        if (channel == opened) return
        opened = channel
        // One that the viewer has picked deserves a fresh start.
        if (!isOurs) {
            tried.clear()
            copies = 0
            skipped = 0
            turnedAway = 0
        }
        isOurs = false
        goesOn = false
    }

    fun plays() {
        way = 1
        minds = false
    }

    /**
     * What to do about [channel], which hasn't started. Null to stay with it, and with what the player says
     * about it: once around the list, or once it is clear that the next one won't do any better.
     */
    fun next(channel: Channel, others: List<Channel>, reach: Reach): Move? {
        if (!tried.add(channel.id) || reach == Reach.ALL) return null
        if (reach == Reach.PERHAPS_ALL && ++turnedAway >= MOST_TURNED_AWAY) return null
        val copy = others.firstOrNull { it.id !in tried }?.takeIf { copies < MOST_COPIES }
        if (copy != null) {
            copies++
        } else {
            copies = 0
            if (++skipped > MOST_SKIPPED) return null
        }
        isOurs = true
        return if (copy != null) Move.Copy(copy) else Move.Step(way)
    }

    companion object {
        const val MOST_COPIES = 2
        const val MOST_SKIPPED = 10
        const val MOST_TURNED_AWAY = 3

        /** Longer than it takes a channel to start that is worth waiting for. */
        const val START_MILLIS = 20_000L
        const val GOING_MILLIS = 2_000L
        const val NOTICE_MILLIS = 5_000L
    }
}

/**
 * Watches whether each [channel] starts, and has the viewer [go] on from one that doesn't.
 *
 * @param active it is meant to start here: not locked, nor paused, nor on a television instead.
 */
@Composable
internal fun SkipsDeadChannels(
    dead: DeadChannels,
    graph: ServiceLocator.Graph,
    controller: PlayerController,
    channel: Long?,
    active: Boolean,
    go: (DeadChannels.Move) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val isOn by graph.settings.skipsDeadChannels.collectAsState()
    val latest by rememberUpdatedState(go)
    LaunchedEffect(channel, active, isOn) {
        dead.minds = active && isOn && channel != null && !controller.hasPlayed(channel)
        if (channel == null) return@LaunchedEffect
        dead.opens(channel)
        if (!active || !isOn) return@LaunchedEffect
        // The guide's preview may have failed with it, an hour ago.
        val old = controller.state.value
        var played = false
        // Nobody wants to find themselves ten channels further on when they come back to the app.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (played) return@repeatOnLifecycle
            fun failure() = (controller.state.value as? PlayerController.State.Error)?.takeIf { it.channelId == channel }
            withTimeoutOrNull(DeadChannels.START_MILLIS) {
                controller.state.first { controller.hasPlayed(channel) || it !== old && failure() != null }
            }
            played = controller.hasPlayed(channel)
            if (played) {
                dead.plays()
                return@repeatOnLifecycle
            }
            val failure = failure()
            val isTrying = failure != null || controller.state.value is PlayerController.State.Buffering
            // Without a network no channel starts at all.
            val isOnline = context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
            if (!isTrying || !isOnline) return@repeatOnLifecycle
            val skipped = graph.catalogRepository.channel(channel) ?: return@repeatOnLifecycle
            val asInPlaylist = graph.settings.playlistMode.value == AppSettings.PlaylistMode.ORIGINAL
            // There the copies are channels of their own, further down the list.
            val others = if (asInPlaylist) emptyList() else graph.diagnostics.alternatives(skipped).map { it.channel }
                .filter { !graph.settings.needsPin(it) && graph.catalogRepository.mayList(it.id) }
            val move = dead.next(skipped, others, failure?.reach ?: Reach.CHANNEL) ?: return@repeatOnLifecycle
            dead.notice = DeadChannels.Notice(skipped.shownName(asInPlaylist), copy = move is DeadChannels.Move.Copy)
            dead.goesOn = true
            try {
                latest(move)
                // By then the next one is being opened, unless there is none.
                delay(DeadChannels.GOING_MILLIS)
            } finally {
                dead.goesOn = false
            }
        }
    }
    LaunchedEffect(dead.notice) {
        if (dead.notice == null) return@LaunchedEffect
        delay(DeadChannels.NOTICE_MILLIS)
        dead.notice = null
    }
}

@Composable
internal fun SkippedCard(notice: DeadChannels.Notice, modifier: Modifier = Modifier) = NoticeCard(
    title = if (notice.copy) stringResource(R.string.player_skipped_copy_title) else stringResource(R.string.player_skipped_title, notice.name),
    body = stringResource(if (notice.copy) R.string.player_skipped_copy_body else R.string.player_skipped_body),
    hint = null,
    modifier = modifier,
)
