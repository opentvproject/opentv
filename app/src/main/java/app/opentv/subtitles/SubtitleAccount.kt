/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import android.annotation.SuppressLint
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

/** Who is signed in to OpenSubtitles, for the screens. */
data class SubtitleViewer(
    val userName: String,
    /** OpenSubtitles turned the password down since: it was changed there. */
    val mustSignInAgain: Boolean,
)

/**
 * The OpenSubtitles account this device downloads with, if the viewer has given it one.
 *
 * A token there lasts a day and can't be renewed, only fetched anew with the password. So the
 * password is kept, like a provider's, but in a preferences file of its own: a backup and the
 * device-to-device sync copy the app's settings and its database, and this must not travel with them.
 */
class SubtitleAccount internal constructor(
    context: Context,
    private val client: OpenSubtitlesClient,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Not a data class, so that it can't be printed by accident. */
    @Serializable
    private class Kept(
        val userName: String,
        /** Null once it has been turned down. */
        val password: String?,
        val token: String? = null,
        val tokenUntilMillis: Long = 0,
        val host: String? = null,
    )

    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private var kept: Kept? = prefs.getString(KEY, null)
        ?.let { runCatching { json.decodeFromString(serializer<Kept>(), it) }.getOrNull() }
    private val _viewer = MutableStateFlow(kept.viewer())

    /** Null when nobody is signed in. */
    val viewer: StateFlow<SubtitleViewer?> = _viewer

    /** One at a time: signing in is slow and dear for them, and only so many tries an hour are allowed. */
    private val signingIn = Mutex()

    /** @throws SubtitleException with [SubtitleProblem.WRONG_LOGIN] if the two don't go together. */
    suspend fun signIn(userName: String, password: String) {
        val name = userName.trim()
        signingIn.withLock {
            val login = client.signIn(name, password)
            val before = kept
            put(login.kept(name, password))
            before.pass()?.let { signOutQuietly(it) }
        }
    }

    suspend fun signOut() {
        signingIn.withLock {
            val before = kept
            put(null)
            before.pass()?.let { signOutQuietly(it) }
        }
    }

    /** What the viewer is known by, if that still works. Doesn't fetch another. */
    internal fun passInHand(): SubtitlePass? = kept?.takeIf { now() < it.tokenUntilMillis }.pass()

    /** [pass] no longer works. The next download signs in for a new one. */
    internal suspend fun turnedDown(pass: SubtitlePass) = signingIn.withLock {
        kept?.takeIf { it.token == pass.token }?.let { put(Kept(it.userName, it.password)) }
        Unit
    }

    /**
     * Does [call] in the viewer's name, or without one if nobody is signed in or can be any more.
     * [SubtitleViewer.mustSignInAgain] then says so.
     */
    internal suspend fun <T> asViewer(call: suspend (SubtitlePass?) -> T): T {
        val pass = pass(turnedDown = null)
        try {
            return call(pass)
        } catch (e: SubtitleException) {
            if (e.problem != SubtitleProblem.TOKEN_REFUSED) throw e
        }
        try {
            return call(pass(turnedDown = pass?.token))
        } catch (e: SubtitleException) {
            // A brand-new one as well, so it isn't about the token.
            throw if (e.problem == SubtitleProblem.TOKEN_REFUSED) SubtitleException(SubtitleProblem.UNEXPECTED, e.code) else e
        }
    }

    private suspend fun pass(turnedDown: String?): SubtitlePass? = signingIn.withLock {
        val held = kept ?: return@withLock null
        if (held.token != null && held.token != turnedDown && now() < held.tokenUntilMillis) return@withLock held.pass()
        val password = held.password ?: return@withLock null
        try {
            // Whoever asked may have gone by the time the answer comes. It is worth keeping all the same.
            withContext(NonCancellable) { client.signIn(held.userName, password).kept(held.userName, password).also(::put) }.pass()
        } catch (e: SubtitleException) {
            if (e.problem != SubtitleProblem.WRONG_LOGIN) throw e
            put(Kept(held.userName, password = null))
            null
        }
    }

    private suspend fun signOutQuietly(pass: SubtitlePass) {
        try {
            client.signOut(pass)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // It runs out by itself within the day.
        }
    }

    private fun SubtitleLogin.kept(userName: String, password: String) =
        Kept(userName, password, token, now() + TOKEN_LIFE_MILLIS, host)

    private fun Kept?.pass(): SubtitlePass? = this?.token?.let { SubtitlePass(it, host) }

    private fun Kept?.viewer(): SubtitleViewer? = this?.let { SubtitleViewer(it.userName, mustSignInAgain = it.password == null) }

    @SuppressLint("ApplySharedPref")
    private fun put(new: Kept?) {
        kept = new
        prefs.edit().apply {
            if (new == null) remove(KEY) else putString(KEY, json.encodeToString(serializer<Kept>(), new))
        }.commit()
        _viewer.value = new.viewer()
    }

    internal companion object {
        const val FILE = "opensubtitles"
        private const val KEY = "account"

        /** It is good for 24 hours. */
        private const val TOKEN_LIFE_MILLIS = 23 * 3_600_000L
        private val json = Json { ignoreUnknownKeys = true }
    }
}
