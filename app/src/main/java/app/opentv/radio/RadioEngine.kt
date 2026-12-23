/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Recording
import app.opentv.player.PlayerController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

// What [RadioSession] is built on. Interfaces, so that its rules can be tested without a player, a
// provider or an Android device.

/** Turns one stream at a time into sound. */
interface RadioEngine {
    interface Listener {
        /** Nothing to be heard for want of data: at the start, or because the stream has stalled. */
        fun onWaiting()

        /** There is sound, or there would be if it weren't paused. */
        fun onHeard()

        /**
         * The stream is over: refused, broken off or ended by the provider.
         *
         * @param hopeless opening it again would only end the same way.
         */
        fun onDropped(message: String, hopeless: Boolean)

        /** The song the stream says is playing; null when it says nothing useful. */
        fun onSong(song: String?)

        /** The headphones were pulled out, and the engine has paused so that the room doesn't hear it. */
        fun onUnplugged()
    }

    var listener: Listener?

    fun open(stream: PlayerController.Request)

    /** Silence, with the connection kept. */
    fun pause()
    fun resume()

    /** Gives the connection back. The engine can be opened again afterwards. */
    fun close()

    /** 1 is as loud as the device is set to. */
    fun setVolume(volume: Float)
    fun release()
}

/** The right to make sound, which every app on the device has to share. */
interface RadioFocus {
    enum class Change {
        GAINED,

        /** For good: another app plays now. */
        LOST,

        /** For a while: a call, an alarm, spoken directions. */
        INTERRUPTED,

        /** Something short is being said over us. */
        QUIETER,
    }

    var onChange: (Change) -> Unit

    /** False when it can't be had now, during a call for one. */
    fun request(): Boolean
    fun release()
}

/** What the radio needs from the rest of the app. */
interface RadioHost {
    /** Ends whatever picture is playing, the guide's preview included. */
    fun stopVideo()

    /** The address [copy] of a station plays from now. Some providers mint a new one for every listen. */
    suspend fun streamOf(copy: Channel, name: String): PlayerController.Request

    /** Whether [station] waits for the parental PIN. */
    fun needsPin(station: RadioStation): Boolean

    /** [station] is being opened, in place of [before] when something was on. */
    fun tuned(station: RadioStation, before: RadioStation?)

    /** What the guide has on [station] now and next. */
    suspend fun nowNext(station: RadioStation): Pair<Programme?, Programme?>

    /** Sound is about to start: the app has to go on running when another one is in front. */
    fun keepRunning()

    /** Whether there is something to do soon, even if the device would rather sleep. */
    fun stayAwake(on: Boolean)

    /** When the sleep timer goes off, in epoch millis; null while it isn't set. */
    val sleepAt: StateFlow<Long?>

    /** The sleep timer has done its work. */
    fun sleepOver()

    /** What is being recorded right now. */
    val recordings: Flow<List<Recording>>

    /** Whether [recording] would be lost to listening to [copy]: most accounts allow one connection. */
    suspend fun cutsShort(recording: Recording, copy: Channel): Boolean
}
