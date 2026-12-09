/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import kotlinx.coroutines.sync.Mutex

/**
 * Runs [work] on batches of ids, one batch at a time. Ids submitted while a batch is running join
 * the next batch rather than starting [work] alongside it.
 *
 * This exists for re-fetching a provider after a category is switched back on. Each re-fetch is a
 * full live download held in memory, and many accounts allow a single connection, so switching
 * several categories on in a row must not start several downloads at once. Waiting on a plain
 * mutex would still queue one download per switch; merging the waiting ids means the switches made
 * during one download cost one more download in total.
 */
class CoalescingRunner<T>(private val work: suspend (Set<T>) -> Unit) {
    private val running = Mutex()
    private val pending = LinkedHashSet<T>()

    /**
     * Queues [ids] and runs them unless a batch is already running, in which case that run picks
     * them up when its current batch ends and this call returns at once.
     */
    suspend fun submit(ids: Collection<T>) {
        if (ids.isEmpty()) return
        synchronized(pending) { pending += ids }
        while (true) {
            if (!running.tryLock()) return
            try {
                while (true) {
                    val batch = takePending()
                    if (batch.isEmpty()) break
                    work(batch)
                }
            } finally {
                running.unlock()
            }
            // Ids queued after the last empty check but before the unlock found the lock held and
            // returned; without this second look they would wait for the next submit.
            if (synchronized(pending) { pending.isEmpty() }) return
        }
    }

    private fun takePending(): Set<T> = synchronized(pending) { LinkedHashSet(pending).also { pending.clear() } }
}
