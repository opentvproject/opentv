/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What an episode is about, and a picture from it, beside its name (#304). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-mdpi")
class EpisodeRowTest {

    @get:Rule
    val screen = ComposeScreen()

    @Composable
    private fun Row(label: String?, title: String, look: EpisodeLook = EpisodeLook()) = EpisodeRow(
        label = label, title = title, position = null, onPlay = {}, onLongPress = null, onToggleWatched = {}, look = look,
    )

    @Test
    fun `on a television the picture is before the number, and the names stay in line without one`() {
        screen.show {
            Column {
                Row("S1E1", "Fog", EpisodeLook("http://p.example/1.jpg", "The ferry is late."))
                Row("S1E2", "Slack Water", EpisodeLook(hasPlace = true))
                Row("S1E3", "Spring Tide")
            }
        }
        assertThat(screen.texts()).containsExactly("S1E1", "Fog", "The ferry is late.", "S1E2", "Slack Water", "S1E3", "Spring Tide")
        // Where the row begins, its own margin, the picture, and a gap.
        assertThat(screen.wordsAt("S1E1").left).isWithin(1f).of(24f + 14f + 128f + 16f)
        assertThat(screen.wordsAt("S1E3").left).isWithin(1f).of(24f + 14f)
        assertThat(screen.wordsAt("Slack Water").left).isEqualTo(screen.wordsAt("Fog").left)
        assertThat(screen.wordsAt("The ferry is late.").left).isEqualTo(screen.wordsAt("Fog").left)
        assertThat(screen.wordsAt("The ferry is late.").top).isAtLeast(screen.wordsAt("Fog").bottom)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-mdpi")
    fun `on a phone the picture is above the number, and the name has the room it had`() {
        screen.show {
            Column {
                Row("S1E1", "Fog", EpisodeLook("http://p.example/1.jpg", "The ferry is late."))
                Row("S1E2", "Slack Water")
                Row(null, "Harbour News, Tuesday", EpisodeLook("http://p.example/3.jpg"))
            }
        }
        assertThat(screen.wordsAt("Fog").left).isEqualTo(screen.wordsAt("Slack Water").left)
        assertThat(screen.wordsAt("Harbour News, Tuesday").left).isEqualTo(screen.wordsAt("Fog").left)
        // 64 wide, and as high as a picture of that width is.
        assertThat(screen.wordsAt("S1E1").left).isEqualTo(screen.wordsAt("S1E2").left)
        assertThat(screen.wordsAt("S1E1").top).isAtLeast(14f + 36f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a long description ends after three lines`() {
        fun height(plot: String): Float {
            screen.show { Row("S1E1", "Fog", EpisodeLook(plot = plot)) }
            return screen.wordsAt(plot).height
        }
        val line = height("The ferry is late.")
        assertThat(height("The ferry is late again and nobody knows why. ".repeat(40).trim())).isWithin(1f).of(3 * line)
    }
}
