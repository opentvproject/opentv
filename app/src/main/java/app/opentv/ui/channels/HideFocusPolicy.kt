/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

/**
 * Which row the guide should move to when the row at [hiddenKey] is hidden from its own menu.
 *
 * One row up, because that is where the viewer was reading from; the next row down only when the
 * hidden row was the first; null when nothing else is left. Chosen before the hide, not after:
 * once the row has left the list there is no index to step back from, and the guide would fall
 * back to its first row instead.
 */
internal fun rowToFocusAfterHide(keys: List<Any>, hiddenKey: Any): Any? {
    val index = keys.indexOf(hiddenKey)
    if (index < 0) return null
    return keys.getOrNull(index - 1) ?: keys.getOrNull(index + 1)
}
