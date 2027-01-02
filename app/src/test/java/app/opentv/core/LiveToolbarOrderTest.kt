/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LiveToolbarOrderTest {
    private val tools = LiveTool.entries.associateWith { it.name }

    @Test
    fun `unknown actions and duplicates do not displace mandatory controls`() {
        val layout = LiveToolbarOrder.decode("UNKNOWN,-PLAY_PAUSE,-LIVE,-INFO,INFO")
        assertThat(layout.order).containsExactlyElementsIn(LiveTool.entries)
        assertThat(layout.hidden).containsExactly(LiveTool.INFO)
        assertThat(layout.arrange(tools, false)).containsAtLeast("PLAY_PAUSE", "LIVE")
    }

    @Test
    fun `the saved order is independent of stream capabilities and label language`() {
        val moved = LiveToolbarOrder.DEFAULT.move(LiveTool.MULTIVIEW, 0).toggle(LiveTool.INFO)
        val restored = LiveToolbarOrder.decode(moved.encode())
        assertThat(restored).isEqualTo(moved)
        val shown = restored.arrange(tools - LiveTool.QUALITY, false)
        assertThat(shown.first()).isEqualTo("MULTIVIEW")
        assertThat(shown).containsNoneOf("INFO", "QUALITY")
        assertThat(restored.arrange(tools, false)).contains("QUALITY")
    }

    @Test
    fun `stop remains available while a recording is in progress`() {
        val hidden = LiveToolbarOrder.DEFAULT.toggle(LiveTool.RECORD)
        assertThat(hidden.arrange(tools, false)).doesNotContain("RECORD")
        assertThat(hidden.arrange(tools, true)).contains("RECORD")
        assertThat(hidden.toggle(LiveTool.RECORD)).isEqualTo(LiveToolbarOrder.DEFAULT)
    }

    @Test
    fun `moving to either edge preserves all actions and reset recovers the original order`() {
        val layout = LiveToolbarOrder.DEFAULT.move(LiveTool.AUDIO, -1).move(LiveTool.REWIND, 99)
        assertThat(layout.order.first()).isEqualTo(LiveTool.AUDIO)
        assertThat(layout.order.last()).isEqualTo(LiveTool.REWIND)
        assertThat(layout.order).containsExactlyElementsIn(LiveTool.entries)
        assertThat(LiveToolbarOrder.decode(null).order).isEqualTo(LiveTool.entries)
    }
}
