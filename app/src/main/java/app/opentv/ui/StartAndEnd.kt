/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.LayoutDirection

/*
 * The remote's LEFT and RIGHT by what they lead to. In Arabic and Persian the screen is the mirror image
 * of what it is in the other languages: the side menu and the categories are on the right, and a channel's
 * programmes run to the left. A key that is asked for by name has to be turned round with it. Compose does
 * that by itself for its own search, and for `start` and `end` in focusProperties (not `left` and `right`).
 */

/** The key towards the side menu and the categories: LEFT, or RIGHT on a mirrored screen. */
internal fun Key.isTowardsStart(direction: LayoutDirection): Boolean =
    this == if (direction == LayoutDirection.Rtl) Key.DirectionRight else Key.DirectionLeft

/** The key away from them, into the page: RIGHT, or LEFT on a mirrored screen. */
internal fun Key.isTowardsEnd(direction: LayoutDirection): Boolean =
    this == if (direction == LayoutDirection.Rtl) Key.DirectionLeft else Key.DirectionRight
