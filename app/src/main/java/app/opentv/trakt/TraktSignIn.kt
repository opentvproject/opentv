/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** How far a viewer has got with signing in. */
sealed interface TraktSignInState {
    data object AskingForCode : TraktSignInState

    /** Waiting for the viewer to go to [address], on a phone or a computer, and type in [code]. */
    data class ShowCode(
        val code: String,
        val address: String,
        /** The address with the code in it already. */
        val link: String,
        /** When the code runs out, by the clock that counts from when the device was switched on. */
        val endsAtElapsedMillis: Long,
    ) : TraktSignInState

    data object SignedIn : TraktSignInState

    /** The viewer said no on Trakt's page. */
    data object Denied : TraktSignInState

    /** One code after another ran out: nobody seems to be there any more. */
    data object GaveUp : TraktSignInState
    data class Failed(val problem: TraktProblem, val code: Int?) : TraktSignInState
}

/**
 * Signs a viewer in without a password being typed on the TV: Trakt gives a short code, the viewer
 * enters it on Trakt's own page, and this asks every few seconds whether they have.
 */
internal class TraktSignIn(
    private val client: TraktClient,
    /** Keeps the tokens. */
    private val signedIn: suspend (TokenAnswer) -> Unit,
    private val elapsed: () -> Long,
) {
    fun run(): Flow<TraktSignInState> = flow {
        emit(TraktSignInState.AskingForCode)
        repeat(CODES) {
            val code = try {
                client.deviceCode()
            } catch (e: TraktException) {
                emit(TraktSignInState.Failed(e.problem, e.code))
                return@flow
            }
            val endsAt = elapsed() + code.expiresInSeconds * 1_000
            val address = code.address.trimEnd('/')
            emit(TraktSignInState.ShowCode(code.userCode, address, "$address/${code.userCode}", endsAt))
            val end = waitFor(code, endsAt)
            if (end != null) {
                emit(end)
                return@flow
            }
        }
        emit(TraktSignInState.GaveUp)
    }

    /** How it ended, or null if the code ran out and a new one is needed. */
    private suspend fun waitFor(code: DeviceCode, endsAt: Long): TraktSignInState? {
        var pause = code.intervalSeconds.coerceAtLeast(1) * 1_000
        while (elapsed() + pause < endsAt) {
            delay(pause)
            val answer = try {
                // A yes is given once. If the viewer leaves the page just then, it still has to count.
                withContext(NonCancellable) {
                    client.codeAnswer(code).also { if (it is CodeAnswer.Approved) signedIn(it.tokens) }
                }
            } catch (e: TraktException) {
                // The Wi-Fi dropped, or Trakt stumbled. The code is still good.
                if (e.problem == TraktProblem.UNREACHABLE || e.problem == TraktProblem.TROUBLE) continue
                return TraktSignInState.Failed(e.problem, e.code)
            }
            when (answer) {
                is CodeAnswer.Approved -> return TraktSignInState.SignedIn
                CodeAnswer.Denied -> return TraktSignInState.Denied
                CodeAnswer.Dead -> return null
                CodeAnswer.SlowDown -> pause += SLOWER_MILLIS
                CodeAnswer.Waiting -> Unit
            }
        }
        return null
    }

    private companion object {
        /** A code lasts ten minutes. After an hour the page has been left standing. */
        const val CODES = 6
        const val SLOWER_MILLIS = 5_000L
    }
}
