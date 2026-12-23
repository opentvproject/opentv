/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Movie
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Profile
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.sync.SyncEngine
import app.opentv.sync.SyncKeys
import app.opentv.ui.SyncViewModel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Sync over wifi must never put a provider's login on the network: an Xtream stream address is
 * `http://host/movie/USER/PASS/id.ext`, so the shared bundle carries only [SyncKeys] hashes, the
 * same as NAS sync, and a bundle received that way still lands on the right film.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class WifiSyncPrivacyTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(app)
    private val url = "http://provider.invalid:8080/movie/alice/s3cretPass/4242.mp4"

    @After
    fun tearDown() = ServiceLocator.resetForTests()

    @Test
    fun `wifi share hashes stream addresses and round-trips resume points`() = runBlocking<Unit> {
        val db = graph.database
        val sourceId = db.sources().insert(
            Source(name = "Test", kind = SourceKind.XTREAM, url = "http://provider.invalid:8080", username = "alice", password = "s3cretPass"),
        )
        db.movies().upsertAll(
            listOf(
                Movie(
                    sourceId = sourceId, streamId = "4242", name = "Harbour Film", categoryId = null, posterUrl = null,
                    rating = null, year = null, plot = null, durationSeconds = 6000, containerExtension = "mp4", streamUrl = url,
                ),
            ),
        )
        val movieId = db.movies().all().single { it.streamUrl == url }.id
        val profileId = graph.profiles.byName("Wifi test")?.id ?: graph.profiles.insert(Profile(name = "Wifi test"))
        val key = "movie:$movieId"
        graph.playbackPositions.upsert(PlaybackPosition(profileId, key, 1_200_000, 6_000_000, 1_000))

        val vm = SyncViewModel(app)
        val json = vm.buildBundleJson()
        assertThat(json).doesNotContain("s3cretPass")
        assertThat(json).doesNotContain("alice")
        assertThat(json).doesNotContain("provider.invalid")
        assertThat(json).contains(SyncKeys.key(url))

        // What another device would do with it: forget the point, then merge the received bundle.
        graph.playbackPositions.delete(profileId, key)
        val merged = vm.merge(SyncEngine(graph).decode(json))
        assertThat(merged).isAtLeast(1)
        assertThat(graph.playbackPositions.get(profileId, key)?.positionMillis).isEqualTo(1_200_000)
    }
}
