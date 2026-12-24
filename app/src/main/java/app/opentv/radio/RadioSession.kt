/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import androidx.compose.runtime.Immutable
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.player.SoundFocus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class RadioPhase {
    /** Opening the station, or getting it back after it fell away. */
    CONNECTING,
    PLAYING,
    PAUSED,

    /** Silent for a call or an alarm, and going on by itself afterwards. */
    INTERRUPTED,

    /** Given up, for the reason in [RadioState.message]. */
    FAILED,
}

/** The radio as the screens, the notification and the lock screen show it. */
@Immutable
data class RadioState(
    val station: RadioStation,
    val phase: RadioPhase,
    /** What the station itself says is playing. */
    val song: String? = null,
    /** What the guide says is on, and what comes after. */
    val now: Programme? = null,
    val next: Programme? = null,
    val message: String? = null,
    /** Whether there is another station to go to. */
    val canStep: Boolean = false,
) {
    /** Meant to be heard, so the button to show is "pause". */
    val wantsSound: Boolean get() = phase == RadioPhase.CONNECTING || phase == RadioPhase.PLAYING
}

/**
 * The radio: which station is on, and the rules it plays by.
 *
 *  - **One connection.** Many accounts allow only one, so whatever picture is playing ends before a
 *    station opens, and the radio goes off as soon as a picture starts anywhere
 *    ([app.opentv.player.VideoStarting]) or a recording begins that needs the same connection.
 *  - **A pause holds the stream for a minute**, so a short one carries on where it left off. Then the
 *    connection goes back to the provider, and playing again opens the station afresh. A radio left
 *    paused for half an hour is off.
 *  - **Others may need the speaker.** It falls silent for a call and comes back after it; when
 *    another app starts playing it pauses.
 *  - **A station that was playing is worth waiting for.** A phone loses its network in every lift and
 *    tunnel, so a lost station is tried again for several minutes. One that never started is not:
 *    if another provider has it too, that copy gets its turn.
 *
 * It belongs to the app, not to a screen: [RadioService] keeps it going with another app in front.
 * Main thread only.
 */
class RadioSession(
    private val scope: CoroutineScope,
    private val host: RadioHost,
    private val focus: SoundFocus,
    private val newEngine: () -> RadioEngine,
    private val clock: () -> Long = System::currentTimeMillis,
) : RadioEngine.Listener {

    private val _state = MutableStateFlow<RadioState?>(null)

    /** Null while the radio is off. */
    val state: StateFlow<RadioState?> = _state.asStateFlow()

    private var engine: RadioEngine? = null

    /** What next and previous step through. */
    private var queue: List<RadioStation> = emptyList()

    /** Which of the station's copies is on. */
    private var copy = 0

    /** The stream holds one of the provider's connections. */
    private var streamOpen = false

    /** The open stream has been heard. */
    private var heard = false

    /** The station has been heard since it was chosen, over this stream or an earlier one. */
    private var everHeard = false

    /** Streams in a row that never made a sound. */
    private var silentTries = 0

    /** When streams that did play broke off, lately. */
    private val breaks = ArrayDeque<Long>()

    private var connectJob: Job? = null
    private var restJob: Job? = null
    private var guideJob: Job? = null
    private var watchJob: Job? = null

    init {
        focus.onChange = ::onFocus
    }

    /** Puts [station] on. [queue] is the list it was picked from, for next and previous. */
    fun play(station: RadioStation, queue: List<RadioStation> = emptyList()) {
        this.queue = queue
        val current = _state.value
        if (current == null || current.station.id != station.id) {
            tune(station)
        } else {
            _state.value = current.copy(station = station, canStep = canStep(station))
            resume()
        }
    }

    fun next() = step(1)

    fun previous() = step(-1)

    fun pause() {
        val phase = _state.value?.phase ?: return
        if (phase == RadioPhase.PAUSED || phase == RadioPhase.FAILED) return
        focus.release()
        rest(RadioPhase.PAUSED)
    }

    /** Goes on after a pause, or tries again after a failure. */
    fun resume() {
        val state = _state.value ?: return
        if (state.wantsSound) return
        if (!streamOpen) {
            forgetTrouble()
            open()
            return
        }
        show(if (heard) RadioPhase.PLAYING else RadioPhase.CONNECTING)
        restJob?.cancel()
        host.stayAwake(true)
        host.keepRunning()
        connectJob?.cancel()
        connectJob = scope.launch { if (speakerIsOurs()) engine?.resume() else rest(RadioPhase.PAUSED) }
    }

    fun togglePlaying() {
        if (_state.value?.wantsSound == true) pause() else resume()
    }

    /** Switches the radio off. */
    fun stop() {
        if (_state.value == null) return
        connectJob?.cancel()
        restJob?.cancel()
        guideJob?.cancel()
        watchJob?.cancel()
        engine?.release()
        engine = null
        streamOpen = false
        queue = emptyList()
        focus.release()
        host.stayAwake(false)
        _state.value = null
    }

    /** Goes round at the ends. A station behind the PIN is stepped over: nobody is asked for it here. */
    private fun step(by: Int) {
        val current = _state.value?.station ?: return
        val at = queue.indexOfFirst { it.id == current.id }
        var index = if (at < 0 && by < 0) 0 else at
        repeat(queue.size) {
            index = Math.floorMod(index + by, queue.size)
            val station = queue[index]
            if (station.id != current.id && !host.needsPin(station)) {
                // Pressed several times in a row, only the last station is worth a connection.
                tune(station, afterMillis = SETTLE_MILLIS)
                return
            }
        }
    }

    private fun copyOf(station: RadioStation): Channel = station.copies.getOrElse(copy) { station.channel }

    private fun canStep(from: RadioStation): Boolean = queue.any { it.id != from.id && !host.needsPin(it) }

    private fun tune(station: RadioStation, afterMillis: Long = 0) {
        val before = _state.value?.station
        closeStream()
        host.tuned(station, before)
        everHeard = false
        copy = 0
        forgetTrouble()
        _state.value = RadioState(station, RadioPhase.CONNECTING, canStep = canStep(station))
        open(afterMillis)
        followGuide(station)
        if (before == null) watch()
    }

    private fun forgetTrouble() {
        silentTries = 0
        breaks.clear()
    }

    private fun open(afterMillis: Long = 0) {
        val station = _state.value?.station ?: return
        restJob?.cancel()
        connectJob?.cancel()
        if (_state.value?.phase != RadioPhase.CONNECTING) show(RadioPhase.CONNECTING)
        host.stayAwake(true)
        host.keepRunning()
        connectJob = scope.launch {
            delay(afterMillis)
            if (!speakerIsOurs()) {
                rest(RadioPhase.PAUSED)
                return@launch
            }
            host.stopVideo()
            val stream = host.streamOf(copyOf(station), station.name)
            streamOpen = true
            heard = false
            val engine = engine ?: newEngine().also { engine = it; it.listener = this@RadioSession }
            engine.open(stream)
        }
    }

    /**
     * Since Android 15 only an app that is in front, or in a foreground service, may have the speaker.
     * After a long pause the service gets there only once the radio says it is playing again, so a
     * refusal isn't believed until it has been given a moment.
     */
    private suspend fun speakerIsOurs(): Boolean {
        repeat(SPEAKER_TRIES) { attempt ->
            if (attempt > 0) delay(SPEAKER_RETRY_MILLIS)
            if (focus.request()) {
                engine?.setVolume(1f)
                return true
            }
        }
        return false
    }

    /** Falls silent: holds the stream for a minute, then lets go of it, and much later switches off. */
    private fun rest(phase: RadioPhase, message: String? = null) {
        connectJob?.cancel()
        engine?.pause()
        show(phase, message)
        restJob?.cancel()
        restJob = scope.launch {
            if (streamOpen) {
                delay(HOLD_MILLIS)
                closeStream()
            }
            host.stayAwake(false)
            delay(OFF_AFTER_MILLIS)
            stop()
        }
    }

    private fun closeStream() {
        connectJob?.cancel()
        if (streamOpen) engine?.close()
        streamOpen = false
        heard = false
    }

    private fun show(phase: RadioPhase, message: String? = null) {
        _state.update { it?.copy(phase = phase, message = message) }
    }

    private fun onFocus(change: SoundFocus.Change) {
        val state = _state.value ?: return
        when (change) {
            SoundFocus.Change.GAINED -> {
                engine?.setVolume(1f)
                if (state.phase == RadioPhase.INTERRUPTED) resume()
            }
            SoundFocus.Change.LOST -> pause()
            SoundFocus.Change.INTERRUPTED -> if (state.wantsSound) rest(RadioPhase.INTERRUPTED)
            SoundFocus.Change.QUIETER -> engine?.setVolume(QUIET_VOLUME)
        }
    }

    override fun onWaiting() {
        if (_state.value?.phase == RadioPhase.PLAYING) show(RadioPhase.CONNECTING)
    }

    override fun onHeard() {
        if (!streamOpen) return
        heard = true
        everHeard = true
        silentTries = 0
        when (_state.value?.phase) {
            RadioPhase.CONNECTING -> show(RadioPhase.PLAYING)
            RadioPhase.PLAYING -> Unit
            // Paused while it was still opening, and the player has set itself going since: it does when
            // it finds that a stream is of another kind than its address says.
            else -> engine?.pause()
        }
    }

    override fun onSong(song: String?) {
        _state.update { it?.copy(song = song) }
    }

    override fun onUnplugged() = pause()

    override fun onDropped(message: String, hopeless: Boolean) {
        val state = _state.value ?: return
        val hadPlayed = heard
        closeStream()
        // Nobody is listening: playing again opens it afresh.
        if (!state.wantsSound) return
        val wait = if (hadPlayed) waitAfterBreak() else waitAfterSilence(state.station, hopeless)
        if (wait == null) giveUp(message) else open(wait)
    }

    /**
     * Some panels close a live stream every half minute and expect to be asked again, so one that
     * played and stopped is reopened at once. If it keeps breaking off sooner than that, another
     * device is probably fighting for the account's one connection, and somebody has to give in.
     */
    private fun waitAfterBreak(): Long? {
        val now = clock()
        breaks.addLast(now)
        while (breaks.first() < now - BREAKS_WITHIN_MILLIS) breaks.removeFirst()
        return if (breaks.size > MAX_BREAKS) null else 0L
    }

    private fun waitAfterSilence(station: RadioStation, hopeless: Boolean): Long? {
        val tries = silentTries++
        if (everHeard) return PATIENT_WAITS_MILLIS.getOrNull(tries)
        if (!hopeless && tries < FIRST_TRIES) return FIRST_WAIT_MILLIS
        if (++copy >= station.copies.size) return null
        silentTries = 0
        return 0L
    }

    private fun giveUp(message: String) {
        copy = 0
        focus.release()
        rest(RadioPhase.FAILED, message)
    }

    private fun followGuide(station: RadioStation) {
        guideJob?.cancel()
        if (station.guideIds.isEmpty()) return
        guideJob = scope.launch {
            while (true) {
                val (now, next) = host.nowNext(station)
                _state.update { it?.copy(now = now, next = next) }
                val changesAt = now?.endUtcMillis ?: next?.startUtcMillis ?: Long.MAX_VALUE
                delay((changesAt - clock()).coerceIn(GUIDE_MIN_WAIT_MILLIS, GUIDE_MAX_WAIT_MILLIS))
            }
        }
    }

    /** Runs for as long as the radio is on: the sleep timer, and recordings that need the connection. */
    private fun watch() {
        watchJob?.cancel()
        watchJob = scope.launch {
            launch {
                host.sleepAt.collectLatest { at ->
                    if (at == null) return@collectLatest
                    // A timer that ran out while nothing was playing has nothing left to end.
                    if (at > clock()) {
                        delay(at - clock())
                        stop()
                    }
                    host.sleepOver()
                }
            }
            launch {
                // The viewer was asked about recordings that were running already, so only a new one counts.
                var known: Set<Long>? = null
                host.recordings.collect { running ->
                    val begun = known?.let { before -> running.filter { it.id !in before } }.orEmpty()
                    known = running.mapTo(HashSet()) { it.id }
                    val copy = _state.value?.station?.let(::copyOf) ?: return@collect
                    if (begun.any { host.cutsShort(it, copy) }) stop()
                }
            }
        }
    }

    internal companion object {
        const val HOLD_MILLIS = 60_000L
        const val OFF_AFTER_MILLIS = 30 * 60_000L

        const val SETTLE_MILLIS = 400L

        const val SPEAKER_TRIES = 3
        const val SPEAKER_RETRY_MILLIS = 300L
        const val QUIET_VOLUME = 0.2f

        /** A station that never started gets as many tries as a television channel does. */
        const val FIRST_TRIES = 2
        const val FIRST_WAIT_MILLIS = 1_500L

        /** One that did play is waited for some ten minutes, less and less often. */
        val PATIENT_WAITS_MILLIS: List<Long> =
            listOf(1_500L, 3_000L, 5_000L, 10_000L, 20_000L, 40_000L) + List(8) { 60_000L }

        const val MAX_BREAKS = 8
        const val BREAKS_WITHIN_MILLIS = 3 * 60_000L

        const val GUIDE_MIN_WAIT_MILLIS = 1_000L

        /** A guide refresh can bring news in the middle of a programme. */
        const val GUIDE_MAX_WAIT_MILLIS = 15 * 60_000L
    }
}
