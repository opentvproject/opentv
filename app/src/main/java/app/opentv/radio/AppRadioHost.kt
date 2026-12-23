/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import android.annotation.SuppressLint
import android.content.Context
import android.os.PowerManager
import app.opentv.core.ServiceLocator
import app.opentv.core.SleepTimer
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Recording
import app.opentv.player.PlayerController
import app.opentv.player.liveRequest
import app.opentv.recording.RecordingGuard
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/** The app around the radio. */
internal class AppRadioHost(
    private val context: Context,
    private val graph: ServiceLocator.Graph,
) : RadioHost {
    private val settings get() = graph.settings

    // The player keeps the device awake while it plays, but there are gaps the radio has to stay awake
    // through as well: waiting to try a lost station again, and the minute before a paused one's stream
    // is closed. Asleep, that minute would never pass and the provider's connection would stay taken.
    private val wakeLock by lazy {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenTV:radio")
            .apply { setReferenceCounted(false) }
    }

    override fun stopVideo() = graph.stopLiveVideo()

    override suspend fun streamOf(copy: Channel, name: String): PlayerController.Request {
        // Read again rather than taken from the list: the provider's address may have changed since.
        val channel = graph.catalogRepository.channel(copy.id) ?: copy
        return graph.catalogRepository.liveRequest(channel, graph.sourceRepository.byId(channel.sourceId), title = name)
    }

    override fun needsPin(station: RadioStation): Boolean = settings.needsPin(station.channel)

    override fun tuned(station: RadioStation, before: RadioStation?) {
        settings.noteTuned(station.id)
        // "Last channel" is where Live TV comes back to. It follows the radio only if the radio was
        // opened from there, so that listening from the Radio page never moves the guide.
        if (before?.copies?.any { it.id == settings.lastChannelId } == true) settings.lastChannelId = station.id
    }

    override suspend fun nowNext(station: RadioStation): Pair<Programme?, Programme?> =
        graph.epgRepository.nowNext(station.guideIds, System.currentTimeMillis())

    override fun keepRunning() = RadioService.start(context)

    @SuppressLint("WakelockTimeout") // As long as somebody is listening; RadioSession lets go of it.
    override fun stayAwake(on: Boolean) {
        if (on) wakeLock.acquire() else if (wakeLock.isHeld) wakeLock.release()
    }

    override val sleepAt: StateFlow<Long?> = SleepTimer.deadline

    override fun sleepOver() = SleepTimer.clear()

    override val recordings: Flow<List<Recording>> get() = graph.recordingRepository.observeActive()

    override suspend fun cutsShort(recording: Recording, copy: Channel): Boolean =
        RecordingGuard(setOf(recording.sourceId), graph.sourceRepository.observeAll().first())
            .cutShortBy(copy.sourceId).isNotEmpty()
}
