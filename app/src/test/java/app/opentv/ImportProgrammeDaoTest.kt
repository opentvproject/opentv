/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.data.db.ImportProgrammeDao
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Programme
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ImportProgrammeDaoTest {
    private fun database() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java,
    ).allowMainThreadQueries().build()

    private val db = database()
    private val writer = ImportProgrammeDao(db)

    @After fun close() = db.close()

    private fun show(i: Int) = Programme(
        feedId = 1, epgChannelId = "test's station", title = "Part $i",
        startUtcMillis = i * 60_000L, endUtcMillis = (i + 1) * 60_000L, syncStamp = 3L,
    ).let { p ->
        if (i % 2 == 0) p else p.copy(
            description = "A film about 'summer' 🎬", category = "Film", season = 2, episode = i, iconUrl = "icon-$i",
        )
    }

    @Test fun matchesRoomAcrossStatementsAndPartialBatches() = runBlocking<Unit> {
        val reference = database()
        try {
            val initial = List(500, ::show)
            val revised = initial.take(99).map { it.copy(title = "Updated", syncStamp = 4) } +
                show(0).copy(title = "Last update", syncStamp = 5) + show(501).copy(id = 1000)
            for (batch in listOf(emptyList(), initial, revised, listOf(show(502)))) {
                reference.programmes().upsertAll(batch)
                writer.upsertAll(batch)
                assertThat(db.programmes().window(0, Long.MAX_VALUE))
                    .isEqualTo(reference.programmes().window(0, Long.MAX_VALUE))
            }
        } finally {
            reference.close()
        }
    }

    @Test fun theLastCorrectionWithinOneStatementWinsAndTheRefreshStillPrunes() = runBlocking<Unit> {
        val initial = List(52, ::show)
        writer.upsertAll(initial)
        val current = initial.subList(1, 50).map { it.copy(syncStamp = 4) }
        val correction = current.first().copy(title = "Revised", episode = null, description = null)
        writer.upsertAll(current + correction)

        // The guide begins at slot 1. Keep slot 0 as history and drop slots 50 and 51.
        assertThat(writer.deleteSuperseded(feedId = 1, stamp = 4)).isEqualTo(2)
        val saved = writer.window(0, Long.MAX_VALUE).map { it.copy(id = 0) }
        assertThat(saved).isEqualTo(listOf(initial.first(), correction) + current.drop(1))
    }

    @Test fun aFailureInTheTailRollsBackTheWholeBatch() = runBlocking<Unit> {
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_tail BEFORE INSERT ON programmes WHEN NEW.title = 'Part 100' " +
                "BEGIN SELECT RAISE(ABORT, 'reject tail'); END",
        )
        val result = runCatching { writer.upsertAll(List(101, ::show)) }
        assertThat(result.isFailure).isTrue()
        assertThat(db.programmes().countForFeed(1)).isEqualTo(0)
    }

    @Test fun anExactBatchInvalidatesActiveRoomObservers() = runBlocking<Unit> {
        val found = withTimeout(5_000) {
            db.programmes().observeWindow(0, Long.MAX_VALUE)
                .onEach { if (it.isEmpty()) writer.upsertAll(List(50, ::show)) }
                .first { it.isNotEmpty() }
        }
        assertThat(found).hasSize(50)
    }
}
