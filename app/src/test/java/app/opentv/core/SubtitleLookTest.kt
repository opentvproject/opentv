/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import app.opentv.core.SubtitleLook.Background
import app.opentv.core.SubtitleLook.Colour
import app.opentv.core.SubtitleLook.Edge
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SubtitleLookTest {

    @Test
    fun `subtitles follow the device until something is changed`() {
        assertThat(SubtitleLook().custom).isFalse()
        assertThat(SubtitleLook().resized(1).custom).isTrue()
        assertThat(SubtitleLook().recoloured(1).custom).isTrue()
        assertThat(SubtitleLook().backed(1).custom).isTrue()
        assertThat(SubtitleLook().edged(1).custom).isTrue()
        assertThat(SubtitleLook().moved(1).custom).isTrue()
    }

    @Test
    fun `size and height stop at their limits`() {
        assertThat(SubtitleLook().resized(1).sizePercent).isEqualTo(110)
        assertThat(SubtitleLook().resized(99).sizePercent).isEqualTo(SubtitleLook.MAX_SIZE)
        assertThat(SubtitleLook().resized(-99).sizePercent).isEqualTo(SubtitleLook.MIN_SIZE)
        assertThat(SubtitleLook().moved(-99).heightPercent).isEqualTo(0)
        assertThat(SubtitleLook().moved(99).heightPercent).isEqualTo(SubtitleLook.MAX_HEIGHT)
    }

    @Test
    fun `choices go round in both directions`() {
        assertThat(SubtitleLook().recoloured(-1).colour).isEqualTo(Colour.GREY)
        assertThat(SubtitleLook(colour = Colour.GREY).recoloured(1).colour).isEqualTo(Colour.AS_SENT)
        assertThat(SubtitleLook(background = Background.SOLID).backed(1).background).isEqualTo(Background.NONE)
        assertThat(SubtitleLook(edge = Edge.NONE).edged(-1).edge).isEqualTo(Edge.SHADOW)
    }

    @Test
    fun `a saved style comes back as it was`() {
        val look = SubtitleLook(true, 140, Colour.YELLOW, Background.SHADE, Edge.SHADOW, 20)
        assertThat(SubtitleLook.decoded(look.encoded())).isEqualTo(look)
    }

    @Test
    fun `a missing, broken or newer value never stops subtitles being drawn`() {
        assertThat(SubtitleLook.decoded(null)).isEqualTo(SubtitleLook())
        assertThat(SubtitleLook.decoded("")).isEqualTo(SubtitleLook())
        assertThat(SubtitleLook.decoded("not json")).isEqualTo(SubtitleLook())
        assertThat(SubtitleLook.decoded("""{"custom":true,"colour":"MAUVE","sizePercent":9000,"glow":3}"""))
            .isEqualTo(SubtitleLook(custom = true, sizePercent = SubtitleLook.MAX_SIZE))
    }
}
