/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A one-shot channel-to-play request, set from outside the Compose tree (a reminder notification
 * tap) and consumed by the nav graph. Kept deliberately tiny: a single nullable id the app watches
 * and clears once it has navigated, so a stale request never re-fires on the next launch.
 *
 * The notification's way in is open to every app on the device, so whoever takes a request up has to
 * see to the parental PIN.
 */
object PlayRequests {
    private val _channelId = MutableStateFlow<Long?>(null)
    val channelId: StateFlow<Long?> = _channelId.asStateFlow()

    fun request(id: Long) {
        if (id != 0L) _channelId.value = id
    }

    /** [id] has been seen to. Another one that has come in since stays. */
    fun done(id: Long) {
        _channelId.compareAndSet(id, null)
    }
}
