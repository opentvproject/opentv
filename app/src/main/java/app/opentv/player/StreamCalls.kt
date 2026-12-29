/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import okhttp3.Call
import okhttp3.EventListener

/**
 * The connections one player has open, so that they can be let go of the moment it stops.
 *
 * Left alone, the player closes its stream on a thread of its own, a little after it was told to stop.
 * By then the radio, the next screen or the next channel may be asking for a stream, and a provider that
 * allows one connection refuses the second.
 */
internal class StreamCalls : EventListener() {
    private val open: MutableSet<Call> = Collections.newSetFromMap(ConcurrentHashMap())

    override fun callStart(call: Call) {
        open += call
    }

    // The end comes when the last of the answer has been read, or the reader has closed it.
    override fun callEnd(call: Call) {
        open -= call
    }

    override fun callFailed(call: Call, ioe: IOException) {
        open -= call
    }

    /** Hangs up on every one of them. Safe on the main thread: OkHttp only closes the socket. */
    fun hangUp() = open.forEach(Call::cancel)
}
