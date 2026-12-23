/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.testing

import java.io.Closeable
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Lets callers in on [socket] until it is closed, and has [answer] see to each on a thread of its own. */
class Door(private val socket: ServerSocket, private val answer: (Socket) -> Unit) : Closeable {
    private val keeper = thread(isDaemon = true, name = "door-${socket.localPort}") {
        while (!socket.isClosed) {
            val caller = runCatching { socket.accept() }.getOrNull() ?: break
            thread(isDaemon = true) { caller.use { runCatching { answer(it) } } }
        }
    }

    /**
     * After this nobody gets an answer. Closing the socket alone doesn't see to that: on Linux, whoever
     * calls while the thread is still on its way out is let in.
     */
    override fun close() {
        socket.close()
        keeper.join(5_000)
    }
}
