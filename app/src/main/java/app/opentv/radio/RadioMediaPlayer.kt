/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * The radio as Android's media controls see it: the notification, the lock screen, headsets and cars.
 *
 * Not the player that makes the sound. That one is closed and reopened behind the scenes (after a
 * minute's pause, or when the network drops) and knows nothing of other stations, while the controls
 * should show one steady radio with a next and a previous. It never gives out the stream's address,
 * which holds the account's login.
 */
@OptIn(UnstableApi::class)
internal class RadioMediaPlayer(private val radio: RadioSession) : SimpleBasePlayer(Looper.getMainLooper()) {
    private var shown: RadioState? = null
    private var artwork: ByteArray? = null

    fun show(state: RadioState?, artwork: ByteArray?) {
        shown = state
        this.artwork = artwork
        invalidateState()
    }

    override fun getState(): State {
        val on = shown ?: return State.Builder().setAvailableCommands(commands(canStep = false)).build()
        return State.Builder()
            .setAvailableCommands(commands(on.canStep))
            .setAudioAttributes(MUSIC)
            .setPlaylist(listOf(itemFor(on)))
            // Never idle while the radio is on, or the controls would vanish during a pause. A radio
            // waiting for a call to end still counts as playing, which keeps the app running meanwhile.
            .setPlaybackState(if (on.phase == RadioPhase.CONNECTING) Player.STATE_BUFFERING else Player.STATE_READY)
            .setPlayWhenReady(
                on.wantsSound || on.phase == RadioPhase.INTERRUPTED,
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            )
            .setPlaybackSuppressionReason(
                if (on.phase == RadioPhase.INTERRUPTED) Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                else Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            )
            .build()
    }

    private fun itemFor(on: RadioState): MediaItemData {
        val name = on.station.name
        val playing = on.song ?: on.now?.title
        val metadata = MediaMetadata.Builder()
            .setTitle(playing ?: name)
            .setArtist(on.message ?: name.takeIf { playing != null })
            .setStation(name)
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .apply { artwork?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) } }
            .build()
        return MediaItemData.Builder(/* uid = */ on.station.id)
            .setMediaItem(MediaItem.Builder().setMediaId(on.station.id.toString()).setMediaMetadata(metadata).build())
            .setLiveConfiguration(MediaItem.LiveConfiguration.UNSET)
            .setIsDynamic(true)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) radio.resume() else radio.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> radio.next()
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> radio.previous()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        radio.stop()
        return Futures.immediateVoidFuture()
    }

    /** The radio outlives this view of it. */
    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

    private fun commands(canStep: Boolean): Player.Commands =
        Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_STOP,
                Player.COMMAND_RELEASE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            )
            .addIf(Player.COMMAND_SEEK_TO_NEXT, canStep)
            .addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, canStep)
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, canStep)
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, canStep)
            .build()

    private companion object {
        val MUSIC: AudioAttributes =
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    }
}
