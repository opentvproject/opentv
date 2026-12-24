/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.ui.channels.GuideChoicePolicy
import app.opentv.ui.channels.GuideChoicePolicy.Action.DESCRIBE
import app.opentv.ui.channels.GuideChoicePolicy.Action.PLAY
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Issue #152: with the switch on, a channel plays if its description is showing, and otherwise shows it. */
class GuideChoicePolicyTest {
    private val either = listOf(false, true)

    @Test
    fun `switched off, choosing a channel always plays it`() {
        for (showing in either) {
            assertThat(GuideChoicePolicy.tap(descriptionFirst = false, described = showing)).isEqualTo(PLAY)
            for (known in either) {
                assertThat(GuideChoicePolicy.ok(descriptionFirst = false, boxOpen = showing, knowsProgramme = known)).isEqualTo(PLAY)
            }
        }
    }

    @Test
    fun `the first tap describes and the second plays`() {
        assertThat(GuideChoicePolicy.tap(descriptionFirst = true, described = false)).isEqualTo(DESCRIBE)
        assertThat(GuideChoicePolicy.tap(descriptionFirst = true, described = true)).isEqualTo(PLAY)
    }

    @Test
    fun `OK opens the box, and OK again plays, however quick`() {
        assertThat(GuideChoicePolicy.ok(descriptionFirst = true, boxOpen = false, knowsProgramme = true)).isEqualTo(DESCRIBE)
        assertThat(GuideChoicePolicy.ok(descriptionFirst = true, boxOpen = true, knowsProgramme = true)).isEqualTo(PLAY)
    }

    /** An empty box would only be in the way. */
    @Test
    fun `with nothing to say about a channel OK plays it`() {
        assertThat(GuideChoicePolicy.ok(descriptionFirst = true, boxOpen = false, knowsProgramme = false)).isEqualTo(PLAY)
    }
}
