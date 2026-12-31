/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.core.GuideAppearance
import app.opentv.core.GuideFit
import app.opentv.core.SizePercent
import app.opentv.core.findActivity
import app.opentv.ui.COMPACT_WIDTH_DP
import app.opentv.ui.Tab
import app.opentv.ui.channels.GuideClock
import app.opentv.ui.channels.GuideDays
import app.opentv.ui.channels.HalfHours
import app.opentv.ui.channels.TodayAndTime
import app.opentv.ui.channels.channelNameStyle
import app.opentv.ui.channels.channelOutline
import app.opentv.ui.channels.timeLine
import java.util.Calendar
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A small picture of the Live TV screen at the chosen interface and guide sizes, shaped like this
 * window and drawn from the same sizes the real screens use ([GuideFit]), so the number of channel
 * rows and how much of each name fits is what you'll get. Not focusable: it is something to look
 * at while the steppers above change it, and a remote walks straight past it.
 *
 * A window too narrow for the wide layout (a phone held upright) gets a one-line hint instead: the
 * upright list's rows size to their text, so a miniature of it couldn't promise a row count.
 */
@Composable
fun SizePreview(
    uiPercent: Int,
    guidePercent: Int,
    isTelevision: Boolean,
    compactGuide: Boolean,
    appearance: GuideAppearance,
    modifier: Modifier = Modifier,
) {
    val noteStyle = MaterialTheme.typography.bodyMedium
    val noteColor = MaterialTheme.colorScheme.onSurfaceVariant
    if (LocalConfiguration.current.screenWidthDp < COMPACT_WIDTH_DP) {
        Text(stringResource(R.string.settings_size_preview_rotate), modifier, style = noteStyle, color = noteColor)
        return
    }

    val context = LocalContext.current
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    // The whole window the app draws into, in real pixels. On many TVs this is 1920 x 1080 even
    // on a 4K panel: the system draws the interface at that size and the panel scales it up.
    val decor = context.findActivity()?.window?.decorView ?: view.rootView
    val metrics = context.resources.displayMetrics
    // Followed through layout changes: a turned phone or a resized split screen lays the window
    // out again after the configuration has already changed.
    var windowSize by remember(decor) { mutableStateOf(IntSize(decor.width, decor.height)) }
    DisposableEffect(decor) {
        val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val now = IntSize(v.width, v.height)
            if (now != windowSize) windowSize = now
        }
        decor.addOnLayoutChangeListener(listener)
        onDispose { decor.removeOnLayoutChangeListener(listener) }
    }
    val windowW = windowSize.width.takeIf { it > 0 } ?: metrics.widthPixels
    val windowH = windowSize.height.takeIf { it > 0 } ?: metrics.heightPixels
    // A 4K panel under a smaller interface, only when the display says so itself.
    val panel4k = remember(view.display, windowW, windowH, configuration) {
        val mode = view.display?.mode
        mode != null && max(mode.physicalWidth, mode.physicalHeight) >= 3840 && max(windowW, windowH) < 3840
    }
    // System bars the app keeps clear of (none on a TV).
    val outer = LocalDensity.current
    val insetL = WindowInsets.safeDrawing.getLeft(outer, androidx.compose.ui.unit.LayoutDirection.Ltr)
    val insetR = WindowInsets.safeDrawing.getRight(outer, androidx.compose.ui.unit.LayoutDirection.Ltr)
    val insetT = WindowInsets.safeDrawing.getTop(outer)
    val insetB = WindowInsets.safeDrawing.getBottom(outer)
    val areaW = (windowW - insetL - insetR).coerceAtLeast(1)
    val areaH = (windowH - insetT - insetB).coerceAtLeast(1)

    // The device's own density, as MainActivity sees it before the interface size is applied.
    val baseDensity = metrics.density
    val baseFontScale = configuration.fontScale
    val uiScale by animateFloatAsState(SizePercent.factor(uiPercent), tween(250), label = "previewUi")
    val guideScale by animateFloatAsState(SizePercent.factor(guidePercent), tween(250), label = "previewGuide")
    // The note uses the settled values, not the ones in mid-animation.
    val settled = GuideFit.layout(areaW, areaH, baseDensity, uiPercent, guidePercent, categoryRailOpen = !isTelevision, compactGuide, appearance)
    val fit = GuideFit.layout(areaW, areaH, baseDensity, uiScale, guideScale, categoryRailOpen = !isTelevision, compactGuide, appearance)

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .wrapContentWidth(Alignment.Start),
        ) {
            // The same size on the glass whatever the interface size, so stepping it changes
            // what is inside the frame, not the frame. 400dp at the device's own density.
            val boxW = minOf(maxWidth, (PREVIEW_WIDTH_DP / SizePercent.factor(uiPercent)).dp)
            val pictureW = with(LocalDensity.current) { (boxW - FRAME * 2).toPx() }
            // Real pixels to preview pixels.
            val r = pictureW / windowW
            Box(
                Modifier
                    .width(boxW)
                    .border(FRAME, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                    .padding(FRAME)
                    // The picture has the window's shape, not the frame around it: nothing is cut off.
                    .aspectRatio(windowW.toFloat() / windowH)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.background)
                    // Placeholder text at a few pixels high means nothing to a screen reader; the
                    // caption and the count below say it in words.
                    .clearAndSetSemantics { },
            ) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = fit.uiDensity * r, fontScale = baseFontScale * uiScale),
                ) {
                    with(LocalDensity.current) {
                        MiniLiveTv(
                            fit = fit,
                            r = r,
                            baseFontScale = baseFontScale * uiScale,
                            modifier = Modifier
                                .padding(
                                    start = (insetL * r).toDp(),
                                    end = (insetR * r).toDp(),
                                    top = (insetT * r).toDp(),
                                    bottom = (insetB * r).toDp(),
                                ),
                            categoryRailOpen = !isTelevision,
                            compactGuide = compactGuide,
                            highlighted = isTelevision,
                        )
                    }
                }
            }
        }
        Text(
            if (panel4k) stringResource(R.string.settings_size_preview_screen_4k, windowW, windowH)
            else stringResource(R.string.settings_size_preview_screen, windowW, windowH),
            style = noteStyle,
            color = noteColor,
        )
        Text(
            stringResource(R.string.settings_size_preview_fit, settled.rowsFit),
            style = noteStyle,
            color = noteColor,
        )
    }
}

/** The wide Live TV screen, drawn in real dp under a density that shrinks it into the frame. */
@Composable
private fun MiniLiveTv(
    fit: GuideFit.Layout,
    r: Float,
    baseFontScale: Float,
    categoryRailOpen: Boolean,
    compactGuide: Boolean,
    /** A remote's highlight, on the first channel. */
    highlighted: Boolean,
    modifier: Modifier,
) {
    val heights = GuideFit.heights(compactGuide)
    Row(modifier.fillMaxSize().clipToBounds()) {
        if (!compactGuide) MiniNavRail()
        if (categoryRailOpen) MiniCategoryRail()
        Column(Modifier.weight(1f).fillMaxHeight().clipToBounds()) {
            MiniPreviewPane(fit.paneHasVideoCard, heights, withChannelName = !compactGuide)
            // The guide has its own size on top of the interface size, as in HomeScreen.
            CompositionLocalProvider(
                LocalDensity provides Density(density = fit.guideDensity * r, fontScale = baseFontScale),
            ) {
                MiniGuide(fit, r, heights, compactGuide, highlighted)
            }
        }
    }
}

@Composable
private fun MiniNavRail() {
    Column(
        Modifier
            .width(GuideFit.NAV_RAIL_DP.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface)
            .clipToBounds()
            .padding(top = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Image(
            painter = painterResource(R.drawable.ic_opentv_logo),
            contentDescription = null,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp).size(34.dp),
        )
        Spacer(Modifier.height(8.dp))
        val icons = listOf(Tab.LIVE.icon, Tab.MOVIES.icon, Tab.SHOWS.icon, Tab.LIBRARY.icon)
        icons.forEachIndexed { i, icon -> MiniRailIcon(icon, selected = i == 0) }
        // The real rail pins these to the bottom.
        Spacer(Modifier.weight(1f))
        listOf(Icons.Filled.Search, Icons.Filled.Person, Icons.Filled.Settings).forEach {
            MiniRailIcon(it, selected = false)
        }
    }
}

@Composable
private fun MiniRailIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, selected: Boolean) {
    Box(
        Modifier
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MiniCategoryRail() {
    Column(
        Modifier
            .width(GuideFit.CATEGORY_RAIL_DP.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface)
            .padding(vertical = 16.dp),
    ) {
        Text(
            stringResource(R.string.nav_live_tv),
            style = MaterialTheme.typography.headlineMedium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.guide_all_channels),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(horizontal = 10.dp, vertical = 4.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun MiniPreviewPane(withVideoCard: Boolean, heights: GuideFit.Heights, withChannelName: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(heights.paneDp.dp)
            .padding(horizontal = 16.dp, vertical = heights.panePaddingDp.dp),
    ) {
        if (withVideoCard) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black),
            )
            Spacer(Modifier.width(18.dp))
        }
        Column(Modifier.weight(1f)) {
            if (withChannelName) {
                Text(
                    stringResource(R.string.settings_size_preview_channel, 1),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
            }
            Text(
                "20:00–21:00   " + stringResource(R.string.settings_size_preview_news),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Box(Modifier.fillMaxWidth(0.4f).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
            }
        }
    }
}

/** Placeholder titles; never anything from a provider. */
@Composable
private fun placeholderProgrammes(): List<String> = listOf(
    stringResource(R.string.settings_size_preview_news),
    stringResource(R.string.settings_size_preview_film),
    stringResource(R.string.settings_size_preview_sport),
)

private val PROGRAMME_MINUTES = listOf(30, 60, 45, 90, 30, 120, 60)

/** For how much of the first hour the programme that is on goes on for, row by row. It is 24 minutes past the hour. */
private val ON_NOW_MINUTES = listOf(60, 35, 50, 30, 45, 27, 55, 40)
private const val NOW_MINUTES = 24

@Composable
private fun MiniGuide(fit: GuideFit.Layout, r: Float, heights: GuideFit.Heights, compactGuide: Boolean, highlighted: Boolean) {
    val titles = placeholderProgrammes()
    val minuteDp = fit.halfHourPx / fit.guideDensity / 30
    val rows = fit.rowsFit + 2
    // This evening: the news in the pane above began at 20:00, and its bar is 40 % along.
    val from = remember {
        Calendar.getInstance().run {
            set(get(Calendar.YEAR), get(Calendar.MONTH), get(Calendar.DAY_OF_MONTH), 20, 0, 0)
            timeInMillis
        }
    }
    val now = from + NOW_MINUTES * GuideClock.MINUTE_MILLIS
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp)
            .wrapContentHeight(Alignment.Top, unbounded = true)
            .then(if (fit.appearance.timeLine) Modifier.timeLine(from, now, minuteDp) else Modifier),
    ) {
        Row(Modifier.fillMaxWidth().height(heights.timeHeaderDp.dp).clipToBounds()) {
            TodayAndTime(now, Modifier.width(GuideFit.CHANNEL_COLUMN_DP.dp).fillMaxHeight())
            Spacer(Modifier.width(GuideFit.COLUMN_GAP_DP.dp))
            Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true)) {
                HalfHours(from, GuideDays.dayOf(from), count = 12, height = heights.timeHeaderDp.dp, minuteDp = minuteDp)
            }
        }
        // Every row where it is in the real guide. One below the other, each would be rounded to a
        // whole pixel, and by the bottom of so small a picture that is half a row.
        val content = @Composable {
            repeat(rows) { index ->
                MiniGuideRow(index, titles, heights.logoDp.dp, minuteDp, fit.appearance, compactGuide, highlighted && index == 0)
            }
        }
        Layout(content) { measurables, constraints ->
            fun top(index: Int) = (index * (fit.rowPx + fit.rowGapPx) * r).roundToInt()
            fun bottom(index: Int) = ((index * (fit.rowPx + fit.rowGapPx) + fit.rowPx) * r).roundToInt()
            val placeables = measurables.mapIndexed { index, row ->
                row.measure(Constraints.fixed(constraints.maxWidth, bottom(index) - top(index)))
            }
            layout(constraints.maxWidth, bottom(rows - 1)) {
                placeables.forEachIndexed { index, row -> row.place(0, top(index)) }
            }
        }
    }
}

@Composable
private fun MiniGuideRow(
    index: Int,
    titles: List<String>,
    logoSize: Dp,
    minuteDp: Float,
    appearance: GuideAppearance,
    compactGuide: Boolean,
    highlighted: Boolean,
) {
    Row(Modifier.clipToBounds()) {
        Row(
            Modifier
                .width(GuideFit.CHANNEL_COLUMN_DP.dp)
                .fillMaxHeight()
                .background(
                    if (index == 0) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surface,
                    RoundedCornerShape(8.dp),
                )
                .then(if (highlighted) Modifier.channelOutline(appearance.outline, RoundedCornerShape(8.dp)) else Modifier)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${index + 1}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.width(28.dp),
            )
            if (appearance.logos) {
                Box(
                    Modifier
                        .size(logoSize)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
                Spacer(Modifier.width(8.dp))
            }
            // One of them has a name that is too long for one line.
            val name = stringResource(R.string.settings_size_preview_channel, index + 1)
            Text(
                if (index == 1) "$name · ${titles.last()}" else name,
                style = channelNameStyle(compactGuide, appearance),
                maxLines = if (appearance.wrapNames) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(GuideFit.COLUMN_GAP_DP.dp))
        Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true)) {
            repeat(8) { i ->
                val minutes = if (i == 0) ON_NOW_MINUTES[index % ON_NOW_MINUTES.size] else PROGRAMME_MINUTES[(index + i) % PROGRAMME_MINUTES.size]
                val isNow = i == 0 && appearance.highlight
                Box(
                    Modifier
                        .width((minutes * minuteDp).dp)
                        .fillMaxHeight()
                        .padding(end = 3.dp)
                        .background(
                            if (isNow) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(6.dp),
                        )
                        .then(
                            if (isNow) Modifier.border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
                            else Modifier,
                        ),
                ) {
                    Text(
                        titles[(index + i) % titles.size],
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isNow) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        maxLines = if (appearance.twoLines) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 8.dp),
                    )
                }
            }
        }
    }
}

private const val PREVIEW_WIDTH_DP = 400f
private val FRAME = 2.dp
