/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The radio's screen, asked for from outside the app's own screens: its notification was tapped. The
 * nav graph goes there once and clears it, as with [app.opentv.core.PlayRequests].
 */
object RadioRequests {
    private val _wanted = MutableStateFlow(false)
    val wanted: StateFlow<Boolean> = _wanted.asStateFlow()

    fun open() {
        _wanted.value = true
    }

    fun consume() {
        _wanted.value = false
    }
}
