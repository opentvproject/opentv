/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.app.Application
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.FixedTrackSelection
import androidx.media3.exoplayer.upstream.Allocation
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.BufferPreset
import app.opentv.trakt.forgetOtherTests
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How much of a channel the player keeps in memory. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PlayerReserveTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val players = mutableListOf<PlayerController>()
    private val channel = SinglePeriodTimeline(C.TIME_UNSET, false, true, true, null, MediaItem.fromUri("http://127.0.0.1/news.ts"))

    @After
    fun tearDown() {
        players.forEach { it.release() }
        scope.cancel()
        forgetOtherTests()
    }

    private fun reserve(canBePaused: Boolean, chosen: BufferPreset = BufferPreset.DEFAULT): LoadControl {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val player = PlayerController(context, scope, OkHttpClient(), sound = null, dvr = canBePaused, bufferPreset = chosen)
        players += player
        return player.loadControl.also { it.onPrepared(PlayerId.UNSET) }
    }

    /** Up to how many seconds ahead it goes on loading, if that costs no memory. */
    private fun LoadControl.ahead(): Int = (0..600).first { seconds ->
        val now = LoadControl.Parameters(
            PlayerId.UNSET, channel, MediaPeriodId(channel.getUidOfPeriod(0)), 0L, seconds * 1_000_000L, 1f, true, false, C.TIME_UNSET, C.TIME_UNSET,
        )
        !shouldContinueLoading(now)
    }

    @Test
    fun `nothing is kept of what has been seen, whether live TV can be paused or not`() {
        // Two minutes were, and an HD channel needs more for them than a player may hold: every eighty seconds
        // it had nothing left ahead (#236). To go back, there is a copy on the device's disk.
        for (canBePaused in listOf(false, true)) {
            val reserve = reserve(canBePaused)
            assertWithMessage("can be paused: $canBePaused").that(reserve.getBackBufferDurationUs(PlayerId.UNSET)).isEqualTo(0)
            assertWithMessage("can be paused: $canBePaused").that(reserve.ahead()).isEqualTo(60)
        }
    }

    /** How many megabytes it lets pile up while it has yet to reach the seconds it is after. */
    private fun LoadControl.megabytes(): Int {
        val now = LoadControl.Parameters(
            PlayerId.UNSET, channel, MediaPeriodId(channel.getUidOfPeriod(0)), 0L, 1_000_000L, 1f, true, false, C.TIME_UNSET, C.TIME_UNSET,
        )
        val picture = TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build())
        onTracksSelected(now, TrackGroupArray(picture), arrayOf(FixedTrackSelection(picture, 0)))
        val allocator = getAllocator(PlayerId.UNSET)
        val taken = ArrayList<Allocation>()
        while (shouldContinueLoading(now)) taken += allocator.allocate()
        taken.forEach(allocator::release)
        return taken.size * allocator.individualAllocationLength / (1024 * 1024)
    }

    @Test
    fun `in Lite mode it keeps less, however few seconds that is`() {
        assertThat(reserve(canBePaused = true).megabytes()).isEqualTo(125)
        AppSettings.get(ApplicationProvider.getApplicationContext()).setLiteMode(true)
        for (chosen in BufferPreset.entries) assertThat(reserve(canBePaused = true, chosen).megabytes()).isEqualTo(48)
        // An ordinary channel still gets its whole minute.
        assertThat(reserve(canBePaused = true).ahead()).isEqualTo(60)
    }

    @Test
    fun `the reserve that the viewer has chosen holds for a channel that can be paused too`() {
        assertThat(reserve(canBePaused = true, chosen = BufferPreset.SMALL).ahead()).isEqualTo(15)
        assertThat(reserve(canBePaused = true, chosen = BufferPreset.EXTRA_LARGE).ahead()).isEqualTo(120)
    }
}
