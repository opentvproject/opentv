/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.app.Application
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.os.Looper
import android.view.Surface
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.ChannelDecoder
import app.opentv.core.DecoderPreference
import app.opentv.data.model.Channel
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.trakt.forgetOtherTests
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList

/** A box that gets one channel wrong with its hardware decoder and the next one with the other (#156). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChannelDecoderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = AppSettings.get(context)

    @Before
    fun setUp() {
        forgetOtherTests()
        // Media3 looks up only once what a device has, and other tests have none of it.
        MediaCodecUtil.clearDecoderInfoCache()
    }

    @After
    fun tearDown() {
        settings.setDecoderPreference(DecoderPreference.AUTO)
        for (channel in listOf(news, newsAgain, elsewhere)) settings.setDecoderFor(channel, null)
        MediaCodecUtil.clearDecoderInfoCache()
        forgetOtherTests()
    }

    private fun channel(id: Long, source: Long, stream: String) = Channel(
        id = id, sourceId = source, streamId = stream, name = "News", categoryId = "n", logoUrl = null, epgChannelId = null,
        number = 1, streamUrl = "http://127.0.0.1/$stream", sortIndex = 1,
    )
    private val news = channel(1, source = 1, stream = "http://example.com/a|user-agent=x")
    private val newsAgain = channel(2, source = 1, stream = "102")
    private val elsewhere = channel(3, source = 2, stream = "102")

    // ---- What is kept ------------------------------------------------------------------------

    @Test
    fun `each copy of a channel has its own, and it is still there the next time`() {
        assertThat(settings.decoderFor(news)).isNull()
        settings.setDecoderFor(news, ChannelDecoder.SOFTWARE)
        settings.setDecoderFor(newsAgain, ChannelDecoder.HARDWARE)
        // The app is started again.
        forgetOtherTests()
        assertThat(settings.decoderFor(news)).isEqualTo(ChannelDecoder.SOFTWARE)
        assertThat(settings.decoderFor(newsAgain)).isEqualTo(ChannelDecoder.HARDWARE)
        assertThat(settings.decoderFor(elsewhere)).isNull()
        settings.setDecoderFor(news, ChannelDecoder.HARDWARE)
        assertThat(settings.decoderFor(news)).isEqualTo(ChannelDecoder.HARDWARE)
        settings.setDecoderFor(news, null)
        assertThat(settings.decoderFor(news)).isNull()
        assertThat(settings.decoderFor(newsAgain)).isEqualTo(ChannelDecoder.HARDWARE)
    }

    @Test
    fun `it moves with its provider in a backup`() {
        assertThat(AppSettings.SOURCE_SCOPED_SET_KEYS).contains("channel_decoders")
    }

    @Test
    fun audioOverrideDoesNotForceVideoFallback() {
        val automatic = order(DecoderPreference.AUTO, null)
        assertThat(automatic.audioFallsBack).isFalse()
        automatic.forAudio = ChannelDecoder.SOFTWARE
        assertThat(automatic.first("audio/mp4a-latm")).isEqualTo("c2.android.decoder")
        assertThat(automatic.audioFallsBack).isTrue()
        assertThat(automatic.fallsBack).isFalse()
        automatic.forAudio = null
        assertThat(automatic.audioFallsBack).isFalse()
    }

    // ---- The order ---------------------------------------------------------------------------

    private fun info(name: String, mimeType: String) = MediaCodecInfo.newInstance(name, mimeType, mimeType, null, false, false, false, false, false)
    private fun order(everywhere: DecoderPreference, forChannel: ChannelDecoder?) =
        DecoderOrder(everywhere, device = { mimeType, _, _ -> listOf("OMX.maker.decoder", "c2.android.decoder", "OMX.google.decoder", "c2.maker.decoder").map { info(it, mimeType) } })
            .also { it.forChannel = forChannel }
    private fun DecoderOrder.first(mimeType: String = "video/avc", secure: Boolean = false) = getDecoderInfos(mimeType, secure, false).first().name

    @Test
    fun `without a choice it is as in the settings`() {
        val automatic = order(DecoderPreference.AUTO, null)
        assertThat(automatic.getDecoderInfos("video/avc", false, false).map { it.name })
            .containsExactly("OMX.maker.decoder", "c2.android.decoder", "OMX.google.decoder", "c2.maker.decoder").inOrder()
        assertThat(automatic.fallsBack).isFalse()
        val software = order(DecoderPreference.SOFTWARE_FIRST, null)
        assertThat(software.getDecoderInfos("video/avc", false, false).map { it.name })
            .containsExactly("c2.android.decoder", "OMX.google.decoder", "OMX.maker.decoder", "c2.maker.decoder").inOrder()
        assertThat(software.first("audio/ac3")).isEqualTo("c2.android.decoder")
        assertThat(software.fallsBack).isTrue()
    }

    @Test
    fun `a channel's own choice is about its picture, and never about what is protected`() {
        val software = order(DecoderPreference.AUTO, ChannelDecoder.SOFTWARE)
        assertThat(software.first()).isEqualTo("c2.android.decoder")
        assertThat(software.first("audio/ac3")).isEqualTo("OMX.maker.decoder")
        assertThat(software.first(secure = true)).isEqualTo("OMX.maker.decoder")
        assertThat(software.fallsBack).isTrue()
        val hardware = order(DecoderPreference.SOFTWARE_FIRST, ChannelDecoder.HARDWARE)
        assertThat(hardware.first()).isEqualTo("OMX.maker.decoder")
        assertThat(hardware.first("audio/ac3")).isEqualTo("c2.android.decoder")
    }

    // ---- In the player -----------------------------------------------------------------------

    @Test
    fun `the player changes its decoder with the channel`() {
        for (name in listOf(HARDWARE, SOFTWARE)) {
            ShadowMediaCodecList.addCodec(
                MediaCodecInfoBuilder.newBuilder().setName(name).setCapabilities(
                    MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
                        .setMediaFormat(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080))
                        .setColorFormats(intArrayOf(CodecCapabilities.COLOR_FormatYUV420Flexible))
                        .setProfileLevels(arrayOf(CodecProfileLevel().apply { profile = CodecProfileLevel.AVCProfileHigh; level = CodecProfileLevel.AVCLevel41 }))
                        .build(),
                ).build(),
            )
        }
        val clip = javaClass.classLoader!!.getResourceAsStream("cast/sample.ts")!!.use { it.readBytes() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        FakeHttpServer { Response(200, clip, mapOf("Content-Type" to "video/mp2t")) }.use { provider ->
            val controller = PlayerController(context, scope, OkHttpClient(), sound = null)
            val texture = SurfaceTexture(1)
            val surface = Surface(texture)
            controller.player.setVideoSurface(surface)
            fun plays(path: String, decoder: ChannelDecoder?, with: String) {
                val request = PlayerController.Request("${provider.url}/$path.ts", "News", "test", decoder = decoder)
                assertThat(controller.canReuse(request)).isFalse()
                controller.play(request, debounce = false)
                until("$path with $with, ${controller.state.value}") { controller.hasPlayed && controller.videoDecoder.value == with }
                assertThat(controller.canReuse(request)).isTrue()
            }
            plays("one", null, with = HARDWARE)
            plays("two", ChannelDecoder.SOFTWARE, with = SOFTWARE)
            // The same channel once more, with another choice.
            plays("two", ChannelDecoder.HARDWARE, with = HARDWARE)
            plays("two", ChannelDecoder.SOFTWARE, with = SOFTWARE)
            plays("three", null, with = HARDWARE)
            controller.release()
            surface.release()
            texture.release()
        }
        scope.cancel()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    }

    private fun until(what: String, met: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!met()) {
            assertWithMessage("Never: $what").that(System.currentTimeMillis()).isLessThan(end)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(5)
        }
    }

    private companion object {
        const val HARDWARE = "OMX.maker.avc.decoder"
        const val SOFTWARE = "c2.android.avc.decoder"
    }
}
