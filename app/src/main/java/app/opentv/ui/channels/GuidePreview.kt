/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import app.opentv.data.model.Channel
import app.opentv.ui.player.AntennaVideo
import app.opentv.core.ServiceLocator
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import app.opentv.R
import app.opentv.core.GuideFit
import app.opentv.data.model.shownName
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.opentv.ui.ChannelsViewModel
import coil3.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The detail pane at the top of the guide.
 *
 * As focus moves down the channel list, [row] follows it and the pane shows that channel's
 * logo alongside what's on now, how far through it is, what's next, and a synopsis when the
 * guide carries one. With focus on a later programme block, the pane describes that programme
 * instead ([focusedProgramme]) — the "info on the EPG" people ask for before they'll judge a guide.
 * Pressing it plays the channel full-screen.
 *
 * ## Inline video
 * When [previewPlayer] is non-null the highlighted channel plays, muted, inside the card. The
 * earlier version of this that locked up cheap boxes ran a *second* decoder behind the
 * full-screen one; here there is only ever this single, muted, debounced player — and the
 * caller ([HomeScreen]) stops it before handing off to full-screen and whenever the screen is
 * backgrounded, so the device never has two decoders alive at once. Low-end boxes can turn the
 * whole thing off in settings, in which case [previewPlayer] is null and this falls back to the
 * logo. The logo stays behind the video as the shutter, so a buffering or failed stream still
 * shows something rather than a black hole.
 */
@OptIn(UnstableApi::class)
@Composable
fun GuidePreview(
    row: ChannelsViewModel.Row?,
    nowMillis: Long,
    onWatch: () -> Unit,
    onRefresh: () -> Unit,
    onAddSource: () -> Unit,
    previewPlayer: ExoPlayer?,
    antennaPreview: Channel? = null,
    isRecording: Boolean = false,
    // Off in Settings → Recordings: the record dot goes, unless there is a recording to stop.
    recordingEnabled: Boolean = true,
    onRecord: () -> Unit = {},
    dayLabel: String = "",
    canGoPrevDay: Boolean = false,
    onPrevDay: () -> Unit = {},
    onNextDay: () -> Unit = {},
    /** The programme block the d-pad is on, if any: the pane then describes it (issue #105). */
    focusedProgramme: GuideInfoPolicy.FocusedProgramme? = null,
    /**
     * Added to every focusable control in the pane (the Watch card and the top-bar buttons). The
     * guide passes an explicit d-pad route here, so DOWN goes into the channel rows.
     */
    controlModifier: Modifier = Modifier,
    /** Attached to the top-bar row: requesting it focuses its first enabled button. */
    topBarFocusRequester: FocusRequester? = null,
    /**
     * "Compact guide": the pane leaves out what the guide below it shows already, the channel's name
     * and the next programme, and the description gets their room.
     */
    compactGuide: Boolean = false,
    modifier: Modifier = Modifier,
) {
    // Too narrow for the video card beside the details (a tablet held upright, split screen): the
    // card is left out and the details get the width, as on a phone. Tapping a channel still plays it.
    BoxWithConstraints(modifier.fillMaxWidth()) {
    val narrow = maxWidth < GuideFit.PREVIEW_PANE_NARROW_DP.dp
    val heights = GuideFit.heights(compactGuide)
    Row(
        Modifier
            .fillMaxWidth()
            .height(heights.paneDp.dp)
            .padding(horizontal = 16.dp, vertical = heights.panePaddingDp.dp),
    ) {
        if (!narrow) {
        // ---- Logo / "watch" card ----------------------------------------------------------
        Box(
            Modifier
                .fillMaxHeight()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black)
                .then(controlModifier)
                .clickable(onClick = onWatch),
            contentAlignment = Alignment.Center,
        ) {
            // Logo sits behind everything as the fallback / shutter.
            if (row != null) {
                AsyncImage(
                    model = row.primary.logoUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(0.6f),
                )
            }

            // Live video on top of the logo when preview playback is on. The transparent
            // shutter means the logo behind shows through until the first frame arrives.
            if (antennaPreview != null) {
                val audible by ServiceLocator.get(LocalContext.current).settings.guidePreviewSound.collectAsState()
                AntennaVideo(antennaPreview, audible)
            } else if (previewPlayer != null && row != null) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            player = previewPlayer
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                        }
                    },
                    // Only when the player actually changes. This block runs on every
                    // recomposition of the preview — which is every time the highlight moves
                    // down a channel — and handing PlayerView the same player again makes it
                    // re-attach: the surface is torn down and the decoder restarts, which is
                    // a visible stall on a cheap box and the reason the guide felt slow.
                    update = { view -> if (view.player !== previewPlayer) view.player = previewPlayer },
                )
            }

            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.guide_watch_label), color = Color.White, style = MaterialTheme.typography.labelMedium)
            }
        }

        Spacer(Modifier.width(18.dp))
        }

        // ---- Now / next detail ------------------------------------------------------------
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(if (topBarFocusRequester != null) Modifier.focusRequester(topBarFocusRequester) else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // ---- Day navigation (Sky Q-style): ‹ Today › ----------------------------
                // Only shown once the caller wires a label in; keeps older callers unchanged.
                if (dayLabel.isNotEmpty()) {
                    IconButton(onClick = onPrevDay, enabled = canGoPrevDay, modifier = controlModifier) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = stringResource(R.string.guide_prev_day),
                            tint = if (canGoPrevDay) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                        )
                    }
                    Text(
                        dayLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    IconButton(onClick = onNextDay, modifier = controlModifier) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = stringResource(R.string.guide_next_day),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (row != null && RecordActionPolicy.showsRecordButton(recordingEnabled, isRecording)) {
                    IconButton(onClick = onRecord, modifier = controlModifier) {
                        // Red throughout — the record convention — but the glyph switches to a
                        // stop square while a recording is running, so a press visibly does
                        // something (● start → ■ stop) rather than looking inert.
                        Icon(
                            if (isRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                            contentDescription = if (isRecording) stringResource(R.string.guide_cd_stop_recording) else stringResource(R.string.guide_cd_record_now),
                            tint = Color(0xFFE53935),
                        )
                    }
                }
                IconButton(onClick = onRefresh, modifier = controlModifier) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.guide_cd_refresh))
                }
                IconButton(onClick = onAddSource, modifier = controlModifier) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.guide_cd_add_source))
                }
            }

            if (row == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                    Text(
                        stringResource(R.string.guide_highlight_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                return@Column
            }

            if (!compactGuide) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.shownName,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (row.variants.size > 1) {
                    Text(
                        stringResource(R.string.guide_qualities_count, row.variants.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            // The buttons above have some space of their own below their icons.
            Spacer(Modifier.height(if (compactGuide) 2.dp else 10.dp))

            // The programme under the d-pad when it is on a block, otherwise what is on now.
            val info = GuideInfoPolicy.info(row, focusedProgramme, nowMillis)
            val nowProg = info.shown
            if (nowProg != null) {
                Text(
                    "${formatTime(nowProg.startUtcMillis)}–${formatTime(nowProg.endUtcMillis)}   ${nowProg.title}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (info.airing) {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { nowProg.progressAt(nowMillis) },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    )
                }
                nowProg.description?.takeIf { it.isNotBlank() }?.let { synopsis ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        synopsis,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        // As many whole lines as there is height for.
                        maxLines = if (compactGuide) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Text(
                    stringResource(R.string.guide_no_info_channel),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            info.following?.takeUnless { compactGuide }?.let { next ->
                Spacer(Modifier.weight(1f))
                Text(
                    stringResource(R.string.guide_next_prefix, formatTime(next.startUtcMillis), next.title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    }
}

private val previewTimeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

private fun formatTime(utcMillis: Long): String = previewTimeFormat.format(Date(utcMillis))
