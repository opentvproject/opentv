/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import android.os.SystemClock
import android.util.Log
import app.opentv.data.model.EpgFeed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one place that updates guides, for the whole app: the refresh at launch and in the background,
 * and whatever the viewer presses in Settings → TV guide.
 *
 * Guides are downloaded one at a time. Whatever is asked for meanwhile waits in a queue, and a guide
 * that is in it already isn't put there twice. When the queue is empty, the channels are matched once,
 * and that ends the round. It all belongs to the app and not to a screen, so it carries on when the
 * viewer goes elsewhere, and [state] tells any screen how far it is.
 */
class GuideUpdates(
    private val guide: EpgRepository,
    private val scope: CoroutineScope,
    /** Books what the guide now has of the series to record. */
    private val bookSeries: suspend () -> Unit = {},
) {
    data class State(
        val downloading: Download? = null,
        /** The guides whose turn is still to come. */
        val waiting: Set<Long> = emptySet(),
        /** Which guide of the round this is, counted from 1, and how many there are. */
        val position: Int = 0,
        val total: Int = 0,
        /** The downloads are done, and the channels are being matched to what they brought. */
        val matching: Boolean = false,
        /** How the last round ended. */
        val result: Result? = null,
    )

    data class Download(val feedId: Long, val progress: EpgRepository.Progress)

    data class Result(val matched: Int, val total: Int)

    private class Item(val feedId: Long, private val nowUtcMillis: Long) {
        private val askedAt = SystemClock.elapsedRealtime()
        var progress = EpgRepository.Progress(0, null)
        var cancelled = false
        var download: Deferred<EpgRepository.FeedUpdate?>? = null

        /** The time at the item's turn, by the clock of whoever asked for it. */
        fun now() = nowUtcMillis + SystemClock.elapsedRealtime() - askedAt
    }

    // Everything from here to [_state] is only touched under [lock].
    private val lock = Any()
    private val queue = ArrayDeque<Item>()
    private var current: Item? = null

    /** The updates of this round that are over, by guide: of one that is updated twice, the last counts. */
    private val done = LinkedHashMap<Long, EpgRepository.FeedUpdate>()
    private var fresh = 0
    private var matching = false

    /** How many matchings are going on outside a round, after a switch or a removal. */
    private var rematches = 0
    private var result: Result? = null

    /** Everyone who asked for something and is to hear when the round is over. */
    private val asked = ArrayList<CompletableDeferred<EpgRepository.SyncSummary>>()
    private var running = false

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /**
     * Updates every guide that is on, or without [force] only those that are out of date, and waits
     * until that is done. The updates carry on if the caller doesn't. The summary is of the whole
     * round, with whatever else was asked for meanwhile.
     */
    suspend fun updateAll(nowUtcMillis: Long, force: Boolean = false): EpgRepository.SyncSummary {
        val plan = guide.planUpdate(nowUtcMillis, force)
        return ask(plan.due, nowUtcMillis, plan.fresh).await()
    }

    /** [updateAll] with force, for a button. */
    fun startAll() {
        scope.launch {
            try {
                updateAll(System.currentTimeMillis(), force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Updating the guides failed", e)
            }
        }
    }

    /** Updates one guide, however recent its copy is. */
    fun start(feedId: Long) {
        ask(listOf(feedId), System.currentTimeMillis())
    }

    /** Stops the update of a guide, or takes it out of the queue. The others carry on. */
    fun cancel(feedId: Long) {
        cancelled(feedId)
    }

    /** [cancel]. Returns the download that was going on, which may need a moment to stop. */
    private fun cancelled(feedId: Long): Job? = synchronized(lock) {
        queue.removeAll { it.feedId == feedId }
        val stopped = current?.takeIf { it.feedId == feedId }
        stopped?.cancelled = true
        stopped?.download?.cancel()
        publish()
        stopped?.download
    }

    /**
     * Shows or hides a guide, which matches the channels again. A guide that is switched on is only
     * downloaded if the copy on the device is old, or there is none. Finished even if the caller goes
     * away: half done, channels would point at a hidden guide.
     */
    suspend fun switch(feed: EpgFeed, enabled: Boolean) = withContext(NonCancellable) {
        // Before anything that moves to another thread, so that two quick presses are written in the
        // order they were made.
        guide.setFeedEnabled(feed.id, enabled)
        val due = enabled && guide.isDue(feed, System.currentTimeMillis())
        // The matching comes last. It takes a while, and the page is to say at once what will happen.
        if (due) start(feed.id)
        if (!enabled) cancel(feed.id)
        rematch { guide.runMatcher() }
        // Also with a download to come, after which it is done again: that may take long, or fail, and
        // the old copy can have tonight's episode.
        if (enabled) scope.launch { book() }
    }

    /** Removes a guide and its listings, after which its channels look for another one. */
    suspend fun remove(feed: EpgFeed) = withContext(NonCancellable) {
        // Still arriving, listings would be written after they had all been removed.
        cancelled(feed.id)?.join()
        rematch {
            guide.removeFeed(feed)
            guide.runMatcher()
        }
    }

    /** Removes the guides of a provider that has been removed itself. */
    suspend fun removeForProvider(sourceId: Long) = withContext(NonCancellable) {
        guide.feedsForProvider(sourceId).mapNotNull { cancelled(it.id) }.joinAll()
        guide.removeFeedsForProvider(sourceId)
        // The channels of other providers may have used them. Nobody has to wait for that.
        scope.launch {
            try {
                rematch { guide.runMatcher() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Matching the channels failed", e)
            }
        }
    }

    /** Matches the channels outside a round, and shows how many have a guide now. */
    private suspend fun rematch(match: suspend () -> Pair<Int, Int>) {
        synchronized(lock) {
            rematches++
            publish()
        }
        var counted: Pair<Int, Int>? = null
        try {
            counted = match()
        } finally {
            synchronized(lock) {
                rematches--
                counted?.let { (matched, total) -> result = Result(matched, total) }
                publish()
            }
        }
    }

    private fun ask(feedIds: List<Long>, nowUtcMillis: Long, fresh: Int = 0): Deferred<EpgRepository.SyncSummary> =
        synchronized(lock) {
            // A child of the scope, so that nobody waits for an answer after that has gone.
            val answer = CompletableDeferred<EpgRepository.SyncSummary>(scope.coroutineContext.job)
            asked += answer
            this.fresh += fresh
            for (id in feedIds) {
                val there = queue.any { it.feedId == id } || current?.let { it.feedId == id && !it.cancelled } == true
                if (!there) {
                    queue += Item(id, nowUtcMillis)
                    done.remove(id)
                }
            }
            if (!running) {
                running = true
                scope.launch { while (round(nowUtcMillis)) Unit }
            }
            publish()
            answer
        }

    /** Downloads until the queue is empty and matches the channels. False if there is nothing to do. */
    private suspend fun round(nowUtcMillis: Long): Boolean {
        while (true) download(next() ?: break)

        val answers: List<CompletableDeferred<EpgRepository.SyncSummary>>
        val updates: List<EpgRepository.FeedUpdate>
        val recent: Int
        synchronized(lock) {
            // Asked for between the last download and now. The round goes on.
            if (queue.isNotEmpty()) return true
            if (asked.isEmpty()) {
                running = false
                return false
            }
            answers = asked.toList()
            updates = done.values.toList()
            recent = fresh
            asked.clear()
            done.clear()
            fresh = 0
            matching = true
            publish()
        }
        try {
            val summary = guide.finishUpdate(nowUtcMillis, updates, recent)
            ended(Result(summary.channelsMatched, summary.channelsTotal))
            answers.forEach { it.complete(summary) }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Matching the channels failed", e)
            ended(null)
            answers.forEach { it.completeExceptionally(e) }
        }
        if (updates.any { !it.failed }) book()
        return true
    }

    private fun ended(how: Result?) = synchronized(lock) {
        matching = false
        result = how
        publish()
    }

    /** The next guide, with its download ready to start, so that it can be cancelled from now on. */
    private fun next(): Item? = synchronized(lock) {
        val item = queue.removeFirstOrNull() ?: return null
        item.download = scope.async(start = CoroutineStart.LAZY) {
            guide.updateFeed(item.feedId, item.now()) { progress ->
                synchronized(lock) {
                    item.progress = progress
                    publish()
                }
            }
        }
        current = item
        publish()
        item
    }

    private suspend fun download(item: Item) {
        val update = try {
            item.download?.await()
        } catch (e: Exception) {
            // The app is closing, or else only this guide was cancelled, or couldn't be saved.
            currentCoroutineContext().ensureActive()
            if (e is CancellationException) {
                null
            } else {
                Log.w(TAG, "Updating guide ${item.feedId} failed", e)
                EpgRepository.FeedUpdate(0, failed = true, own = false)
            }
        }
        synchronized(lock) {
            if (update != null) done[item.feedId] = update
            current = null
            publish()
        }
    }

    private suspend fun book() {
        try {
            bookSeries()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Booking series from the guide failed", e)
        }
    }

    private fun publish() {
        val item = current?.takeIf { !it.cancelled }
        val before = done.size
        _state.value = State(
            downloading = item?.let { Download(it.feedId, it.progress) },
            waiting = queue.mapTo(LinkedHashSet()) { it.feedId },
            position = if (item == null) 0 else before + 1,
            total = before + queue.size + if (item == null) 0 else 1,
            matching = matching || rematches > 0,
            result = result,
        )
    }

    private companion object {
        const val TAG = "GuideUpdates"
    }
}
