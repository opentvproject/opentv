/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.content.Context
import android.util.TypedValue
import android.view.accessibility.CaptioningManager
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.SubtitleLook
import app.opentv.player.PlayerController
import app.opentv.player.PlayerTuning
import app.opentv.player.applyLook
import app.opentv.player.textSizeFraction
import app.opentv.ui.theme.OwnHighlight
import java.text.DecimalFormat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the sheet at the side of a player is adjusting. */
enum class TuningPage { SUBTITLES, SOUND, DECODER }

/**
 * Fine adjustments, down the side of the picture so their effect can be seen as they are made: the
 * subtitles stay visible at the bottom while their size and colour change, and lips can be watched
 * while the sound is moved.
 */
@Composable
internal fun TuningSheet(
    page: TuningPage,
    controller: PlayerController,
    settings: AppSettings,
    modifier: Modifier = Modifier,
) {
    when (page) {
        TuningPage.SUBTITLES -> SideSheet(stringResource(R.string.tune_subtitles_title), modifier) { first ->
            val timing by controller.subtitleDelayMillis.collectAsState()
            ValueRow(
                label = stringResource(R.string.tune_subtitle_timing),
                value = secondsLabel(timing),
                onStep = {
                    controller.setSubtitleDelay(
                        PlayerTuning.stepped(
                            timing, it, PlayerTuning.SUBTITLE_STEP_MILLIS, PlayerTuning.SUBTITLE_LIMIT_MILLIS,
                        ),
                    )
                },
                modifier = Modifier.focusRequester(first),
            )
            SheetNote(stringResource(R.string.tune_subtitle_timing_note))
            Spacer(Modifier.height(4.dp))
            SubtitleLookRows(settings)
        }

        TuningPage.SOUND -> SideSheet(stringResource(R.string.tune_sound_delay), modifier) { first ->
            SoundDelayRow(settings, Modifier.focusRequester(first))
            SheetNote(stringResource(R.string.tune_sound_delay_note))
        }

        // Only for a channel: see [DecoderSheet].
        TuningPage.DECODER -> Unit
    }
}

/**
 * The panel down the side of a player. It takes the focus as it opens and gives [content] the
 * requester to put on the row that should have it.
 */
@Composable
internal fun SideSheet(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.(first: FocusRequester) -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(title) {
        delay(40)
        runCatching { first.requestFocus() }
    }
    Column(
        modifier
            .fillMaxHeight()
            .width(SHEET_WIDTH)
            .background(Color.Black.copy(alpha = 0.82f))
            // Taps that miss a row must not reach the player underneath and close the sheet.
            .pointerInput(Unit) { detectTapGestures { } }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White)
        Spacer(Modifier.height(4.dp))
        content(first)
    }
}

/** The sound delay, wherever it is offered. */
@Composable
internal fun SoundDelayRow(settings: AppSettings, modifier: Modifier = Modifier, onDark: Boolean = true) {
    val delayMillis by settings.audioDelayMillis.collectAsState()
    ValueRow(
        label = stringResource(R.string.tune_sound_delay),
        value = millisLabel(delayMillis),
        onStep = {
            settings.setAudioDelayMillis(
                PlayerTuning.stepped(
                    delayMillis, it, PlayerTuning.AUDIO_STEP_MILLIS, PlayerTuning.AUDIO_LIMIT_MILLIS,
                ),
            )
        },
        modifier = modifier,
        onDark = onDark,
    )
}

/**
 * Everything about how subtitles are drawn, with a line of them to judge it by.
 *
 * @param hasHeight whether they can be moved up and down where they are drawn.
 */
@Composable
internal fun SubtitleLookRows(settings: AppSettings, onDark: Boolean = true, hasHeight: Boolean = true) {
    val look by settings.subtitleLook.collectAsState()

    SubtitleSample(look)
    Spacer(Modifier.height(4.dp))
    CheckRow(
        label = stringResource(R.string.tune_subtitle_device),
        checked = !look.custom,
        onToggle = { settings.setSubtitleLook(look.copy(custom = !look.custom)) },
        onDark = onDark,
    )
    ValueRow(
        label = stringResource(R.string.tune_subtitle_size),
        value = stringResource(R.string.settings_size_percent, look.sizePercent),
        onStep = { settings.setSubtitleLook(look.resized(it)) },
        onDark = onDark,
    )
    ValueRow(
        label = stringResource(R.string.tune_subtitle_colour),
        value = stringResource(
            when (look.colour) {
                SubtitleLook.Colour.AS_SENT -> R.string.tune_colour_sent
                SubtitleLook.Colour.WHITE -> R.string.tune_colour_white
                SubtitleLook.Colour.YELLOW -> R.string.tune_colour_yellow
                SubtitleLook.Colour.CYAN -> R.string.tune_colour_cyan
                SubtitleLook.Colour.GREEN -> R.string.tune_colour_green
                SubtitleLook.Colour.GREY -> R.string.tune_colour_grey
            },
        ),
        onStep = { settings.setSubtitleLook(look.recoloured(it)) },
        onDark = onDark,
        repeats = false,
    )
    ValueRow(
        label = stringResource(R.string.tune_subtitle_background),
        value = stringResource(
            when (look.background) {
                SubtitleLook.Background.NONE -> R.string.tune_none
                SubtitleLook.Background.SHADE -> R.string.tune_background_shade
                SubtitleLook.Background.SOLID -> R.string.tune_background_solid
            },
        ),
        onStep = { settings.setSubtitleLook(look.backed(it)) },
        onDark = onDark,
        repeats = false,
    )
    ValueRow(
        label = stringResource(R.string.tune_subtitle_edge),
        value = stringResource(
            when (look.edge) {
                SubtitleLook.Edge.NONE -> R.string.tune_none
                SubtitleLook.Edge.OUTLINE -> R.string.tune_edge_outline
                SubtitleLook.Edge.SHADOW -> R.string.tune_edge_shadow
            },
        ),
        onStep = { settings.setSubtitleLook(look.edged(it)) },
        onDark = onDark,
        repeats = false,
    )
    if (hasHeight) ValueRow(
        label = stringResource(R.string.tune_subtitle_height),
        value = stringResource(R.string.settings_size_percent, look.heightPercent),
        onStep = { settings.setSubtitleLook(look.moved(it)) },
        onDark = onDark,
    )
    SheetNote(stringResource(R.string.tune_subtitle_note), onDark)
}

/**
 * A line of subtitles drawn by the same view the players use. That view sizes its text by the
 * height of the picture; this strip is much shorter, so it is told the size the real one would use.
 */
@OptIn(UnstableApi::class)
@Composable
private fun SubtitleSample(look: SubtitleLook) {
    val text = stringResource(R.string.tune_subtitle_sample)
    AndroidView(
        factory = { SubtitleView(it) },
        update = { view ->
            view.applyLook(look)
            val screen = view.resources.displayMetrics
            val pictureHeight = minOf(screen.widthPixels, screen.heightPixels)
            val fraction = if (look.custom) look.textSizeFraction() else {
                val device = view.context.getSystemService(Context.CAPTIONING_SERVICE) as? CaptioningManager
                val scale = device?.takeIf { it.isEnabled }?.fontScale ?: 1f
                SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale
            }
            view.setFixedTextSize(TypedValue.COMPLEX_UNIT_PX, pictureHeight * fraction)
            view.setBottomPaddingFraction(0.12f)
            view.setCues(listOf(Cue.Builder().setText(text).build()))
        },
        modifier = Modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .height(110.dp)
            .clip(ROW_SHAPE)
            // Light at the top, dark at the bottom: a style has to read over both.
            .background(Brush.verticalGradient(listOf(Color(0xFF7E8AA0), Color(0xFF2B313D)))),
    )
}

@Composable
internal fun SheetNote(text: String, onDark: Boolean = true) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (onDark) Color.White.copy(alpha = 0.7f) else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

/**
 * The frame of every row here: it takes the theme's colour while it has the highlight, and hands
 * [content] the colour that can be read on it.
 */
@Composable
internal fun SheetRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    role: Role = Role.Button,
    onDark: Boolean = true,
    padding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    content: @Composable RowScope.(colour: Color) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val colours = MaterialTheme.colorScheme
    OwnHighlight {
        Row(
            modifier
                .fillMaxWidth()
                .widthIn(max = 720.dp)
                .onFocusChanged { focused = it.isFocused }
                .clip(ROW_SHAPE)
                .background(
                    when {
                        focused -> colours.primary
                        onDark -> Color.White.copy(alpha = 0.08f)
                        else -> colours.surfaceVariant
                    },
                )
                .clickable(role = role, onClick = onClick)
                .padding(padding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            content(
                when {
                    focused -> colours.onPrimary
                    onDark -> Color.White
                    else -> colours.onSurface
                },
            )
        }
    }
}

/**
 * One value with an arrow either side. On a remote, left and right change it and up and down move
 * between rows, so nothing has to be opened, picked and closed again to see the effect. A finger
 * uses the arrows, and holding either one keeps going.
 *
 * @param repeats off for a short list of choices, which would fly past.
 */
@Composable
internal fun ValueRow(
    label: String,
    value: String,
    onStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onDark: Boolean = true,
    repeats: Boolean = true,
) {
    // In a right-to-left language the row is mirrored, and "more" is the arrow on the left.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val step by rememberUpdatedState(onStep)
    SheetRow(
        onClick = { step(1) },
        modifier = modifier
            .onKeyEvent { event ->
                val direction = when (event.key) {
                    Key.DirectionLeft -> if (rtl) 1 else -1
                    Key.DirectionRight -> if (rtl) -1 else 1
                    else -> return@onKeyEvent false
                }
                val held = event.nativeKeyEvent.repeatCount
                if (event.type == KeyEventType.KeyDown && (repeats || held == 0)) step(direction * strideFor(held))
                true
            }
            .semantics { stateDescription = value },
        onDark = onDark,
        padding = PaddingValues(start = 14.dp, end = 4.dp),
    ) { content ->
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = content,
            modifier = Modifier.weight(1f).padding(vertical = 10.dp),
        )
        StepArrow(forward = false, tint = content, repeats = repeats) { step(-it) }
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            color = content,
            textAlign = TextAlign.Center,
            // Read out as the row's state instead, so it is announced each time it changes.
            modifier = Modifier.widthIn(min = 84.dp).clearAndSetSemantics { },
        )
        StepArrow(forward = true, tint = content, repeats = repeats) { step(it) }
    }
}

/** An arrow for fingers. The d-pad never stops on it: the row it belongs to takes left and right. */
@Composable
private fun StepArrow(forward: Boolean, tint: Color, repeats: Boolean, onStep: (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    val step by rememberUpdatedState(onStep)
    Box(
        Modifier
            .size(44.dp)
            .pointerInput(repeats) {
                detectTapGestures(
                    onPress = {
                        var repeating = false
                        val held = if (repeats) scope.launch {
                            delay(HOLD_DELAY_MILLIS)
                            repeating = true
                            var count = 1
                            while (true) {
                                step(strideFor(count++))
                                delay(HOLD_REPEAT_MILLIS)
                            }
                        } else null
                        // As the finger lifts, not as it lands: it may be about to scroll the page.
                        val tapped = try {
                            tryAwaitRelease()
                        } finally {
                            held?.cancel()
                        }
                        if (tapped && !repeating) step(1)
                    },
                )
            }
            .semantics {
                role = Role.Button
                onClick { step(1); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (forward) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.AutoMirrored.Filled.KeyboardArrowLeft,
            contentDescription = if (forward) "+" else "−",
            tint = tint,
        )
    }
}

/** A row that does something when pressed, with what it last did at the end of it. */
@Composable
internal fun ActionRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onDark: Boolean = true,
    onClick: () -> Unit,
) {
    SheetRow(onClick, modifier, Role.Button, onDark) { content ->
        Text(label, style = MaterialTheme.typography.titleMedium, color = content, modifier = Modifier.weight(1f))
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(12.dp))
            Text(value, style = MaterialTheme.typography.titleMedium, color = content)
        }
    }
}

/** An on/off row in the same style as [ValueRow]. */
@Composable
internal fun CheckRow(
    label: String,
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    onDark: Boolean = true,
) {
    SheetRow(onToggle, modifier, Role.Checkbox, onDark) { content ->
        Text(label, style = MaterialTheme.typography.titleMedium, color = content, modifier = Modifier.weight(1f))
        if (checked) {
            Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.common_selected), tint = content)
        } else {
            Spacer(Modifier.size(24.dp))
        }
    }
}

/** How far one repeat moves a value: a long hold means a long way to go. */
private fun strideFor(repeats: Int): Int = if (repeats > FAST_AFTER_REPEATS) 4 else 1

/** "+150 ms", "0 ms". */
@Composable
internal fun millisLabel(millis: Int): String =
    stringResource(R.string.tune_value_millis, DecimalFormat(if (millis == 0) "0" else "+0;−0").format(millis))

/** "+0.25 s", "0 s". */
@Composable
internal fun secondsLabel(millis: Int): String =
    stringResource(
        R.string.tune_value_seconds,
        DecimalFormat(if (millis == 0) "0" else "+0.00;−0.00").format(millis / 1000.0),
    )

private val SHEET_WIDTH = 380.dp
private val ROW_SHAPE = RoundedCornerShape(10.dp)
private const val HOLD_DELAY_MILLIS = 400L
private const val HOLD_REPEAT_MILLIS = 60L
private const val FAST_AFTER_REPEATS = 24
