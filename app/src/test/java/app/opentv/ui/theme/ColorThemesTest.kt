/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.theme

import android.app.Application
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.luminance
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings.ColorTheme
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.sqrt
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ColorThemesTest {

    private data class Look(val theme: ColorTheme, val dark: Boolean, val black: Boolean, val scheme: ColorScheme) {
        override fun toString() = "$theme ${if (black) "black" else if (dark) "dark" else "light"}"
    }

    private val looks = ColorTheme.entries.flatMap { theme ->
        listOf(false to false, true to false, true to true).map { (dark, black) ->
            Look(theme, dark, black, colorSchemeOf(theme, dark, black, ApplicationProvider.getApplicationContext()))
        }
    }

    /** How far two colours are apart in brightness, as the web's accessibility guidelines count it: 1 to 21. */
    private fun contrast(a: Color, b: Color): Float {
        val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + 0.05f) / (dark + 0.05f)
    }

    /** How different two colours look. Around 2 is the least anyone notices side by side. */
    private fun difference(a: Color, b: Color): Float {
        val (one, two) = listOf(a, b).map { it.convert(ColorSpaces.CieLab) }
        return sqrt(listOf(one.red - two.red, one.green - two.green, one.blue - two.blue).sumOf { (it * it).toDouble() }).toFloat()
    }

    @Test
    fun `text can be read on everything it stands on`() {
        for (look in looks) with(look.scheme) {
            val pairs = mapOf(
                "on the accent" to (onPrimary to primary),
                "on what has the highlight" to (onPrimaryContainer to primaryContainer),
                "on a settings card" to (onSurface to surfaceContainerHighest),
                "in a dialog" to (onSurface to surfaceContainerHigh),
                "on the background" to (onBackground to background),
                "on a row" to (onSurface to surface),
                "on a card" to (onSurface to surfaceVariant),
                "small print on the background" to (onSurfaceVariant to background),
                "small print on a card" to (onSurfaceVariant to surfaceVariant),
                "small print on a settings card" to (onSurfaceVariant to surfaceContainerHighest),
                "in the accent, on the background" to (primary to background),
                "in the accent, on a row" to (primary to surface),
                "in the accent, on a card" to (primary to surfaceVariant),
                "about an error, on the background" to (error to background),
            )
            for ((what, colors) in pairs) {
                assertWithMessage("$look: text $what").that(contrast(colors.first, colors.second)).isAtLeast(4.5f)
            }
        }
    }

    @Test
    fun `the highlight stands out from what is around it`() {
        for (look in looks) with(look.scheme) {
            for (around in listOf(background, surface, surfaceVariant)) {
                assertWithMessage("$look").that(difference(primaryContainer, around)).isAtLeast(if (look.dark) 20f else 6f)
            }
        }
    }

    @Test
    fun `a text box has edges wherever it stands`() {
        for (look in looks) with(look.scheme) {
            for (around in listOf(background, surface, surfaceVariant, surfaceContainerHighest)) {
                assertWithMessage("$look").that(difference(outline, around)).isAtLeast(15f)
            }
        }
    }

    @Test
    fun `how far a bar has come can be told from what is left`() {
        for (look in looks) with(look.scheme) {
            assertWithMessage("$look").that(contrast(primary, secondaryContainer)).isAtLeast(2f)
            for (around in listOf(background, surface, surfaceVariant)) {
                assertWithMessage("$look").that(difference(secondaryContainer, around)).isAtLeast(7f)
            }
        }
    }

    @Test
    fun `no two themes look alike`() {
        for (group in looks.filter { it.theme != ColorTheme.WALLPAPER }.groupBy { it.dark to it.black }.values) {
            for (a in group) for (b in group) if (a.theme < b.theme) {
                assertWithMessage("$a and $b").that(difference(a.scheme.primary, b.scheme.primary)).isAtLeast(15f)
            }
        }
    }

    @Test
    fun `nothing is left in Material's own lilac beside another accent`() {
        for (look in looks.filter { it.theme != ColorTheme.BLUE && it.theme != ColorTheme.WALLPAPER }) with(look.scheme) {
            assertWithMessage("$look: in the accent, on a settings card").that(contrast(primary, surfaceContainerHighest)).isAtLeast(4.5f)
            for (grey in listOf(secondaryContainer, surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest)) {
                // Lilac has more red in it than green.
                assertWithMessage("$look: bars, cards and dialogs").that(grey.green).isAtLeast(grey.red)
            }
        }
    }

    @Test
    fun `an error doesn't look like the accent`() {
        for (look in looks) {
            assertWithMessage("$look").that(difference(look.scheme.error, look.scheme.primary)).isAtLeast(15f)
        }
    }

    @Test
    fun `pure black is black, and only where it's dark`() {
        for (look in looks) {
            assertWithMessage("$look").that(look.scheme.background == Color.Black).isEqualTo(look.black)
            // Rows and cards keep an edge.
            if (look.black) for (row in listOf(look.scheme.surface, look.scheme.surfaceVariant, look.scheme.surfaceContainerHighest)) {
                assertWithMessage("$look").that(difference(row, Color.Black)).isAtLeast(2f)
            }
        }
        val context = ApplicationProvider.getApplicationContext<Application>()
        for (theme in ColorTheme.entries) {
            assertWithMessage("$theme").that(colorSchemeOf(theme, dark = false, pureBlack = true, context).background).isNotEqualTo(Color.Black)
        }
    }
}
