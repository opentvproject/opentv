/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.content.Context
import app.opentv.core.AppSettings
import app.opentv.diagnostics.StreamHealthRecorder
import app.opentv.diagnostics.StreamSession
import java.util.EnumSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Owns live playback across the guide and full-screen destinations.
 *
 * The guide and player used to own separate ExoPlayer instances. Navigating between them stopped
 * one stream and opened the same URL again in the other, producing a visible reload. This session
 * keeps one controller alive and lets each destination attach its own PlayerView to the existing
 * player. An explicit, short handoff window preserves playback while Navigation Compose swaps the
 * destinations. Foreground TV settings can keep an audible preview until the guide returns.
 */
class LivePlaybackSession(
    context: Context,
    httpClient: OkHttpClient,
    settings: AppSettings,
    sound: SoundKeeper,
    /** Where finished viewing sessions go for the playback diagnostics. */
    onSessionFinished: (StreamSession) -> Unit,
) {
    enum class Surface { GUIDE, PLAYER, SETTINGS, MULTIVIEW }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val attachedSurfaces = EnumSet.noneOf(Surface::class.java)
    private var pendingHandoff: Surface? = null
    private var offeredChannel: Long? = null
    private var handoffExpiryJob: Job? = null
    private var previewSound = settings.guidePreviewSound.value

    /** Watches what the shared player does and keeps the record the diagnostics are built from. */
    val recorder = StreamHealthRecorder(context.applicationContext, scope, onSessionFinished)

    val controller = PlayerController(
        context = context,
        scope = scope,
        httpClient = httpClient,
        sound = sound,
        subtitlesEnabled = settings.subtitlesEnabled.value,
        dvr = settings.livePauseEnabled.value,
        diagnostics = recorder,
    )

    init {
        // The preview-sound setting can change while the guide is on screen.
        scope.launch { settings.guidePreviewSound.collect { previewSound = it; applyVolume() } }
    }

    fun attach(surface: Surface) {
        // Said now because a stream carried over from the guide is never "played" again below.
        if (surface == Surface.PLAYER) VideoStarting.announce()
        attachedSurfaces += surface
        applyVolume()
        // For the same reason: another app may have taken the sound from the preview.
        if (surface == Surface.PLAYER) controller.askForSound()
        if (pendingHandoff == surface) {
            pendingHandoff = null
            offeredChannel = null
            handoffExpiryJob?.cancel()
            handoffExpiryJob = null
        }
    }

    fun detach(surface: Surface) {
        attachedSurfaces -= surface
        applyVolume()
        if (attachedSurfaces.isNotEmpty()) return

        // If navigation is between the two live surfaces, the destination gets a brief chance to
        // attach. All other departures stop synchronously so audio cannot leak into another tab.
        if (pendingHandoff == null) stop()
    }

    fun offerToMultiview(channelId: Long) {
        if (Surface.PLAYER !in attachedSurfaces || controller.reusableLiveChannel() != channelId) {
            stop()
            return
        }
        prepareHandoff(Surface.MULTIVIEW)
        offeredChannel = channelId
    }

    /** Claim only a deliberate handoff from full screen, never a coincidentally running preview. */
    fun takeForMultiview(ids: List<Long>): Long? {
        val id = controller.reusableLiveChannel()
        if (pendingHandoff != Surface.MULTIVIEW || id == null || id != offeredChannel || id !in ids) {
            stop()
            return null
        }
        attach(Surface.MULTIVIEW)
        controller.disableText()
        return id
    }

    /** Called before navigating, while the guide still owns its player. Never start a new stream. */
    fun keepGuideAudio(): Boolean {
        if (Surface.GUIDE !in attachedSurfaces || !previewSound || controller.player.currentMediaItem == null) return false
        attach(Surface.SETTINGS)
        return true
    }

    fun endSettingsAudio(returning: Boolean = false) {
        if (Surface.SETTINGS !in attachedSurfaces) return
        if (returning && Surface.GUIDE !in attachedSurfaces) prepareHandoff(Surface.GUIDE)
        detach(Surface.SETTINGS)
    }

    private var backedOutOfPlayer = false

    /** The viewer left full screen with Back; the guide reads this once, when it opens. (#108) */
    fun noteBackedOutOfPlayer() {
        backedOutOfPlayer = true
    }

    /** Whether the guide was reached by Back from full screen, clearing it for next time. */
    fun consumeBackedOutOfPlayer(): Boolean = backedOutOfPlayer.also { backedOutOfPlayer = false }

    fun prepareHandoff(target: Surface) {
        offeredChannel = null
        pendingHandoff = target
        handoffExpiryJob?.cancel()
        handoffExpiryJob = scope.launch {
            delay(HANDOFF_TIMEOUT_MILLIS)
            if (pendingHandoff == target) {
                pendingHandoff = null
                offeredChannel = null
                handoffExpiryJob = null
                if (attachedSurfaces.isEmpty()) stop() else applyVolume()
            }
        }
    }

    /** Returns true when the current media item and buffer were reused without a new prepare. */
    fun play(
        request: PlayerController.Request,
        debounce: Boolean,
        debounceMillis: Long? = null,
    ): Boolean {
        if (controller.canReuse(request)) {
            // Chosen again, it goes on if it had been paused.
            if (controller.isPaused) controller.setPaused(false)
            return true
        }
        controller.play(request, debounce = debounce, debounceMillis = debounceMillis)
        return false
    }

    /**
     * Full screen always has sound; the guide's preview has it only when the setting says so.
     *
     * Decided here, from which surfaces are attached, rather than by each screen writing the
     * volume itself: the guide and the player overlap while one hands over to the other, and
     * whichever wrote last used to win, which could leave full screen silent.
     */
    private fun applyVolume() {
        // Multiview owns audio focus and pinning, even as the old player view detaches.
        if (Surface.MULTIVIEW in attachedSurfaces && Surface.PLAYER !in attachedSurfaces) return
        // A destination that has not attached yet cannot enable sound on a muted preview.
        controller.audible = Surface.PLAYER in attachedSurfaces || previewSound
    }

    fun stop() {
        attachedSurfaces -= Surface.SETTINGS
        attachedSurfaces -= Surface.MULTIVIEW
        offeredChannel = null
        pendingHandoff = null
        handoffExpiryJob?.cancel()
        handoffExpiryJob = null
        controller.stop()
    }

    private companion object {
        const val HANDOFF_TIMEOUT_MILLIS = 1_500L
    }
}
