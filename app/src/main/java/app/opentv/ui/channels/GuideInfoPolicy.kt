/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import app.opentv.data.model.Programme
import app.opentv.ui.ChannelsViewModel

/**
 * What the guide's detail pane describes (issue #105).
 *
 * With the d-pad on a channel cell the pane shows what is on now and what is next. With it on a
 * programme block further along the row, the pane shows *that* programme — its time, title and
 * synopsis — and the one after it. Kept outside Compose so the rule is unit-testable.
 */
object GuideInfoPolicy {

    /** The programme block the d-pad is on, by row and start time (rows are rebuilt on refresh). */
    data class FocusedProgramme(val rowKey: Any, val startUtcMillis: Long)

    data class Info(
        /** The programme the pane describes; null when the channel has no guide. */
        val shown: Programme?,
        /** The programme after [shown], for the "Next" line. */
        val following: Programme?,
        /** Whether [shown] is on air, so the pane draws its progress bar. */
        val airing: Boolean,
    )

    /** What is on and what comes next, by the clock. The row's own answer is as old as the row: up to half an hour. */
    fun atTheMoment(row: ChannelsViewModel.Row, nowMillis: Long): Info {
        val shown = row.programmes.firstOrNull { it.isLiveAt(nowMillis) }
        return Info(shown, following = row.programmes.firstOrNull { it.startUtcMillis > nowMillis }, airing = shown != null)
    }

    fun info(row: ChannelsViewModel.Row, focused: FocusedProgramme?, nowMillis: Long): Info {
        val picked = focused
            ?.takeIf { it.rowKey == row.key }
            ?.let { f -> row.programmes.firstOrNull { it.startUtcMillis == f.startUtcMillis } }
        if (picked == null) {
            return Info(shown = row.now, following = row.next, airing = row.now?.isLiveAt(nowMillis) == true)
        }
        val following = row.programmes.firstOrNull { it.startUtcMillis >= picked.endUtcMillis }
        return Info(shown = picked, following = following, airing = picked.isLiveAt(nowMillis))
    }
}
