/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.app.Application
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.DecoderPreference
import app.opentv.diagnostics.PicturePace
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import kotlin.math.floor
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PictureSpacingTest {

    /** Where Media3 puts pictures due at [due]: at the nearest refresh of a screen that has one every [refresh]. */
    private fun asMedia3(due: List<Double>, refresh: Double): List<Long> =
        due.map { ((floor(it / refresh + 0.5) - 0.8) * refresh).toLong() }

    /** The refresh a picture that is handed over [at] is shown with. */
    private fun refreshOf(at: Long, refresh: Double): Long = floor(at / refresh + 1.3).toLong()

    private fun List<Long>.spaced(refresh: Double): List<Long?> = PictureSpacing().let { spacing -> map { spacing.place(it, refresh.toLong()) } }

    /** A picture every [every], from [start] on. */
    private fun evenly(pictures: Int, every: Double, start: Double) = List(pictures) { start + it * every }

    /** Two pictures out of each interlaced one, the second [apart] after the first. */
    private fun pairs(pictures: Int, every: Double, apart: Double, start: Double) =
        List(pictures) { start + (it / 2) * every + (it % 2) * apart }

    @Test
    fun `pictures that come evenly are shown when Media3 says`() {
        for (refresh in listOf(FIFTY, SIXTY_TV, SIXTY)) for (every in listOf(41.708 * MS, FIFTY * 2, SIXTY_TV * 2, FIFTY, SIXTY_TV)) {
            if (every < refresh) continue
            for (phase in 0 until 20) {
                val said = asMedia3(evenly(2_000, every, start = refresh * (10 + (phase + 0.3) / 20)), refresh)
                assertWithMessage("every $every on $refresh").that(said.spaced(refresh)).isEqualTo(said)
            }
        }
    }

    @Test
    fun `both pictures made from an interlaced one are shown, however close together they come`() {
        // The first line is what the Amlogic decoder of a Chromecast with Google TV does to a European channel.
        val cases = listOf(
            Triple(40 * MS, 16 * MS, FIFTY),
            Triple(40 * MS, 16 * MS, SIXTY),
            Triple(33.367 * MS, 16 * MS, SIXTY_TV),
            Triple(33.367 * MS, 8 * MS, SIXTY_TV),
            Triple(33.367 * MS, 0 * MS, SIXTY_TV),
        )
        for ((every, apart, refresh) in cases) {
            var lostByMedia3 = 0
            for (phase in 0 until 40) {
                val said = asMedia3(pairs(600, every, apart, start = refresh * (10 + phase / 40.0)), refresh)
                lostByMedia3 += said.size - said.distinct().size
                val placed = said.spaced(refresh)
                assertThat(placed).doesNotContain(null)
                assertThat(placed.map { refreshOf(it!!, refresh) }).containsNoDuplicates()
                said.zip(placed) { was, now -> assertThat(now!! - was).isAtMost(refresh.toLong()) }
            }
            if (refresh != SIXTY || every < 34 * MS) assertWithMessage("$every, $apart apart on $refresh").that(lostByMedia3).isGreaterThan(0)
        }
    }

    @Test
    fun `of more pictures than the screen can show only the surplus is left out, and none comes late`() {
        val said = asMedia3(evenly(6_000, SIXTY, start = 10 * FIFTY), FIFTY)
        val placed = said.spaced(FIFTY)
        // A hundred seconds: 6,000 pictures, 5,000 refreshes.
        assertThat(placed.count { it != null }.toDouble()).isWithin(2.0).of(5_000.0)
        assertThat(placed.filterNotNull().map { refreshOf(it, FIFTY) }).containsNoDuplicates()
        said.zip(placed) { was, now -> if (now != null) assertThat(now - was).isAtMost(FIFTY.toLong()) }
    }

    @Test
    fun `a screen a little slower than the device says, and pictures that waver, add up to nothing in an hour`() {
        val pictures = 60 * 3_600
        // They waver around the moment halfway between two refreshes, where the nearest one keeps changing.
        val due = List(pictures) { (10.5 + it) * SIXTY_TV + 3 * MS * sin(it / 37.0) }
        val said = asMedia3(due, SIXTY_TV)
        val spacing = PictureSpacing()
        val placed = said.map { spacing.place(it, SIXTY.toLong()) }
        assertThat(placed.count { it == null }).isEqualTo(0)
        assertThat(placed.filterNotNull().map { refreshOf(it, SIXTY_TV) }).containsNoDuplicates()
        said.zip(placed) { was, now -> assertThat(now!! - was).isAtMost(SIXTY.toLong()) }
        // Without this, some of them would have been left out.
        assertThat(said.distinct().size).isLessThan(pictures)
    }

    @Test
    fun `the first picture after a jump is shown at once`() {
        val spacing = PictureSpacing()
        assertThat(spacing.place(1_000 * 1_000_000L, FIFTY.toLong())).isEqualTo(1_000 * 1_000_000L)
        assertThat(spacing.place(940 * 1_000_000L, FIFTY.toLong())).isEqualTo(940 * 1_000_000L)
        spacing.startAfresh()
        assertThat(spacing.place(935 * 1_000_000L, FIFTY.toLong())).isEqualTo(935 * 1_000_000L)
    }

    @Test
    fun `on another surface, where Media3 wants a picture at once, no more than one is lost`() {
        val spacing = PictureSpacing()
        val refresh = FIFTY.toLong()
        val now = 1_000 * 1_000_000L
        // The old surface got its pictures a little ahead of time. The new one wants the next picture now.
        for (ahead in 0 until 80) {
            spacing.startAfresh()
            spacing.place(now + ahead * 1_000_000L, refresh)
            val first = List(2) { spacing.place(now + it, refresh) }
            assertWithMessage("$ahead ms ahead").that(first.count { it == null }).isAtMost(1)
            assertThat(first.filterNotNull().first() - now).isAtMost(refresh)
        }
    }

    @Test
    fun `if the device doesn't say how often it refreshes, everything is as Media3 does it`() {
        val spacing = PictureSpacing()
        assertThat(listOf(5L, 5L, 25L, 45L, 45L).map { spacing.place(it, 0) }).isEqualTo(listOf(5L, null, 25L, 45L, null))
    }

    @Test
    fun `the refresh rate is asked for again now and then, and an impossible one counts as unknown`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val display = shadowOf(context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY))
        var now = 0L
        val screen = ScreenRefresh(context) { now }
        fun after(rate: Float): Long {
            display.setRefreshRate(rate)
            now += 1_000_000_000L
            return screen.nanos()
        }
        assertThat(after(50f)).isEqualTo(20_000_000L)
        assertThat(after(23.976f)).isIn(41_708_000L..41_709_000L)
        assertThat(after(1f)).isEqualTo(0L)
        assertThat(after(0f)).isEqualTo(0L)
        assertThat(after(60f)).isEqualTo(16_666_666L)
        display.setRefreshRate(50f)
        assertWithMessage("within the same second").that(screen.nanos()).isEqualTo(16_666_666L)
    }

    @Test
    fun `the video renderer hands the pictures over like that and tells their pace`() {
        val done = mutableListOf<String>()
        val codec = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(MediaCodecAdapter::class.java)) { _, method, arguments ->
            if (method.name == "releaseOutputBuffer") done += "${arguments[0]} ${arguments[1]}"
            null
        } as MediaCodecAdapter
        val context = ApplicationProvider.getApplicationContext<Context>()
        val refresh = ScreenRefresh(context).nanos()
        assertThat(refresh).isEqualTo(16_666_666L)
        val start = System.nanoTime()
        val pace = PicturePace { start + 10 * refresh }
        val renderer = object : OrderedVideoRenderer(
            context, { _ -> error("no decoder here") }, MediaCodecSelector.DEFAULT, Handler(Looper.getMainLooper()), object : VideoRendererEventListener {}, 0,
            DecoderOrder(DecoderPreference.AUTO), pace,
        ) {
            fun hand(index: Int, at: Long) = renderOutputBufferV21(codec, index, 0, at)
        }
        renderer.hand(0, start)
        renderer.hand(1, start)
        renderer.hand(2, start)
        renderer.hand(3, start + 2 * refresh)
        assertThat(done).containsExactly("0 $start", "1 ${start + refresh}", "2 false", "3 ${start + 2 * refresh}").inOrder()
        assertThat(pace.lately().perSecond).isWithin(0.1f).of(60f)
    }

    private companion object {
        const val MS = 1_000_000.0
        const val FIFTY = 20 * MS
        const val SIXTY = 1e9 / 60
        const val SIXTY_TV = 1_001e9 / 60_000
    }
}
