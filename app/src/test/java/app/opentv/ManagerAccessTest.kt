/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.pairing.AttemptLimiter
import app.opentv.pairing.ManagerServer
import com.google.common.truth.Truth.assertThat
import java.security.SecureRandom
import org.junit.Test

/**
 * The channel manager's access controls. The manager accepts provider and NAS credentials
 * through the browser, so its token is a real credential: it has to be long, random, and no
 * use after a handful of wrong guesses.
 */
class ManagerAccessTest {

    @Test
    fun `manager tokens carry at least 128 bits of entropy`() {
        val token = ManagerServer.generateToken(SecureRandom())

        assertThat(ManagerServer.TOKEN_BYTES).isAtLeast(16)
        assertThat(token).hasLength(ManagerServer.TOKEN_BYTES * 2)
        assertThat(token).matches("[0-9a-f]+")
        // The hex really decodes back to that many random bytes.
        val bytes = ByteArray(token.length / 2) { i ->
            token.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        assertThat(bytes).hasLength(ManagerServer.TOKEN_BYTES)
    }

    @Test
    fun `manager tokens differ between sessions`() {
        val random = SecureRandom()
        assertThat(ManagerServer.generateToken(random))
            .isNotEqualTo(ManagerServer.generateToken(random))
    }

    @Test
    fun `wrong attempts below the limit do not lock`() {
        val limiter = AttemptLimiter()

        repeat(AttemptLimiter.MAX_ATTEMPTS - 1) {
            assertThat(limiter.recordWrongAttempt()).isFalse()
        }
        assertThat(limiter.lockedOut).isFalse()
        assertThat(limiter.wrongAttempts).isEqualTo(AttemptLimiter.MAX_ATTEMPTS - 1)
    }

    @Test
    fun `the attempt that reaches the limit locks, and it stays locked`() {
        val limiter = AttemptLimiter()

        repeat(AttemptLimiter.MAX_ATTEMPTS - 1) { limiter.recordWrongAttempt() }
        assertThat(limiter.recordWrongAttempt()).isTrue()
        assertThat(limiter.lockedOut).isTrue()

        // The server closes itself at this point, so there is no route left on which even
        // the correct token could be presented — the gate cannot be talked out of it.
        assertThat(limiter.recordWrongAttempt()).isTrue()
        assertThat(limiter.lockedOut).isTrue()
    }

    @Test
    fun `reset starts the count again for a new session`() {
        val limiter = AttemptLimiter()
        repeat(AttemptLimiter.MAX_ATTEMPTS) { limiter.recordWrongAttempt() }
        assertThat(limiter.lockedOut).isTrue()

        limiter.reset()

        assertThat(limiter.lockedOut).isFalse()
        assertThat(limiter.wrongAttempts).isEqualTo(0)
    }
}
