/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.app.Application
import android.os.Looper
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import app.opentv.core.DecoderPreference
import com.google.common.truth.Truth.assertThat
import java.lang.reflect.Proxy
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Moving the sound and the subtitles: which way each goes, and what must not change with it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PlayerTuningTest {

    private val tuning = PlayerTuning()

    /** An audio output or renderer that answers the calls named and nothing else. */
    private inline fun <reified T : Any> stub(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            answer(method.name, args ?: emptyArray())
        } as T

    @Test
    fun `a later sound shows the picture sooner`() {
        val sink = DelayedAudioSink(stub { name, _ -> if (name == "getCurrentPositionUs") 10_000_000L else null }, tuning)

        assertThat(sink.getCurrentPositionUs(false)).isEqualTo(10_000_000L)

        // The words heard now are the ones at 10 s; the frame on screen is the one at 10.2 s, so
        // each word is heard 0.2 s after its frame.
        tuning.audioDelayMillis = 200
        assertThat(sink.getCurrentPositionUs(false)).isEqualTo(10_200_000L)

        tuning.audioDelayMillis = -200
        assertThat(sink.getCurrentPositionUs(false)).isEqualTo(9_800_000L)
    }

    @Test
    fun `an output that has not started yet still says so`() {
        val sink = DelayedAudioSink(stub { _, _ -> AudioSink.CURRENT_POSITION_NOT_SET }, tuning)
        tuning.audioDelayMillis = 500

        assertThat(sink.getCurrentPositionUs(false)).isEqualTo(AudioSink.CURRENT_POSITION_NOT_SET)
    }

    @Test
    fun `later subtitles are drawn as if it were earlier`() {
        val drawnAt = mutableListOf<Long>()
        val renderer = ShiftedTextRenderer(
            stub { name, args -> if (name == "render") { drawnAt += args[0] as Long }; null },
            tuning,
        )

        renderer.render(60_000_000L, 0)
        tuning.subtitleDelayMillis = 1_500
        renderer.render(60_000_000L, 0)
        tuning.subtitleDelayMillis = -1_500
        renderer.render(60_000_000L, 0)

        assertThat(drawnAt).containsExactly(60_000_000L, 58_500_000L, 61_500_000L).inOrder()
    }

    @Test
    fun `subtitles never hold back the end of a film`() {
        // One that still has lines to read. Media3 reads each only a second before it is due.
        val renderer = ShiftedTextRenderer(stub { name, _ -> if (name in listOf("isEnded", "hasReadStreamToEnd")) false else null }, tuning)

        assertThat(renderer.isEnded()).isTrue()
    }

    @Test
    fun `steps stop at the limit either way`() {
        fun audio(from: Int, steps: Int) =
            PlayerTuning.stepped(from, steps, PlayerTuning.AUDIO_STEP_MILLIS, PlayerTuning.AUDIO_LIMIT_MILLIS)

        assertThat(audio(0, 1)).isEqualTo(50)
        assertThat(audio(0, -3)).isEqualTo(-150)
        assertThat(audio(2_980, 4)).isEqualTo(3_000)
        assertThat(audio(-3_000, -1)).isEqualTo(-3_000)
    }

    @Test
    fun `the player's own subtitle renderer is wrapped and nothing else is lost`() {
        val context = RuntimeEnvironment.getApplication()
        fun build(factory: DefaultRenderersFactory): List<Renderer> = factory.createRenderers(
            android.os.Handler(Looper.getMainLooper()),
            stub { _, _ -> null },
            stub { _, _ -> null },
            stub { _, _ -> null },
            stub { _, _ -> null },
        ).toList()

        val ordinary = build(DefaultRenderersFactory(context))
        val tunable = build(TunableRenderersFactory(context, tuning, DecoderOrder(DecoderPreference.AUTO)))

        assertThat(tunable.map { it.trackType }).isEqualTo(ordinary.map { it.trackType })
        assertThat(tunable.map { it.name }).isEqualTo(ordinary.map { it.name })
        assertThat(tunable.count { it is ShiftedTextRenderer }).isEqualTo(1)
    }
}
