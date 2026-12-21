/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The parental PIN hash formats. The derivation itself is checked against the published
 * PBKDF2-HMAC-SHA-256 test vectors, so a mistake in the hand-rolled loop cannot hide behind
 * the hash and verify sides agreeing with each other.
 */
class PinHasherTest {

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    @Test
    fun `pbkdf2 matches the published test vectors`() {
        // RFC 7914 section 11 vectors for PBKDF2-HMAC-SHA-256, first 32 bytes (one block).
        val password = "password".toByteArray(Charsets.UTF_8)
        val salt = "salt".toByteArray(Charsets.UTF_8)

        assertThat(PinHasher.pbkdf2Sha256(password, salt, 1).toHex())
            .isEqualTo("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b")
        assertThat(PinHasher.pbkdf2Sha256(password, salt, 2).toHex())
            .isEqualTo("ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43")
        assertThat(PinHasher.pbkdf2Sha256(password, salt, 4096).toHex())
            .isEqualTo("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a")
    }

    @Test
    fun `a new hash carries its format, iteration count, salt and key`() {
        val stored = PinHasher.hash("1234")

        val parts = stored.split('$')
        assertThat(parts).hasSize(4)
        assertThat(parts[0]).isEqualTo("pbkdf2-sha256")
        assertThat(parts[1]).isEqualTo(PinHasher.ITERATIONS.toString())
        assertThat(parts[2]).hasLength(32) // 16 salt bytes as hex
        assertThat(parts[3]).hasLength(64) // 32 key bytes as hex
    }

    @Test
    fun `the same pin hashes differently each time because the salt is random`() {
        assertThat(PinHasher.hash("1234")).isNotEqualTo(PinHasher.hash("1234"))
    }

    @Test
    fun `the correct pin verifies and a wrong one does not`() {
        val stored = PinHasher.hash("1234")

        assertThat(PinHasher.verify("1234", stored)).isEqualTo(PinHasher.Result.Match)
        assertThat(PinHasher.verify("4321", stored)).isEqualTo(PinHasher.Result.NoMatch)
        assertThat(PinHasher.verify("", stored)).isEqualTo(PinHasher.Result.NoMatch)
    }

    @Test
    fun `a legacy hash verifies as legacy, so it can be upgraded`() {
        val legacy = PinHasher.legacyHash("1234")

        assertThat(legacy).hasLength(64)
        assertThat(PinHasher.verify("1234", legacy)).isEqualTo(PinHasher.Result.MatchLegacy)
        assertThat(PinHasher.verify("4321", legacy)).isEqualTo(PinHasher.Result.NoMatch)
    }

    @Test
    fun `corrupted stored values are invalid, never a match`() {
        assertThat(PinHasher.verify("1234", "")).isEqualTo(PinHasher.Result.Invalid)
        assertThat(PinHasher.verify("1234", "not-a-hash")).isEqualTo(PinHasher.Result.Invalid)
        assertThat(PinHasher.verify("1234", "pbkdf2-sha256")).isEqualTo(PinHasher.Result.Invalid)
        assertThat(PinHasher.verify("1234", "pbkdf2-sha256\$abc\$00\$00"))
            .isEqualTo(PinHasher.Result.Invalid)
        assertThat(PinHasher.verify("1234", "pbkdf2-sha256\$100000\$zz\$00"))
            .isEqualTo(PinHasher.Result.Invalid)
        // A key of the wrong length is corruption, not a short key to compare against.
        assertThat(PinHasher.verify("1234", "pbkdf2-sha256\$100000\$00112233445566778899aabbccddeeff\$00"))
            .isEqualTo(PinHasher.Result.Invalid)
        // Uppercase hex is not the legacy format the old code wrote.
        assertThat(PinHasher.verify("1234", PinHasher.legacyHash("1234").uppercase()))
            .isEqualTo(PinHasher.Result.Invalid)
    }
}
