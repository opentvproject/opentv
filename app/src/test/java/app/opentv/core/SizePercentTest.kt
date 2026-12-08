/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SizePercentTest {
    @Test
    fun stepsOnTheGrid() {
        assertEquals(105, SizePercent.stepped(100, up = true))
        assertEquals(95, SizePercent.stepped(100, up = false))
    }

    @Test
    fun offGridValueMovesToNearestGridLine() {
        assertEquals(95, SizePercent.stepped(92, up = true))
        assertEquals(90, SizePercent.stepped(92, up = false))
    }

    @Test
    fun stopsAtTheLimits() {
        assertEquals(SizePercent.MAX, SizePercent.stepped(SizePercent.MAX, up = true))
        assertEquals(SizePercent.MIN, SizePercent.stepped(SizePercent.MIN, up = false))
    }

    @Test
    fun oldOptionsKeepTheirSize() {
        assertEquals(85, SizePercent.fromLegacyScale("SMALL"))
        assertEquals(92, SizePercent.fromLegacyScale("COMPACT"))
        assertEquals(100, SizePercent.fromLegacyScale("RECOMMENDED"))
        assertEquals(115, SizePercent.fromLegacyScale("LARGE"))
        assertNull(SizePercent.fromLegacyScale(null))
        assertNull(SizePercent.fromLegacyScale("HUGE"))
    }

    @Test
    fun factorIsClamped() {
        assertEquals(0.7f, SizePercent.factor(10), 0.0001f)
        assertEquals(1.3f, SizePercent.factor(500), 0.0001f)
    }
}
