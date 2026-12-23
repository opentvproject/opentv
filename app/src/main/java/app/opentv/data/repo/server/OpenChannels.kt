/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo.server

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The live channels that media servers have open for this app.
 *
 * The server holds a tuner for each of them, and there may be two of those in the house. So a
 * channel is given up as soon as nothing here uses it ([inUse]), after a moment for the guide to
 * hand its picture over to the full-screen player.
 */
class OpenChannels(
    private val scope: CoroutineScope,
    private val inUse: StateFlow<Set<String>>,
    private val graceMillis: Long = GRACE_MILLIS,
    /** Told which addresses are open on a server, each time that changes. */
    private val noted: suspend (sourceId: Long, open: Set<String>) -> Unit = { _, _ -> },
) {
    /** One channel, as it is broadcast or converted by the server for a device that can't play that. */
    data class Key(val sourceId: Long, val channelId: String, val converted: Boolean = false)

    /** Opens one channel, and closes it by the address that opening it gave. */
    class Tuner(val open: suspend () -> String?, val close: suspend (url: String) -> Unit)

    private class Lease(val key: Key, val tuner: Tuner, val url: String) {
        /** Somebody has used it. Until then it is on its way to whoever asked for it. */
        var taken = false

        /** It stopped working for somebody, so nobody else is sent there. */
        var spent = false
        var givingUp: Job? = null
    }

    private val leases = ArrayList<Lease>()

    /** One at a time, so that two requests for the same channel don't take two tuners. */
    private val opening = Mutex()
    private val noting = Mutex()

    init {
        scope.launch { inUse.collect { review() } }
    }

    /** Where [key] is open already, if it is. */
    fun openAt(key: Key): String? = synchronized(leases) { leases.lastOrNull { it.key == key && !it.spent }?.url }

    /**
     * The address of [key], opened with [tuner] if it isn't open yet. Whatever is open and no
     * longer used is given up first: its tuner may be the one this channel needs.
     *
     * @param insteadOf an address of the same channel that has stopped working.
     */
    suspend fun open(key: Key, tuner: Tuner, insteadOf: String? = null): String? = opening.withLock {
        if (insteadOf != null) synchronized(leases) { leases.filter { it.url == insteadOf }.forEach { it.spent = true } }
        openAt(key)?.let { return it }
        idle().forEach { giveUp(it) }
        // A server that has been asked goes on tuning in, whether or not anyone waits for it, and
        // only its answer says what there is to close. So the question isn't dropped with the
        // caller: whoever has zapped on by then leaves no tuner behind.
        val answer = scope.async { runCatching { tuner.open() } }
        val url = try {
            answer.await()
        } catch (e: CancellationException) {
            val closing = scope.launch { answer.await().getOrNull()?.let { tuner.close(it) } }
            withContext(NonCancellable) { withTimeoutOrNull(PATIENCE_MILLIS) { closing.join() } }
            throw e
        }.getOrThrow() ?: return null
        synchronized(leases) { leases += Lease(key, tuner, url) }
        // Starts the clock for a channel that nobody takes up: the viewer has moved on by now.
        review()
        note(key.sourceId)
        return url
    }

    /** Closes everything on one server, because the user is removing it or signing out. */
    suspend fun closeAll(sourceId: Long) {
        val theirs = synchronized(leases) { leases.filter { it.key.sourceId == sourceId } }
        theirs.forEach { giveUp(it) }
    }

    private fun idle(): List<Lease> =
        synchronized(leases) { leases.filter { (it.taken || it.spent) && it.url !in inUse.value } }

    private fun review() = synchronized(leases) {
        for (lease in leases) {
            if (lease.url in inUse.value) {
                lease.taken = true
                lease.givingUp?.cancel()
                lease.givingUp = null
            } else if (lease.givingUp == null) {
                lease.givingUp = scope.launch {
                    delay(graceMillis)
                    // Taken up again at the very last moment is still in use.
                    if (lease.url !in inUse.value) giveUp(lease)
                }
            }
        }
    }

    private suspend fun giveUp(lease: Lease) {
        if (!synchronized(leases) { leases.remove(lease) }) return
        lease.tuner.close(lease.url)
        note(lease.key.sourceId)
    }

    private suspend fun note(sourceId: Long) = noting.withLock {
        val open = synchronized(leases) { leases.filter { it.key.sourceId == sourceId }.mapTo(HashSet()) { it.url } }
        noted(sourceId, open)
    }

    private companion object {
        const val GRACE_MILLIS = 5_000L

        /** How long the next channel waits for one that isn't wanted any more to be closed. */
        const val PATIENCE_MILLIS = 8_000L
    }
}
