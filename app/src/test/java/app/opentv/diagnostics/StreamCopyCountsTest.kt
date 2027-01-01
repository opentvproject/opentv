/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class StreamCopyCountsTest {
    private val graph get() = ServiceLocator.get(ApplicationProvider.getApplicationContext<Application>())
    private val repo get() = graph.diagnostics

    private fun channel(id: Long, key: String = "news") = Channel(
        id = id, name = "News", sourceId = 1, streamId = id.toString(), groupKey = key,
        categoryId = null, logoUrl = null, epgChannelId = null, number = 0, streamUrl = "http://example.test/$id",
    )

    @Before
    fun setup() = runBlocking<Unit> {
        ServiceLocator.resetForTests()
        val source = Source(id = 1, name = "Local", kind = SourceKind.M3U, url = "http://example.test")
        graph.database.sources().insert(source)
        graph.database.sources().insert(source.copy(id = 2, name = "Disabled", enabled = false))
    }

    @After
    fun close() {
        ServiceLocator.resetForTests()
    }

    @Test
    fun countsAgreeWithTheUncappedStreamTest() = runBlocking<Unit> {
        val first = channel(1)
        val solo = channel(2, "")
        val disabled = channel(3).copy(sourceId = 2)
        val variants = listOf(
            first, solo, disabled, channel(4), channel(5).copy(streamUrl = first.streamUrl),
            channel(6).copy(hidden = true), channel(7).copy(name = "News +1"),
        )
        graph.database.channels().upsertAll(variants)
        val requested = listOf(first, solo, disabled)
        val counts = repo.copyCounts(requested)
        assertThat(counts).containsExactly(1L, 2, 2L, 1, 3L, 2)
        for (row in requested) {
            assertThat(counts[row.id]).isEqualTo(repo.copiesOf(row, Int.MAX_VALUE).size)
        }
        assertThat(repo.copyCounts(emptyList())).isEmpty()
    }

    @Test
    fun aLargePageIncludesCopiesBeyondTheFirstQueryChunk() = runBlocking<Unit> {
        val page = (1L..1001L).map { channel(it, "group$it") }
        graph.database.channels().upsertAll(page + channel(1002, "group1001"))
        val counts = repo.copyCounts(page)
        assertThat(counts).hasSize(page.size)
        assertThat(counts[1L]).isEqualTo(1)
        assertThat(counts[1001L]).isEqualTo(2)
    }
}
