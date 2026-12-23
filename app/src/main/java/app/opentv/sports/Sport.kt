/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

import androidx.annotation.StringRes
import app.opentv.R

/** The sports the guide can be narrowed down to, in the order they are offered. */
enum class Sport(@param:StringRes val label: Int) {
    FOOTBALL(R.string.sports_football),
    TENNIS(R.string.sports_tennis),
    MOTORSPORT(R.string.sports_motorsport),
    BASKETBALL(R.string.sports_basketball),
    CRICKET(R.string.sports_cricket),
    RUGBY(R.string.sports_rugby),
    GOLF(R.string.sports_golf),
    COMBAT(R.string.sports_combat),
    HOCKEY(R.string.sports_hockey),
    AMERICAN_FOOTBALL(R.string.sports_american_football),
    AUSTRALIAN_FOOTBALL(R.string.sports_australian_football),
    BASEBALL(R.string.sports_baseball),
    HANDBALL(R.string.sports_handball),
    VOLLEYBALL(R.string.sports_volleyball),
    CYCLING(R.string.sports_cycling),
    ATHLETICS(R.string.sports_athletics),
    WINTER(R.string.sports_winter),
    WATER(R.string.sports_water),
    HORSES(R.string.sports_horses),
    DARTS(R.string.sports_darts),
    SNOOKER(R.string.sports_snooker),

    /** Sport all the same: one that has no name of its own here, or that the guide doesn't say. */
    OTHER(R.string.sports_other),
}
