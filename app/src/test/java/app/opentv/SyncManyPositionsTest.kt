/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Profile
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.sync.SyncEngine
import com.google.common.truth.Truth.assertThat
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Two devices with the same big library and a long history. This is gone through each time the app starts. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SyncManyPositionsTest {

    @Test
    fun `a long history is merged in seconds, and the newest record wins`() = runBlocking<Unit> {
        val graph = ServiceLocator.Graph(RuntimeEnvironment.getApplication())
        val positions = graph.playbackPositions
        val source = graph.database.sources().insert(Source(name = "S", kind = SourceKind.M3U, url = "http://127.0.0.1:1/x"))
        graph.database.movies().upsertAll(List(35_000) { film(source, it) })
        graph.database.episodes().upsertAll(List(20_000) { episode(source, it) })
        val profile = graph.profiles.insert(Profile(name = "Ada"))
        val keys = graph.database.movies().all().takeLast(3_000).map { "movie:${it.id}" } +
            graph.database.episodes().all().takeLast(3_000).map { "ep:${it.id}" }
        positions.upsertAll(keys.map { PlaybackPosition.watched(profile, it, now = 1_000) })

        val engine = SyncEngine(graph)
        val bundle = engine.decode(engine.encode(engine.gather()))
        assertThat(bundle.positions).hasSize(6_000)
        positions.deleteForProfile(profile)
        val newer = PlaybackPosition(profile, keys.first(), 10, 100, updatedAtMillis = 2_000)
        val older = PlaybackPosition(profile, keys.last(), 10, 100, updatedAtMillis = 500)
        positions.upsertAll(listOf(newer, older))

        var merged = 0
        val millis = measureTimeMillis { merged = engine.apply(bundle).positions }
        println("Merging 6,000 positions took $millis ms")
        assertThat(merged).isEqualTo(5_999)
        assertThat(positions.get(profile, keys.first())).isEqualTo(newer)
        assertThat(positions.get(profile, keys.last())?.isFinished).isTrue()
        // Generous, for a busy computer. Looking each address up by itself took ten times as long.
        assertThat(millis).isLessThan(20_000)
        graph.database.close()
    }

    private fun film(source: Long, n: Int) = Movie(
        sourceId = source, streamId = "$n", name = "Film $n", categoryId = null, posterUrl = null, rating = null, year = null,
        plot = "A plot. ".repeat(40), durationSeconds = null, containerExtension = null, streamUrl = "http://x/film/$n",
    )

    private fun episode(source: Long, n: Int) = Episode(
        sourceId = source, seriesId = "${n / 20}", episodeId = "$n", season = 1, episodeNumber = n % 20 + 1, title = "",
        plot = null, durationSeconds = null, stillUrl = null, streamUrl = "http://x/episode/$n",
    )
}
