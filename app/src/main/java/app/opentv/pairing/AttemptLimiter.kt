/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.pairing

/**
 * Counts wrong access attempts against one of the LAN servers and calls time on them.
 *
 * This is the rule [app.opentv.sync.SyncServer] has always run for its sharing code, factored
 * out so [ManagerServer] runs exactly the same one rather than a near copy: attempts are
 * counted per session, the counter resets when a session starts, and the attempt that reaches
 * [MAX_ATTEMPTS] locks the gate — the server then closes itself, so even the correct token is
 * no use until someone reopens the screen on the TV and starts a new session.
 */
class AttemptLimiter(private val maxAttempts: Int = MAX_ATTEMPTS) {

    var wrongAttempts: Int = 0
        private set

    /** True once the limit has been reached; stays true until [reset]. */
    val lockedOut: Boolean
        get() = wrongAttempts >= maxAttempts

    /**
     * Records one wrong attempt. Returns true when this attempt reached the limit, which is
     * the caller's cue to refuse the request and close the server.
     */
    fun recordWrongAttempt(): Boolean {
        wrongAttempts++
        return lockedOut
    }

    /** Starts the count again. Called when a new session starts. */
    fun reset() {
        wrongAttempts = 0
    }

    companion object {
        /** The same allowance SyncServer gives its sharing code: five wrong tries, then stop. */
        const val MAX_ATTEMPTS = 5
    }
}
