/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.view.KeyEvent
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class VoiceSearchTest {
    @Test fun `takes the recogniser's best guess`() {
        assertThat(VoiceSearch.queryFrom(listOf("bbc one", "bbc won"))).isEqualTo("bbc one")
    }

    @Test fun `tidies what was heard like a typed query`() {
        assertThat(VoiceSearch.queryFrom(listOf("  the \n  bear\t"))).isEqualTo("the bear")
        assertThat(VoiceSearch.queryFrom(listOf("x".repeat(500)))!!.length).isEqualTo(DeepLinks.MAX_QUERY)
    }

    @Test fun `hearing nothing leaves the query alone`() {
        assertThat(VoiceSearch.queryFrom(null)).isNull()
        assertThat(VoiceSearch.queryFrom(emptyList())).isNull()
        assertThat(VoiceSearch.queryFrom(listOf(null))).isNull()
        assertThat(VoiceSearch.queryFrom(listOf("   "))).isNull()
    }

    @Test fun `only the search and mic keys open voice search`() {
        assertThat(VoiceSearch.isVoiceSearchKey(KeyEvent.KEYCODE_SEARCH)).isTrue()
        assertThat(VoiceSearch.isVoiceSearchKey(KeyEvent.KEYCODE_VOICE_ASSIST)).isTrue()
        assertThat(VoiceSearch.isVoiceSearchKey(KeyEvent.KEYCODE_DPAD_CENTER)).isFalse()
        assertThat(VoiceSearch.isVoiceSearchKey(KeyEvent.KEYCODE_BACK)).isFalse()
    }
}
