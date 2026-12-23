/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.app.Application
import androidx.media3.ui.CaptionStyleCompat
import app.opentv.core.SubtitleLook
import app.opentv.core.SubtitleLook.Background
import app.opentv.core.SubtitleLook.Edge
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SubtitleLookViewTest {

    private fun edgeOf(edge: Edge, background: Background) =
        SubtitleLook(custom = true, edge = edge, background = background).captionStyle().edgeType

    @Test
    fun `letters keep their edge on the bare picture`() {
        assertThat(edgeOf(Edge.NONE, Background.NONE)).isEqualTo(CaptionStyleCompat.EDGE_TYPE_NONE)
        assertThat(edgeOf(Edge.OUTLINE, Background.NONE)).isEqualTo(CaptionStyleCompat.EDGE_TYPE_OUTLINE)
        assertThat(edgeOf(Edge.SHADOW, Background.NONE)).isEqualTo(CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW)
    }

    @Test
    fun `a see-through box is not darkened by a shadow of its own`() {
        assertThat(edgeOf(Edge.SHADOW, Background.SHADE)).isEqualTo(CaptionStyleCompat.EDGE_TYPE_NONE)
        assertThat(edgeOf(Edge.SHADOW, Background.SOLID)).isEqualTo(CaptionStyleCompat.EDGE_TYPE_NONE)
        assertThat(edgeOf(Edge.OUTLINE, Background.SHADE)).isEqualTo(CaptionStyleCompat.EDGE_TYPE_OUTLINE)
    }
}
