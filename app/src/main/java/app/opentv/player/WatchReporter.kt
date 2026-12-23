/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.util.Log
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Something that happened to a film or an episode. */
data class WatchEvent(
    val kind: Kind,
    /** `movie:<row id>` or `ep:<row id>`, as in [app.opentv.data.model.PlaybackPosition]. */
    val mediaKey: String,
    val profileId: Long,
    /** The same from START to STOP, and another for the next viewing. Empty for the two marks. */
    val sessionId: String = "",
    val positionMillis: Long = 0,
    val durationMillis: Long = 0,
) {
    enum class Kind {
        START, PROGRESS, PAUSE, RESUME, STOP,

        /** The viewer ticked it, or took the tick away, without playing it. */
        MARKED_WATCHED, MARKED_UNWATCHED,
    }
}

/** Something outside this app that also keeps track of what is watched: a media server, Trakt. */
fun interface WatchListener {
    /** May take its time and may fail; neither holds up the player or another listener. */
    suspend fun onWatch(event: WatchEvent)
}

/**
 * Tells every [WatchListener] what is being watched.
 *
 * Each has a queue of its own, so it hears of things in order, and a slow one delays nobody else.
 */
class WatchReporter(scope: CoroutineScope, listeners: List<WatchListener>) {

    private val queues = listeners.map { listener ->
        Channel<WatchEvent>(Channel.UNLIMITED).also { queue ->
            scope.launch {
                for (event in queue) {
                    // "Still playing" is only worth sending while there is nothing newer to say.
                    if (event.kind == WatchEvent.Kind.PROGRESS && !queue.isEmpty) continue
                    try {
                        listener.onWatch(event)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The class only: a message may have an address in it.
                        Log.w("WatchReporter", "${event.kind} not passed on: ${e.javaClass.simpleName}")
                    }
                }
            }
        }
    }

    private fun send(event: WatchEvent) = queues.forEach { it.trySend(event) }

    /** The viewer marked something watched, or not watched, by hand. */
    fun marked(mediaKey: String, profileId: Long, watched: Boolean) = send(
        WatchEvent(
            if (watched) WatchEvent.Kind.MARKED_WATCHED else WatchEvent.Kind.MARKED_UNWATCHED,
            mediaKey,
            profileId,
        ),
    )

    fun viewing(mediaKey: String, profileId: Long) = Viewing(mediaKey, profileId)

    /**
     * One title in the film player. The player says how things stand as often as it likes, and this
     * works out what is news. Call it from one thread.
     */
    inner class Viewing internal constructor(private val mediaKey: String, private val profileId: Long) {
        private var phase = Phase.IDLE
        private var toldAt = 0L
        private var lastPosition = 0L
        private var lastDuration = 0L

        /** What this viewing goes by. After a stop there is a new one. */
        var sessionId: String = newId()
            private set

        /**
         * [id] is what a server calls this viewing, if it has a name of its own for it. It does once it
         * converts the title, which can begin half-way: to the server that is another viewing.
         */
        fun goesBy(id: String?) {
            if (id == null || id == sessionId) return
            stop(lastPosition, lastDuration)
            sessionId = id
        }

        /** Where the title is now. Not to be called while it is loading: that is neither playing nor paused. */
        fun update(playing: Boolean, positionMillis: Long, durationMillis: Long, nowMillis: Long) {
            if (positionMillis > 0) lastPosition = positionMillis
            if (durationMillis > 0) lastDuration = durationMillis
            val next = if (playing) Phase.PLAYING else Phase.PAUSED
            val kind = when {
                phase == Phase.IDLE -> if (playing) WatchEvent.Kind.START else return
                next != phase -> if (playing) WatchEvent.Kind.RESUME else WatchEvent.Kind.PAUSE
                playing && nowMillis - toldAt >= PROGRESS_EVERY_MILLIS -> WatchEvent.Kind.PROGRESS
                else -> return
            }
            phase = next
            toldAt = nowMillis
            send(WatchEvent(kind, mediaKey, profileId, sessionId, positionMillis, durationMillis))
        }

        /**
         * The viewer left, or it came to its end. Does nothing if it had not started. A player that
         * has been stopped already says it is at zero; where it last was is passed on instead.
         */
        fun stop(positionMillis: Long, durationMillis: Long) {
            if (phase == Phase.IDLE) return
            phase = Phase.IDLE
            send(
                WatchEvent(
                    WatchEvent.Kind.STOP, mediaKey, profileId, sessionId,
                    positionMillis.takeIf { it > 0 } ?: lastPosition,
                    durationMillis.takeIf { it > 0 } ?: lastDuration,
                ),
            )
            sessionId = newId()
        }
    }

    private enum class Phase { IDLE, PLAYING, PAUSED }

    private companion object {
        const val PROGRESS_EVERY_MILLIS = 10_000L

        fun newId(): String = UUID.randomUUID().toString()
    }
}
