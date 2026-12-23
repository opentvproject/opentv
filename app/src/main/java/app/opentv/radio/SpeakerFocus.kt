/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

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
 * gives its stream back during a long call, and still has to hear that the call is over.
 */
@OptIn(UnstableApi::class)
internal class SpeakerFocus(context: Context) : RadioFocus {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override var onChange: (RadioFocus.Change) -> Unit = {}

    private val claim = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
        )
        .setOnAudioFocusChangeListener({ change -> changeOf(change)?.let(onChange) }, Handler(Looper.getMainLooper()))
        .build()

    override fun request(): Boolean =
        AudioManagerCompat.requestAudioFocus(audio, claim) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    override fun release() {
        AudioManagerCompat.abandonAudioFocusRequest(audio, claim)
    }

    private fun changeOf(focusChange: Int): RadioFocus.Change? = when (focusChange) {
        AudioManager.AUDIOFOCUS_GAIN -> RadioFocus.Change.GAINED
        AudioManager.AUDIOFOCUS_LOSS -> RadioFocus.Change.LOST
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> RadioFocus.Change.INTERRUPTED
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> RadioFocus.Change.QUIETER
        else -> null
    }
}
