/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.repo.CatalogRepository
import app.opentv.player.WatchListener
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** One profile's sign-in, as far as the settings page shows it. */
data class TraktStatus(
    /** Null until Trakt has said. */
    val userName: String?,
    /** Trakt has turned this sign-in down for good. */
    val mustSignInAgain: Boolean,
    val send: Boolean,
    val bringIn: Boolean,
    val syncing: Boolean,
    val last: TraktResult?,
)

/**
 * Keeps what each profile has watched in step with an account at Trakt (trakt.tv). This is all the
 * rest of the app sees of it, and there is none in a copy of the app built without a client id
 * ([TraktConfig]).
 *
 * What is played is passed on as it happens ([listener]), and whatever that misses is made up by
 * the sync ([TraktSync]).
 */
class Trakt(
    context: Context,
    config: TraktConfig,
    http: OkHttpClient,
    database: OpenTvDatabase,
    private val catalog: CatalogRepository,
    /** Outlives every screen. */
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    postGapMillis: Long = 1_100,
) {
    private val accounts = TraktAccounts(context)
    private val client = TraktClient(http, config, postGapMillis, now)
    private val session = TraktSession(client, accounts, now)
    private val store = TraktStore(File(context.filesDir, "trakt")) { accounts[it] != null }
    private val sync = TraktSync(accounts, session, store, database, catalog, now)
    private val waiting = HashMap<Long, Job>()

    val listener: WatchListener = TraktScrobbler(
        accounts, session, sync,
        // Apart, as asking a provider can't be interrupted. One that is too slow is left to finish by itself.
        identify = { key -> scope.async { catalog.identify(key) }.await() },
        identifyStored = { catalog.identifyStored(listOf(it))[it] },
        syncSoon = ::syncSoon,
        now = now,
    )

    /** Null while the profile is not signed in. */
    fun status(profileId: Long): Flow<TraktStatus?> = combine(accounts.all, sync.running) { all, running ->
        all[profileId]?.run {
            TraktStatus(userName?.ifEmpty { null }, tokens == null, send, bringIn, running == profileId, last)
        }
    }.distinctUntilChanged()

    /** Signs a profile in, for as long as this is being collected. */
    fun signIn(profileId: Long): Flow<TraktSignInState> = TraktSignIn(
        client,
        signedIn = { answer ->
            sync.signedIn(profileId, session.keepable(answer))
            syncSoon(profileId)
        },
        elapsed = elapsed,
    ).run()

    /** Forgets the sign-in, here and at Trakt. The ticks stay as they are. */
    fun signOut(profileId: Long) {
        val tokens = accounts[profileId]?.tokens
        // First of all, so that nothing more is sent.
        accounts.change(profileId) { null }
        launch {
            store.forget(profileId)
            // If this doesn't get through, the token is of no use to anybody and runs out in a week.
            if (tokens != null) client.revoke(tokens.access)
        }
    }

    fun setSend(profileId: Long, on: Boolean) {
        if (!on) accounts.change(profileId) { it?.copy(send = false) } else launch {
            sync.passOverWhatIsFinished(profileId)
            accounts.change(profileId) { it?.copy(send = true) }
        }
    }

    fun setBringIn(profileId: Long, on: Boolean) {
        accounts.change(profileId) { it?.copy(bringIn = on) }
    }

    /** Syncs after a while. Asking again starts the wait afresh, but leaves a sync that has begun alone. */
    fun syncSoon(profileId: Long, inMillis: Long = 0) = synchronized(waiting) {
        waiting[profileId]?.cancel()
        waiting[profileId] = launch {
            delay(inMillis)
            withContext(NonCancellable) { sync.sync(profileId) }
        }
    }

    /** The app has come to the front: a good moment to hear what was watched elsewhere. */
    suspend fun appOpened() {
        // The app has enough to do in its first moments.
        delay(OPENING_MILLIS)
        for (profileId in accounts.all.value.keys) sync.sync(profileId, ifOlderThanMillis = STALE_MILLIS)
    }

    /** See [CatalogRepository]'s parameter of the same name. */
    fun episodesStored(sourceId: Long, seriesId: String) {
        launch { sync.episodesStored(sourceId, seriesId) }
    }

    /** Nothing that goes wrong with Trakt may bring the app down. */
    private fun launch(work: suspend () -> Unit): Job = scope.launch {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Trakt", "Failed in the background: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val OPENING_MILLIS = 5_000L
        const val STALE_MILLIS = 30 * 60_000L
    }
}
