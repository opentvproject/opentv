/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.core.AppSettings.ColorTheme
import app.opentv.ui.theme.colorSchemeOf
import app.opentv.ui.theme.hasWallpaperColors

/** Neighbours on the colour wheel stand side by side. */
private val IN_ORDER = listOf(
    ColorTheme.BLUE, ColorTheme.VIOLET, ColorTheme.ROSE, ColorTheme.RED, ColorTheme.ORANGE,
    ColorTheme.AMBER, ColorTheme.FOREST, ColorTheme.TEAL, ColorTheme.GRAPHITE, ColorTheme.WALLPAPER,
)

/**
 * The colour themes as dots in a row, and above them the name of the one the remote is on, or else
 * of the one in use. A line for each would put ten presses between a remote and the settings after.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColorThemePicker(chosen: ColorTheme, onChoose: (ColorTheme) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // The dots wear what choosing them gives, so the lighter ones while the theme is dark.
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val offered = remember { IN_ORDER.filter { it != ColorTheme.WALLPAPER || hasWallpaperColors(context) } }
    var focused by remember { mutableStateOf<ColorTheme?>(null) }
    // A list scrolls until the dot is in sight. The name belongs with it.
    val whole = remember { BringIntoViewRequester() }
    LaunchedEffect(focused != null) { if (focused != null) whole.bringIntoView() }

    Column(modifier.bringIntoViewRequester(whole)) {
        Text(stringResource(R.string.settings_color_theme_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource((focused ?: chosen).label),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Dots(offered, chosen, dark, focused, onFocus = { focused = it }, onChoose)
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun Dots(
    offered: List<ColorTheme>,
    chosen: ColorTheme,
    dark: Boolean,
    focused: ColorTheme?,
    onFocus: (ColorTheme?) -> Unit,
    onChoose: (ColorTheme) -> Unit,
) {
    val context = LocalContext.current
    FlowRow(
        Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (theme in offered) {
            val scheme = remember(theme, dark) { colorSchemeOf(theme, dark, pureBlack = false, context) }
            val name = stringResource(theme.label)
            Box(
                Modifier
                    .size(48.dp)
                    .onFocusChanged {
                        if (it.isFocused) onFocus(theme) else if (focused == theme) onFocus(null)
                    }
                    // One press too many would land on "Done" in the corner, and the next one close the page.
                    .focusProperties {
                        if (theme == offered.first()) start = FocusRequester.Cancel
                        if (theme == offered.last()) end = FocusRequester.Cancel
                    }
                    .border(
                        width = 3.dp,
                        color = if (focused == theme) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                        shape = CircleShape,
                    )
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(scheme.primary)
                    .selectable(selected = theme == chosen, role = Role.RadioButton) { onChoose(theme) }
                    .semantics { contentDescription = name },
                contentAlignment = Alignment.Center,
            ) {
                val icon = when {
                    theme == chosen -> Icons.Filled.Check
                    theme == ColorTheme.WALLPAPER -> Icons.Filled.Wallpaper
                    else -> null
                }
                if (icon != null) Icon(icon, contentDescription = null, tint = scheme.onPrimary, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@get:StringRes
private val ColorTheme.label: Int
    get() = when (this) {
        ColorTheme.BLUE -> R.string.settings_color_theme_blue
        ColorTheme.FOREST -> R.string.settings_color_theme_forest
        ColorTheme.AMBER -> R.string.settings_color_theme_amber
        ColorTheme.ROSE -> R.string.settings_color_theme_rose
        ColorTheme.TEAL -> R.string.settings_color_theme_teal
        ColorTheme.VIOLET -> R.string.settings_color_theme_violet
        ColorTheme.RED -> R.string.settings_color_theme_red
        ColorTheme.ORANGE -> R.string.settings_color_theme_orange
        ColorTheme.GRAPHITE -> R.string.settings_color_theme_graphite
        ColorTheme.WALLPAPER -> R.string.settings_color_theme_wallpaper
    }
