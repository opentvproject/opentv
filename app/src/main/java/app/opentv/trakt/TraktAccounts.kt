/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.annotation.SuppressLint
import android.content.Context
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer

/** What lets this app into a Trakt account. Not a data class, so that it can't be printed by accident. */
@Serializable
internal class TraktTokens(val access: String, val refresh: String, val renewAtMillis: Long)

/** How the last sync went, or the last thing told to Trakt while playing if that failed. */
@Serializable
data class TraktResult(
    val atMillis: Long,
    val sent: Int = 0,
    val broughtIn: Int = 0,
    val problem: TraktProblem? = null,
    /** The HTTP status that came with [problem], if any. */
    val code: Int? = null,
)

/** One profile's sign-in, and what it wants done with it. */
@Serializable
internal data class TraktAccount(
    /** Null once Trakt has turned them down for good: the viewer has to sign in again. */
    val tokens: TraktTokens? = null,
    /** Null until Trakt has said. */
    val userName: String? = null,
    /** Who it was before signing in again, until it is clear whether that is the same person. */
    val formerName: String? = null,
    val send: Boolean = true,
    val bringIn: Boolean = true,
    /** When a sync last went right through. */
    val syncedAtMillis: Long = 0,
    val last: TraktResult? = null,
)

/**
 * Who is signed in to Trakt, by profile.
 *
 * Kept in a preferences file of its own. A backup and the device-to-device sync copy the app's
 * settings and its database, and a token must not travel with either.
 */
internal class TraktAccounts(context: Context) {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val state by lazy { MutableStateFlow(read()) }

    val all: StateFlow<Map<Long, TraktAccount>> get() = state

    operator fun get(profileId: Long): TraktAccount? = state.value[profileId]

    /** Puts what [change] makes of an account in its place. Null stands for no account, both ways. */
    @SuppressLint("ApplySharedPref")
    @Synchronized
    fun change(profileId: Long, change: (TraktAccount?) -> TraktAccount?): TraktAccount? {
        val before = get(profileId)
        val after = change(before)
        if (after == before) return after
        val edit = prefs.edit()
        val key = PREFIX + profileId
        if (after == null) edit.remove(key) else edit.putString(key, traktJson.encodeToString(serializer<TraktAccount>(), after))
        // The old refresh token is dead by now. If the new one were lost, so would be the sign-in.
        if (after?.tokens !== before?.tokens) edit.commit() else edit.apply()
        state.value = if (after == null) state.value - profileId else state.value + (profileId to after)
        return after
    }

    private fun read(): Map<Long, TraktAccount> = buildMap {
        for ((key, value) in prefs.all) {
            val profileId = key.removePrefix(PREFIX).toLongOrNull() ?: continue
            runCatching { traktJson.decodeFromString(serializer<TraktAccount>(), value as String) }
                .onSuccess { put(profileId, it) }
        }
    }

    internal companion object {
        const val FILE = "trakt"
        private const val PREFIX = "profile_"
    }
}

/**
 * Makes a profile's calls to Trakt with a token that works.
 *
 * A token is good for a week, and is then swapped for a new one. Each can be swapped once: if two
 * calls found it too old and both tried, the second would sign the viewer out. So one at a time may
 * swap, and the others wait and use what it got.
 */
internal class TraktSession(
    private val client: TraktClient,
    private val accounts: TraktAccounts,
    private val now: () -> Long,
) {
    private val swapping = Mutex()

    /** @throws TraktException also when nobody is signed in. */
    suspend fun <T> call(profileId: Long, request: suspend TraktClient.(token: String) -> T): T {
        val token = token(profileId, turnedDown = null)
        return try {
            client.request(token)
        } catch (e: TraktException) {
            // Signed out at Trakt's end, or this device's clock is wrong and the week was up.
            if (e.code == 401) client.request(token(profileId, turnedDown = token)) else throw e
        }
    }

    private suspend fun token(profileId: Long, turnedDown: String?): String = swapping.withLock {
        val held = accounts[profileId]?.tokens ?: throw TraktException(TraktProblem.SIGN_IN_AGAIN)
        if (held.access != turnedDown && now() < held.renewAtMillis) {
            held.access
        } else {
            // Whoever asked may have gone by the time the answer comes. It has to be kept all the same.
            withContext(NonCancellable) { swap(profileId, held) }
        }
    }

    private suspend fun swap(profileId: Long, old: TraktTokens): String {
        val new = try {
            keepable(client.refresh(old.refresh))
        } catch (e: TraktException) {
            if (e.problem == TraktProblem.SIGN_IN_AGAIN) {
                accounts.change(profileId) { if (it?.tokens === old) it.copy(tokens = null) else it }
            }
            throw e
        }
        val account = accounts.change(profileId) { if (it?.tokens === old) it.copy(tokens = new) else it }
        if (account?.tokens !== new) {
            // The viewer signed out in the meantime, and these would live on without anyone knowing.
            runCatching { client.revoke(new.access) }
            throw TraktException(TraktProblem.SIGN_IN_AGAIN)
        }
        return new.access
    }

    /** Renews a little before time: an hour, or a tenth of its life if it has a short one. */
    fun keepable(answer: TokenAnswer): TraktTokens {
        val life = answer.expiresInSeconds * 1_000
        return TraktTokens(answer.access, answer.refresh, now() + life - minOf(life / 10, 3_600_000))
    }
}
