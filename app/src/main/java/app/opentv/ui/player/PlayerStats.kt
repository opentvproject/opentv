/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */

package app.opentv.ui.player

import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import app.opentv.diagnostics.LiveStats

/** The recorder samples every second. Only the visible statistics panel needs every sample. */
internal class PlayerStats(private val samples: State<LiveStats?>) {
    val strugglingChannel by derivedStateOf { samples.value?.takeIf { it.struggling }?.channelId }
    val grade by derivedStateOf { samples.value?.grade }

    fun overlay(visible: Boolean): LiveStats? = if (visible) samples.value else null
}
