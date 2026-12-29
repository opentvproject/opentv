/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transform

/** Read immediately, then merge write bursts before executing another query, not after it. */
internal fun <T> Flow<*>.coalescedReads(
    intervalMillis: Long = 500,
    read: suspend () -> T,
): Flow<T> = conflate().transform {
    emit(read())
    delay(intervalMillis)
}.distinctUntilChanged()
