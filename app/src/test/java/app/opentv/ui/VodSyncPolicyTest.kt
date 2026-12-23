/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class VodSyncPolicyTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private fun source(id: Long, kind: SourceKind) = Source(id = id, name = "Provider $id", kind = kind, url = "http://example.invalid")

    private fun due(
        vararg ids: Long,
        asked: Set<Long> = emptySet(),
        synced: Map<Long, Long> = emptyMap(),
        kind: SourceKind = SourceKind.XTREAM,
        askedAt: Long = now - 11 * hour,
    ) = VodSyncPolicy.due(ids.map { source(it, kind) }, asked.associateWith { askedAt }, { synced[it] ?: 0L }, now).map { it.id }

    @Test
    fun `a provider added after the first visit is asked at the next one`() {
        assertThat(due(1)).containsExactly(1L)
        assertThat(due(1, 2, asked = setOf(1), synced = mapOf(1L to now))).containsExactly(2L)
    }

    @Test
    fun `a provider that failed is not asked again at every visit`() {
        assertThat(due(1, 2, asked = setOf(1, 2), synced = mapOf(2L to now - hour))).isEmpty()
    }

    @Test
    fun `a catalogue is trusted for twelve hours`() {
        assertThat(due(1, 2, 3, synced = mapOf(1L to now - hour, 2L to now - 12 * hour, 3L to now - 11 * hour))).containsExactly(2L)
    }

    @Test
    fun `a media server is asked again after a quarter of an hour, whether or not it answered`() {
        val minute = 60_000L
        for (kind in listOf(SourceKind.PLEX, SourceKind.JELLYFIN, SourceKind.EMBY)) {
            assertThat(due(1, kind = kind)).containsExactly(1L)
            assertThat(due(1, kind = kind, synced = mapOf(1L to now - 14 * minute))).isEmpty()
            assertThat(due(1, kind = kind, synced = mapOf(1L to now - 15 * minute), asked = setOf(1), askedAt = now - 15 * minute))
                .containsExactly(1L)
            // It was off a moment ago, and most likely still is.
            assertThat(due(1, kind = kind, asked = setOf(1), askedAt = now - minute)).isEmpty()
        }
    }
}
