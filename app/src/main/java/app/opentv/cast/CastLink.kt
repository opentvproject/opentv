/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import app.opentv.core.SubtitleLook
import kotlinx.coroutines.flow.StateFlow

/**
 * The line to one television, the same for [CastManager] whichever way the television wants to be
 * spoken to: Google Cast ([CastClient]) or DLNA ([DlnaClient]).
 *
 * All the suspending calls are safe to make from the main thread. State arrives on [status].
 * A link is used once: after it has ended, make a new one.
 */
interface CastLink {
    val device: CastDevice
    val status: StateFlow<CastStatus>

    /** Whether the device took the call, whatever came of it. */
    val answered: Boolean

    /** Throws an [java.io.IOException] if the device can't be reached or has no player for us. */
    suspend fun connect()

    /** Hands [media] to the device. Returns false if the device refused it. */
    suspend fun load(media: CastMedia): Boolean

    suspend fun play()
    suspend fun pause()
    suspend fun stopMedia()
    suspend fun seek(seconds: Double)
    suspend fun setVolume(level: Double)

    /**
     * Has the device show one of the subtitles that it has for what is on, by its number, or none.
     * Returns false if it can only do that with a new [load].
     */
    suspend fun showText(number: Int?): Boolean = false

    /** Has it draw subtitles like that from now on, if it leaves that to us. */
    suspend fun drawText(look: SubtitleLook) = Unit

    /** Ends the connection. With [stopPlayer] the television also stops playing. */
    suspend fun close(stopPlayer: Boolean = true)
}
