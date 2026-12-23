/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import android.util.Log
import app.opentv.data.remote.StalkerApi
import app.opentv.data.remote.XtreamApi
import app.opentv.data.remote.server.JellyfinException
import app.opentv.data.remote.server.ServerSignInException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Why a movie or series list could not be (fully) loaded, in a form the screen can put into words.
 *
 * @param partial some titles did load, but most categories did not — the list on screen is
 *   short, so the sync is not counted as done.
 */
data class VodFailure(val kind: Kind, val detail: String? = null, val partial: Boolean = false) {
    enum class Kind {
        /** The panel took too long to send the list. */
        TIMEOUT,

        /** The panel could not be reached at all. */
        NETWORK,

        /** The list was too big for this device's memory. */
        TOO_LARGE,

        /** The panel turned the login down (HTTP 401/403, or `auth: 0`). */
        REFUSED,

        /** The panel answered, but with an error; [detail] says which. */
        SERVER,
    }

    /**
     * Likely to clear up on its own, so worth trying again on the next open rather than
     * trusting the stored catalogue for another twelve hours.
     */
    val transient: Boolean get() = kind == Kind.TIMEOUT || kind == Kind.NETWORK
}

/** What a movie or series sync came back with. A null failure with no items is a real empty list. */
data class VodListResult<T>(val items: List<T>, val failure: VodFailure?)

/** Per-type outcome of one provider's VOD sync; null means that type loaded (or was switched off). */
data class VodSyncReport(val movies: VodFailure?, val series: VodFailure?) {
    /**
     * Whether this source's catalogue may be stamped fresh. Not after a hiccup that a retry may
     * fix, nor after a fallback that left most categories unloaded; anything else (including a
     * plain "the provider has none") is as good as it is going to get for the next twelve hours.
     */
    val canStampFresh: Boolean
        get() = listOfNotNull(movies, series).none { it.transient || it.partial }
}

/** How long the per-category fallback may spend on one kind (movies, or series) in total. */
internal const val CATEGORY_FALLBACK_BUDGET_MILLIS = 2 * 60 * 1000L

/** Per-category requests in flight at once. Kept low: these panels are the ones already struggling. */
internal const val CATEGORY_FALLBACK_CONCURRENCY = 2

/** Consecutive failures of the same kind after which the fallback stops asking. */
internal const val CATEGORY_FALLBACK_MAX_STREAK = 3

/**
 * Fetches a movie or series list, falling back to one request per category.
 *
 * The full list is one request for every title on the account, and that is the request that
 * fails: on a big panel it times out, runs a TV box out of memory, or comes back empty while
 * the same panel happily answers category by category — which is how most other players load
 * it, and why "other apps show my movies" while this one said there were none. So when the full
 * list fails or is empty but the panel has categories, each category is asked for in turn and
 * the results are merged, a title listed under two categories kept once.
 *
 * The fallback is kept on a short lead, because it is aimed at panels that are already in
 * trouble: [concurrency] requests at a time, [budgetMillis] in all, and it gives up after
 * [maxStreak] failures in a row of the same kind (a panel timing out on three categories will
 * time out on the rest). A login the panel refused is not retried category by category at all.
 *
 * Failure is reported when nothing could be loaded, or — with the titles that did load kept —
 * when more than half the categories could not be. An empty list with no error anywhere is the
 * provider genuinely having no titles.
 */
internal suspend fun <T> fetchVodList(
    categoryIds: List<String>,
    full: suspend () -> List<T>,
    perCategory: suspend (categoryId: String) -> List<T>,
    idOf: (T) -> String,
    concurrency: Int = CATEGORY_FALLBACK_CONCURRENCY,
    budgetMillis: Long = CATEGORY_FALLBACK_BUDGET_MILLIS,
    maxStreak: Int = CATEGORY_FALLBACK_MAX_STREAK,
    label: String = "VOD",
): VodListResult<T> {
    var fullFailure: VodFailure? = null
    try {
        val items = full()
        if (items.isNotEmpty()) return VodListResult(items, null)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        fullFailure = describeVodFailure(t)
    }
    val ids = categoryIds.distinct()
    if (ids.isEmpty() || fullFailure?.kind == VodFailure.Kind.REFUSED) {
        return VodListResult(emptyList(), fullFailure)
    }

    val loaded = ConcurrentLinkedQueue<List<T>>()
    val failures = ConcurrentLinkedQueue<VodFailure>()
    val streakLock = Mutex()
    var streakKind: VodFailure.Kind? = null
    var streak = 0
    var stopped = false
    val gate = Semaphore(concurrency.coerceAtLeast(1))

    val finishedInTime = withTimeoutOrNull(budgetMillis) {
        coroutineScope {
            for (id in ids) {
                launch {
                    gate.withPermit {
                        if (streakLock.withLock { stopped }) return@withPermit
                        val outcome = try {
                            Result.success(perCategory(id))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            Result.failure(t)
                        }
                        streakLock.withLock {
                            outcome.onSuccess {
                                loaded += it
                                streak = 0
                                streakKind = null
                            }.onFailure {
                                val failure = describeVodFailure(it)
                                failures += failure
                                if (failure.kind == streakKind) streak++ else { streakKind = failure.kind; streak = 1 }
                                if (streak >= maxStreak) stopped = true
                            }
                        }
                    }
                }
            }
        }
        true
    } ?: false

    val merged = loaded.flatten().distinctBy(idOf)
    val loadedCount = loaded.size
    // Categories never asked (stopped early, or out of time) count as not loaded.
    val notLoaded = ids.size - loadedCount
    if (notLoaded > 0) {
        Log.w(
            "VodListFetch",
            "$label: loaded $loadedCount of ${ids.size} categories " +
                "(${failures.size} failed, timed out: ${!finishedInTime}, stopped early: $stopped)",
        )
    }

    // What to say when it went wrong: the full list's own error says the most; then a
    // category's; and if the budget ran out with nothing failing outright, that is a timeout.
    val reason = fullFailure ?: failures.firstOrNull()
        ?: if (!finishedInTime) VodFailure(VodFailure.Kind.TIMEOUT) else null

    if (merged.isEmpty()) {
        // Every category that answered said "none", and none failed: a genuinely empty list.
        return VodListResult(emptyList(), if (notLoaded == 0) null else reason)
    }
    return if (notLoaded * 2 > ids.size) {
        VodListResult(merged, (reason ?: VodFailure(VodFailure.Kind.SERVER)).copy(partial = true))
    } else {
        VodListResult(merged, null)
    }
}

/** Sorts an exception from a list call into something a person can be told. */
internal fun describeVodFailure(t: Throwable): VodFailure = when (t) {
    is OutOfMemoryError -> VodFailure(VodFailure.Kind.TOO_LARGE)
    // OkHttp's timeouts are InterruptedIOException; SocketTimeoutException is one too.
    is InterruptedIOException -> VodFailure(VodFailure.Kind.TIMEOUT)
    is XtreamApi.XtreamException ->
        VodFailure(if (t.refused) VodFailure.Kind.REFUSED else VodFailure.Kind.SERVER, t.message)
    is IOException -> VodFailure(VodFailure.Kind.NETWORK)
    is StalkerApi.StalkerException -> t.network?.let(::describeVodFailure) ?: VodFailure(VodFailure.Kind.SERVER, t.message)
    is ServerSignInException -> VodFailure(VodFailure.Kind.REFUSED, t.message)
    // Without a status the server never answered.
    is JellyfinException -> when {
        t.cause is InterruptedIOException -> VodFailure(VodFailure.Kind.TIMEOUT)
        t.code == null && t.cause is IOException -> VodFailure(VodFailure.Kind.NETWORK, t.message)
        else -> VodFailure(VodFailure.Kind.SERVER, t.message)
    }
    else -> VodFailure(VodFailure.Kind.SERVER, t.message)
}
