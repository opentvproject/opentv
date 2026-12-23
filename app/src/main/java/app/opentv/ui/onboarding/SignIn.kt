/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.onboarding

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.HdHomeRunApi
import app.opentv.data.remote.Nearby
import app.opentv.data.remote.server.JellyfinApi
import app.opentv.data.remote.server.JellyfinException
import app.opentv.data.remote.server.PlexApi
import app.opentv.data.remote.server.PlexException
import app.opentv.data.remote.server.PlexLinkExpiredException
import app.opentv.data.remote.server.PlexServer
import app.opentv.data.remote.server.ServerLogin
import app.opentv.data.remote.server.ServerSignInException
import app.opentv.data.repo.server.HomeDevices
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Signing in to a media server, or finding a tuner, one step at a time. The screen shows
 * [State.step] and passes on what the user does with it.
 *
 * - **Plex**: a code to type at plex.tv, then which of the account's servers.
 * - **Jellyfin and Emby**: where the server is, then a name and password, or a code to type in
 *   Jellyfin where the user is signed in already.
 * - **HDHomeRun**: where the tuner is. There is nobody to sign in as.
 */
class SignIn(
    private val scope: CoroutineScope,
    private val plex: PlexApi,
    private val jellyfin: JellyfinApi,
    private val tuners: HdHomeRunApi,
    private val devices: HomeDevices,
    /** What answers on the home network. */
    private val nearby: (SourceKind) -> Flow<Nearby> = { if (it == SourceKind.HDHOMERUN) tuners.nearby() else jellyfin.nearby(it) },
    private val askEveryMillis: Long = 2_000,
) {
    sealed interface Step {
        /** Talking to a server. */
        data object Busy : Step

        /** Where is it? [found] is what has answered so far; [typed] is what the box starts with. */
        data class Where(val found: List<Nearby> = emptyList(), val looking: Boolean = true, val typed: String = "") : Step

        /** There is a server at [address]. Who is asking? */
        data class Who(val address: String, val offersCode: Boolean, val username: String = "") : Step

        /** [code] has to be typed somewhere else: at plex.tv, or in Jellyfin. */
        data class Code(val code: String) : Step

        /** The account can use more than one server. */
        data class Which(val servers: List<PlexServer>) : Step

        /** It stopped, and trying again is all that is left: [retry]. */
        data object Stuck : Step

        /** Everything there is to save. */
        data class Done(val source: Source) : Step
    }

    /** [error] says what went wrong with the step before, in words fit to show. */
    data class State(val step: Step = Step.Busy, val error: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var kind = SourceKind.PLEX
    private var again: Source? = null
    private var job: Job? = null

    /** What the user goes back to from a code: the login it stands in for. */
    private var who: Step.Who? = null

    /** The Plex account's token, from when it is linked until the next [begin]. */
    private var plexAccount: String? = null

    /**
     * Starts over. [again] is what is known already: the provider that has to be signed in to once
     * more, or one that was filled in on a phone and didn't work. Null for a new one.
     */
    fun begin(kind: SourceKind, again: Source? = null) {
        this.kind = kind
        this.again = again
        plexAccount = null
        when {
            kind == SourceKind.PLEX -> linkPlex()
            kind.isMediaServer && again != null -> reach(again.url)
            else -> look(typed = again?.url.orEmpty())
        }
    }

    fun stop() {
        job?.cancel()
    }

    // ---- Where ----

    /** Lists what is on the network, while an address can be typed as well. */
    fun look(typed: String = "", error: String? = null) {
        job?.cancel()
        _state.value = State(Step.Where(typed = typed), error)
        job = scope.launch {
            try {
                nearby(kind).collect { one -> where { it.copy(found = it.found + one) } }
            } catch (_: IOException) {
                // Not on a network. The box to type an address in is still there.
            }
            where { it.copy(looking = false) }
        }
    }

    private fun where(change: (Step.Where) -> Step.Where) {
        val now = _state.value
        (now.step as? Step.Where)?.let { _state.value = now.copy(step = change(it)) }
    }

    fun pick(one: Nearby) = reach(one.address, one.answeredFrom)

    /** Goes to the server at [typed], or at [otherwise] if there is nothing there. */
    fun reach(typed: String, otherwise: String? = null) = work({ look(typed, it) }) {
        if (kind == SourceKind.HDHOMERUN) return@work done(devices.provider(tuners.find(typed), replacing = again))
        val address = try {
            jellyfin.findServer(kind, typed)
        } catch (e: JellyfinException) {
            jellyfin.findServer(kind, otherwise ?: throw e)
        }
        val offersCode = kind == SourceKind.JELLYFIN && jellyfin.quickConnectAvailable(address)
        _state.value = State(Step.Who(address, offersCode, again?.username.orEmpty()))
    }

    // ---- Who ----

    fun signIn(username: String, password: String) {
        val asked = _state.value.step as? Step.Who ?: return
        work({ _state.value = State(asked.copy(username = username), it) }) {
            done(jellyfin.signIn(kind, asked.address, username, password))
        }
    }

    /** Jellyfin's Quick Connect: the user approves this device where they are signed in already. */
    fun useCode() {
        val asked = _state.value.step as? Step.Who ?: return
        who = asked
        work({ _state.value = State(asked, it) }) {
            repeat(CODES) {
                val started = jellyfin.quickConnectStart(asked.address)
                _state.value = State(Step.Code(started.code))
                val login = answer(QUICK_CONNECT_SECONDS) {
                    try {
                        Answer(jellyfin.quickConnectPoll(asked.address, started.secret))
                    } catch (_: JellyfinApi.QuickConnectExpiredException) {
                        null
                    }
                }
                if (login != null) return@work done(login)
            }
            throw JellyfinApi.QuickConnectExpiredException()
        }
    }

    fun usePassword() {
        job?.cancel()
        _state.value = State(who ?: return)
    }

    /** Goes on from [Step.Stuck]. Someone who has typed their code doesn't have to type another. */
    fun retry() = linkPlex()

    private fun linkPlex() = work({ _state.value = State(Step.Stuck, it) }) {
        val account = plexAccount ?: linkedAccount().also { plexAccount = it }
        val servers = try {
            plex.servers(account)
        } catch (e: ServerSignInException) {
            plexAccount = null
            throw e
        }
        val same = again?.let { old -> servers.firstOrNull { it.id == old.serverId } }
        val only = same ?: servers.singleOrNull()
        when {
            servers.isEmpty() -> {
                // The next try may be with another account.
                plexAccount = null
                throw PlexException("This Plex account has no server. Set one up first, or sign in with another account.")
            }
            only != null -> done(plex.connect(account, only))
            else -> _state.value = State(Step.Which(servers))
        }
    }

    /** The account's token, once the code has been typed at plex.tv. A code that runs out is replaced. */
    private suspend fun linkedAccount(): String {
        repeat(CODES) {
            val link = plex.startLink()
            _state.value = State(Step.Code(link.code))
            val token = answer(link.expiresInSeconds) {
                try {
                    Answer(plex.pollLink(link))
                } catch (_: PlexLinkExpiredException) {
                    null
                }
            }
            if (token != null) return token
        }
        throw PlexLinkExpiredException()
    }

    fun choose(server: PlexServer) {
        val servers = (_state.value.step as? Step.Which)?.servers ?: return
        val account = plexAccount ?: return
        work({ _state.value = State(Step.Which(servers), it) }) { done(plex.connect(account, server)) }
    }

    // ---- The rest ----

    /** What came back from asking about a code. Null inside it means "not yet". */
    private class Answer<T>(val value: T?)

    /**
     * Keeps asking about a code until there is something to show for it. Null when [ask] says that
     * the code has run out, or when it must have: a server that has gone away never says so.
     */
    private suspend fun <T : Any> answer(seconds: Int, ask: suspend () -> Answer<T>?): T? = withTimeoutOrNull(seconds * 1_000L) {
        while (true) {
            delay(askEveryMillis)
            val answer = try {
                ask() ?: return@withTimeoutOrNull null
            } catch (_: IOException) {
                continue
            } catch (_: PlexException) {
                continue
            } catch (_: JellyfinException) {
                // No answer just now. The user may well be typing the code all the same.
                continue
            }
            answer.value?.let { return@withTimeoutOrNull it }
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    private suspend fun done(login: ServerLogin) = done(devices.provider(kind, login, replacing = again))

    private fun done(source: Source) {
        handedOver = false
        _state.value = State(Step.Done(source))
    }

    private var handedOver = false

    /** True once for every [Step.Done], so that a screen which is drawn anew doesn't save it a second time. */
    fun handOver(): Boolean = !handedOver.also { handedOver = true }

    private fun work(whenItFails: (String) -> Unit, block: suspend () -> Unit) {
        job?.cancel()
        _state.value = State(Step.Busy)
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                whenItFails(e.message ?: "That didn't work. Try again in a moment.")
            }
        }
    }

    private companion object {
        /** How many codes to go through before nobody seems to be there. */
        const val CODES = 3
        const val QUICK_CONNECT_SECONDS = 10 * 60
    }
}
