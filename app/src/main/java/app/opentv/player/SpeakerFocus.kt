/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.audio.AudioFocusRequestCompat
import androidx.media3.common.audio.AudioManagerCompat
import androidx.media3.common.util.UnstableApi

/**
 * Android's own arrangement for sharing the speaker ("audio focus").
 *
 * The player could look after this by itself, but only for as long as it holds a stream. The radio
 * gives its stream back during a long call, and still has to hear that the call is over. For what pictures
 * need on top of that, see [SoundKeeper].
 *
 * @param playing music or a film, as one of media3's `AUDIO_CONTENT_TYPE_` numbers.
 */
@OptIn(UnstableApi::class)
internal class SpeakerFocus(context: Context, @C.AudioContentType playing: Int) : SoundFocus {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override var onChange: (SoundFocus.Change) -> Unit = {}

    private val claim = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(playing).build(),
        )
        .setOnAudioFocusChangeListener({ change -> changeOf(change)?.let(onChange) }, Handler(Looper.getMainLooper()))
        .build()

    override fun request(): Boolean =
        AudioManagerCompat.requestAudioFocus(audio, claim) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    override fun release() {
        AudioManagerCompat.abandonAudioFocusRequest(audio, claim)
    }

    private fun changeOf(focusChange: Int): SoundFocus.Change? = when (focusChange) {
        AudioManager.AUDIOFOCUS_GAIN -> SoundFocus.Change.GAINED
        AudioManager.AUDIOFOCUS_LOSS -> SoundFocus.Change.LOST
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> SoundFocus.Change.INTERRUPTED
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> SoundFocus.Change.QUIETER
        else -> null
    }
}
