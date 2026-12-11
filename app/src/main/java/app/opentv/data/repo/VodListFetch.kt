/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.data.remote.XtreamApi
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Why a movie or series list could not be loaded, in a form the screen can put into words. */
data class VodFailure(val kind: Kind, val detail: String? = null) {
    enum class Kind {
        /** The panel took too long to send the list. */
        TIMEOUT,

        /** The panel could not be reached at all. */
        NETWORK,

        /** The list was too big for this device's memory. */
        TOO_LARGE,

        /** The panel answered, but with an error; [detail] says which. */
        SERVER,
    }
}

/** What a movie or series sync came back with. A null failure with no items is a real empty list. */
data class VodListResult<T>(val items: List<T>, val failure: VodFailure?)

/** Per-type outcome of one provider's VOD sync; null means that type loaded (or was switched off). */
data class VodSyncReport(val movies: VodFailure?, val series: VodFailure?)

/**
 * Fetches a movie or series list, falling back to one request per category.
 *
 * The full list is one request for every title on the account, and that is the request that
 * fails: on a big panel it times out, runs a TV box out of memory, or comes back empty while
 * the same panel happily answers category by category — which is how most other players load
 * it, and why "other apps show my movies" while this one said there were none. So when the full
 * list fails or is empty but the panel has categories, each category is asked for in turn,
 * [concurrency] at a time, and the results are merged, a title listed under two categories
 * kept once.
 *
 * A failure is only reported when nothing at all could be loaded; an empty list with no error
 * anywhere is the provider genuinely having no titles.
 */
internal suspend fun <T> fetchVodList(
    categoryIds: List<String>,
    full: suspend () -> List<T>,
    perCategory: suspend (categoryId: String) -> List<T>,
    idOf: (T) -> String,
    concurrency: Int = 4,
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
    if (categoryIds.isEmpty()) return VodListResult(emptyList(), fullFailure)

    val gate = Semaphore(concurrency.coerceAtLeast(1))
    val outcomes: List<Result<List<T>>> = coroutineScope {
        categoryIds.distinct().map { id ->
            async {
                gate.withPermit {
                    try {
                        Result.success(perCategory(id))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Result.failure(t)
                    }
                }
            }
        }.awaitAll()
    }

    val merged = outcomes.flatMap { it.getOrNull().orEmpty() }.distinctBy(idOf)
    if (merged.isNotEmpty()) return VodListResult(merged, null)
    // Nothing anywhere. The full list's own error says the most; failing that, a category's.
    val categoryFailure = outcomes.firstNotNullOfOrNull { it.exceptionOrNull() }?.let(::describeVodFailure)
    return VodListResult(emptyList(), fullFailure ?: categoryFailure)
}

/** Sorts an exception from a list call into something a person can be told. */
internal fun describeVodFailure(t: Throwable): VodFailure = when (t) {
    is OutOfMemoryError -> VodFailure(VodFailure.Kind.TOO_LARGE)
    // OkHttp's timeouts are InterruptedIOException; SocketTimeoutException is one too.
    is InterruptedIOException -> VodFailure(VodFailure.Kind.TIMEOUT)
    is XtreamApi.XtreamException -> VodFailure(VodFailure.Kind.SERVER, t.message)
    is IOException -> VodFailure(VodFailure.Kind.NETWORK)
    else -> VodFailure(VodFailure.Kind.SERVER, t.message)
}
