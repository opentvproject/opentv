/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.opentv.core.AppSettings
import app.opentv.core.isTelevisionDevice

/**
 * A deliberately dark, low-chroma palette.
 *
 * This is a living-room app: it is looked at in a dark room, from three metres away, often
 * for hours. Bright surfaces and saturated accents that read well on a phone in daylight are
 * actively unpleasant on a 55" panel at night, so everything here is anchored near-black with
 * a single restrained accent used only for focus and selection.
 */
private val Accent = Color(0xFF7C93FF)
private val AccentDim = Color(0xFF4B5DB8)

private val DarkScheme = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF0A0C14),
    primaryContainer = AccentDim,
    onPrimaryContainer = Color(0xFFE6EAFF),
    secondary = Color(0xFF9AA3C0),
    // What a bar has still to go. Material makes this lilac.
    secondaryContainer = Color(0xFF454B5E),
    onSecondaryContainer = Color(0xFFE8EAF0),
    background = Color(0xFF07080C),
    onBackground = Color(0xFFE8EAF0),
    surface = Color(0xFF0D0F16),
    onSurface = Color(0xFFE8EAF0),
    surfaceVariant = Color(0xFF171A24),
    onSurfaceVariant = Color(0xFFA8AEC0),
    outline = Color(0xFF555C70),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF1A0505),
)

/**
 * Light mode for anyone who wants it. By default TV boxes stay dark (a white living-room
 * screen at night is nobody's friend) — that default lives at the call site, so a user who
 * explicitly picks Light in settings gets it on any device.
 */
private val LightScheme = lightColorScheme(
    primary = Color(0xFF3B4FCC),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE2FF),
    onPrimaryContainer = Color(0xFF0B1A63),
    secondary = Color(0xFF565E7C),
    secondaryContainer = Color(0xFFD6DAE6),
    onSecondaryContainer = Color(0xFF13141A),
    background = Color(0xFFFBFBFE),
    onBackground = Color(0xFF13141A),
    surface = Color.White,
    onSurface = Color(0xFF13141A),
    surfaceVariant = Color(0xFFEEF0F6),
    onSurfaceVariant = Color(0xFF4A4F60),
    outline = Color(0xFFA2A8BA),
)

private val ForestDarkScheme = DarkScheme.copy(
    primary = Color(0xFF9AC7A8),
    onPrimary = Color(0xFF1C3828),
    primaryContainer = Color(0xFF355A41),
    onPrimaryContainer = Color(0xFFDAF0DF),
    secondary = Color(0xFFBAD6C0),
)

private val ForestLightScheme = LightScheme.copy(
    primary = Color(0xFF386847),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8EADD),
    onPrimaryContainer = Color(0xFF102E1B),
    secondary = Color(0xFF526C59),
)

private val AmberDarkScheme = DarkScheme.copy(
    primary = Color(0xFFE4C37C),
    onPrimary = Color(0xFF3E2B05),
    primaryContainer = Color(0xFF674D1E),
    onPrimaryContainer = Color(0xFFF6E6BC),
    secondary = Color(0xFFDCC68E),
)

private val AmberLightScheme = LightScheme.copy(
    primary = Color(0xFF79580B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF0E3C0),
    onPrimaryContainer = Color(0xFF372600),
    secondary = Color(0xFF715F3B),
)

private val RoseDarkScheme = DarkScheme.copy(
    primary = Color(0xFFE8ADB1),
    onPrimary = Color(0xFF4B252A),
    primaryContainer = Color(0xFF653940),
    onPrimaryContainer = Color(0xFFF5DDE0),
    secondary = Color(0xFFDFB9BC),
)

private val RoseLightScheme = LightScheme.copy(
    primary = Color(0xFF8A4350),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF4DDE0),
    onPrimaryContainer = Color(0xFF38131C),
    secondary = Color(0xFF72545A),
)

private val TealDarkScheme = DarkScheme.copy(
    primary = Color(0xFF6FD0C4),
    onPrimary = Color(0xFF00352F),
    primaryContainer = Color(0xFF1C5A53),
    onPrimaryContainer = Color(0xFFC8F1EB),
    secondary = Color(0xFFA4CFC9),
)

private val TealLightScheme = LightScheme.copy(
    primary = Color(0xFF0B675E),
    primaryContainer = Color(0xFFCBEAE5),
    onPrimaryContainer = Color(0xFF00201C),
    secondary = Color(0xFF4A635F),
)

private val VioletDarkScheme = DarkScheme.copy(
    primary = Color(0xFFC79BFF),
    onPrimary = Color(0xFF32145F),
    primaryContainer = Color(0xFF5E3C94),
    onPrimaryContainer = Color(0xFFF0E3FF),
    secondary = Color(0xFFCFBDE6),
)

private val VioletLightScheme = LightScheme.copy(
    primary = Color(0xFF7038B4),
    primaryContainer = Color(0xFFEDDDFF),
    onPrimaryContainer = Color(0xFF27005A),
    secondary = Color(0xFF665A78),
)

// Where the accent is red, what went wrong is written in amber, so that the two can be told apart.
private val RedDarkScheme = DarkScheme.copy(
    primary = Color(0xFFFF7D73),
    onPrimary = Color(0xFF460A07),
    primaryContainer = Color(0xFF8F2B27),
    onPrimaryContainer = Color(0xFFFFE2DE),
    secondary = Color(0xFFE2B4AF),
    error = Color(0xFFFFC24D),
    onError = Color(0xFF2B1B00),
)

private val RedLightScheme = LightScheme.copy(
    primary = Color(0xFFB4241D),
    primaryContainer = Color(0xFFFADCD9),
    onPrimaryContainer = Color(0xFF410603),
    secondary = Color(0xFF775652),
    error = Color(0xFF7A5200),
)

private val OrangeDarkScheme = DarkScheme.copy(
    primary = Color(0xFFFF9D5C),
    onPrimary = Color(0xFF481E00),
    primaryContainer = Color(0xFF834113),
    onPrimaryContainer = Color(0xFFFFE5D3),
    secondary = Color(0xFFE4BDA2),
)

private val OrangeLightScheme = LightScheme.copy(
    primary = Color(0xFF9B4500),
    primaryContainer = Color(0xFFFFDDC7),
    onPrimaryContainer = Color(0xFF331200),
    secondary = Color(0xFF755846),
)

private val GraphiteDarkScheme = DarkScheme.copy(
    primary = Color(0xFFD5D9E2),
    onPrimary = Color(0xFF1B1E26),
    primaryContainer = Color(0xFF4A505E),
    onPrimaryContainer = Color(0xFFF1F3F8),
    secondary = Color(0xFFB9BECB),
)

private val GraphiteLightScheme = LightScheme.copy(
    primary = Color(0xFF454B5A),
    primaryContainer = Color(0xFFD2D7E3),
    onPrimaryContainer = Color(0xFF141821),
    secondary = Color(0xFF5C6270),
)

/**
 * Black where a dark scheme is nearly black. What lies on top of it, such as a row or a card, stays
 * just light enough to have an edge: a guide of text floating on black is hard to read.
 */
private fun ColorScheme.onBlack() = copy(
    background = Color.Black,
    surface = Color(0xFF0A0B0E),
    surfaceVariant = Color(0xFF14161D),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0C0D11),
    surfaceContainer = Color(0xFF111217),
    surfaceContainerHigh = Color(0xFF17181E),
    surfaceContainerHighest = Color(0xFF1C1E25),
)

/** Whether this phone makes colours of its wallpaper. A television has the setting too, but no wallpaper. */
fun hasWallpaperColors(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !context.isTelevisionDevice()

/** The colours of [theme]. A phone without colours of its own gets the usual blue. */
fun colorSchemeOf(theme: AppSettings.ColorTheme, dark: Boolean, pureBlack: Boolean, context: Context): ColorScheme {
    val scheme = when (theme) {
        AppSettings.ColorTheme.BLUE -> if (dark) DarkScheme else LightScheme
        AppSettings.ColorTheme.FOREST -> if (dark) ForestDarkScheme else ForestLightScheme
        AppSettings.ColorTheme.AMBER -> if (dark) AmberDarkScheme else AmberLightScheme
        AppSettings.ColorTheme.ROSE -> if (dark) RoseDarkScheme else RoseLightScheme
        AppSettings.ColorTheme.TEAL -> if (dark) TealDarkScheme else TealLightScheme
        AppSettings.ColorTheme.VIOLET -> if (dark) VioletDarkScheme else VioletLightScheme
        AppSettings.ColorTheme.RED -> if (dark) RedDarkScheme else RedLightScheme
        AppSettings.ColorTheme.ORANGE -> if (dark) OrangeDarkScheme else OrangeLightScheme
        AppSettings.ColorTheme.GRAPHITE -> if (dark) GraphiteDarkScheme else GraphiteLightScheme
        AppSettings.ColorTheme.WALLPAPER -> wallpaperScheme(dark, context)
    }
    val whole = if (theme == AppSettings.ColorTheme.BLUE) scheme else scheme.withGreyCards(dark)
    return if (dark && pureBlack) whole.onBlack() else whole
}

/** Cards and dialogs have a touch of lilac too. Beside blue that passes; beside green or red it looks like a mistake. */
private fun ColorScheme.withGreyCards(dark: Boolean) = copy(
    surfaceTint = primary,
    surfaceContainerLowest = if (dark) Color(0xFF050609) else Color.White,
    surfaceContainerLow = if (dark) Color(0xFF11141C) else Color(0xFFF6F7FB),
    surfaceContainer = if (dark) Color(0xFF161922) else Color(0xFFF1F3F8),
    surfaceContainerHigh = if (dark) Color(0xFF1C202B) else Color(0xFFECEEF5),
    surfaceContainerHighest = if (dark) Color(0xFF242936) else Color(0xFFE6E9F1),
)

/** The wallpaper's accents on the app's own backgrounds, which are what makes it restful in the dark. */
private fun wallpaperScheme(dark: Boolean, context: Context): ColorScheme {
    val base = if (dark) DarkScheme else LightScheme
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !hasWallpaperColors(context)) return base
    val wallpaper = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    return base.copy(
        primary = wallpaper.primary,
        onPrimary = wallpaper.onPrimary,
        primaryContainer = wallpaper.primaryContainer,
        onPrimaryContainer = wallpaper.onPrimaryContainer,
        secondary = wallpaper.secondary,
    )
}

/** Scaled up from the Material defaults: ten-foot viewing needs bigger text than a phone. */
private val OpenTvTypography = Typography(
    displaySmall = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.SemiBold),
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.SemiBold),
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
)

/**
 * Material's focus layer is 10% opacity, which is close to invisible on a near-black surface,
 * and a projector or a bright room makes it worse. D-pad focus is the only cue a remote user
 * has, so it gets a much stronger layer. Pressed keeps the default so a click still reads as a
 * distinct step.
 */
@OptIn(ExperimentalMaterial3Api::class)
private val FocusRipple = RippleConfiguration(
    rippleAlpha = RippleAlpha(
        draggedAlpha = 0.16f,
        focusedAlpha = 0.35f,
        hoveredAlpha = 0.08f,
        pressedAlpha = 0.10f,
    ),
)

@OptIn(ExperimentalMaterial3Api::class)
private val OwnHighlightRipple = RippleConfiguration(
    rippleAlpha = RippleAlpha(
        draggedAlpha = 0.16f,
        focusedAlpha = 0f,
        hoveredAlpha = 0.08f,
        pressedAlpha = 0.10f,
    ),
)

/**
 * For whatever changes colour itself when it has the highlight. The usual layer lies on top of the
 * words too, and all it would do there is make them paler.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OwnHighlight(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalRippleConfiguration provides OwnHighlightRipple, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenTvTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    colorTheme: AppSettings.ColorTheme = AppSettings.ColorTheme.BLUE,
    pureBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    MaterialTheme(
        colorScheme = remember(colorTheme, darkTheme, pureBlack, context) {
            colorSchemeOf(colorTheme, darkTheme, pureBlack, context)
        },
        typography = OpenTvTypography,
    ) {
        CompositionLocalProvider(LocalRippleConfiguration provides FocusRipple, content = content)
    }
}
