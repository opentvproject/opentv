/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import app.opentv.data.model.Source
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The media servers the user is signed in to, kept in memory for [ServerAuth], which has to know
 * them for every single request.
 */
class SignedInServers(stored: Flow<List<Source>>, scope: CoroutineScope) {
    private val known = MutableStateFlow<List<Source>?>(null)

    init {
        scope.launch { stored.collect { all -> known.value = all.filter { it.kind.isMediaServer } } }
    }

    /**
     * The servers there are now. Only the very first requests of a run can get here before the
     * database has answered; those wait for it, or they would go out without their login. Never on
     * the main thread, where there are no requests either.
     */
    fun now(): List<Source> =
        known.value ?: runBlocking { withTimeoutOrNull(WAIT_MILLIS) { known.filterNotNull().first() } }.orEmpty()

    private companion object {
        const val WAIT_MILLIS = 5_000L
    }
}
