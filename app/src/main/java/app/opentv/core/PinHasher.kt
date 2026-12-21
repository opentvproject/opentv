/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Hashing for the parental-controls PIN, kept apart from [AppSettings] so the formats can be
 * tested without a device.
 *
 * ## Current format
 *
 * `pbkdf2-sha256$<iterations>$<salt hex>$<key hex>` — PBKDF2 (RFC 8018) with HMAC-SHA-256,
 * a fresh 16-byte [SecureRandom] salt per PIN and a 32-byte derived key. The salt living
 * inside the stored string is what makes it per-install: two televisions with the same PIN
 * store different strings, and a copied hash cannot be precomputed against.
 *
 * PBKDF2 is worked by hand over [Mac] rather than via `SecretKeyFactory`
 * ("PBKDF2WithHmacSHA256" only exists from API 26, and this app still runs on API 23), so the
 * one code path runs everywhere and can be checked against the published test vectors.
 *
 * ## Legacy format
 *
 * Before this, the stored value was a bare 64-character hex string: one round of SHA-256 over
 * a fixed app-wide prefix. [verify] still recognises it and reports [Result.MatchLegacy] for a
 * correct PIN, so [AppSettings] can re-hash and replace it on the spot; a stored value in
 * neither format is [Result.Invalid] and never verifies.
 */
object PinHasher {

    /** Outcome of checking a PIN against a stored value. */
    sealed interface Result {
        /** The PIN matches a current-format hash. */
        data object Match : Result

        /** The PIN matches a legacy-format hash; the caller should store [hash] instead. */
        data object MatchLegacy : Result

        /** The PIN does not match. */
        data object NoMatch : Result

        /** The stored value is in neither format (or is corrupt). Never a match. */
        data object Invalid : Result
    }

    /**
     * PBKDF2 iteration count. Verification happens once, when a settings screen opens, so the
     * cost is paid rarely; 100k rounds of HMAC-SHA-256 is a fraction of a second even on a
     * cheap TV box, and it is what makes a copied hash expensive to brute-force offline.
     */
    const val ITERATIONS = 100_000

    private const val SALT_BYTES = 16
    private const val KEY_BYTES = 32
    private const val PREFIX = "pbkdf2-sha256"

    /** What the pre-PBKDF2 code hashed: one SHA-256 round over this fixed prefix plus the PIN. */
    private const val LEGACY_PREFIX = "opentv-pin:"

    private val legacyFormat = Regex("[0-9a-f]{64}")

    /** A current-format stored value for [pin], with a fresh random salt. */
    fun hash(pin: String, random: SecureRandom = SecureRandom()): String {
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val key = pbkdf2Sha256(pin.toByteArray(Charsets.UTF_8), salt, ITERATIONS)
        return "$PREFIX\$$ITERATIONS\$${salt.toHex()}\$${key.toHex()}"
    }

    /**
     * Checks [pin] against a stored value in either format. Comparisons are constant-time
     * ([MessageDigest.isEqual]); anything unparseable is [Result.Invalid], never a match and
     * never an exception.
     */
    fun verify(pin: String, stored: String): Result {
        if (stored.isBlank()) return Result.Invalid
        return runCatching {
            when {
                stored.startsWith("$PREFIX\$") -> verifyCurrent(pin, stored)
                legacyFormat.matches(stored) -> {
                    val presented = legacyHash(pin).toByteArray(Charsets.US_ASCII)
                    val expected = stored.toByteArray(Charsets.US_ASCII)
                    if (MessageDigest.isEqual(presented, expected)) Result.MatchLegacy else Result.NoMatch
                }
                else -> Result.Invalid
            }
        }.getOrDefault(Result.Invalid)
    }

    private fun verifyCurrent(pin: String, stored: String): Result {
        val parts = stored.split('$')
        if (parts.size != 4) return Result.Invalid
        val iterations = parts[1].toIntOrNull() ?: return Result.Invalid
        if (iterations <= 0) return Result.Invalid
        val salt = parts[2].hexToBytes() ?: return Result.Invalid
        val expected = parts[3].hexToBytes() ?: return Result.Invalid
        if (salt.isEmpty() || expected.size != KEY_BYTES) return Result.Invalid
        val actual = pbkdf2Sha256(pin.toByteArray(Charsets.UTF_8), salt, iterations)
        return if (MessageDigest.isEqual(actual, expected)) Result.Match else Result.NoMatch
    }

    /** The legacy hash, kept only so existing installs can be recognised and upgraded. */
    fun legacyHash(pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest("$LEGACY_PREFIX:$pin".toByteArray(Charsets.UTF_8)).toHex()
    }

    /**
     * PBKDF2 (RFC 8018) with HMAC-SHA-256 as the PRF. The derived key is exactly one HMAC
     * long ([KEY_BYTES] == 32), so only block 1 is ever derived.
     */
    internal fun pbkdf2Sha256(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        require(iterations > 0) { "iterations must be positive" }
        val mac = Mac.getInstance("HmacSHA256")
        // SecretKeySpec refuses an empty key, but HMAC defines one: a key shorter than the
        // block size is zero-padded to 64 bytes, so an empty password is the all-zero key.
        // (An empty PIN should simply not match, not blow up the derivation.)
        mac.init(SecretKeySpec(if (password.isEmpty()) ByteArray(64) else password, "HmacSHA256"))
        // U1 = PRF(password, salt || INT32_BE(1)); each later U is the PRF of the one before,
        // XORed into the result. Mac.doFinal resets the Mac, ready for the next round.
        var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val result = u.copyOf()
        for (round in 1 until iterations) {
            u = mac.doFinal(u)
            for (i in result.indices) {
                result[i] = (result[i].toInt() xor u[i].toInt()).toByte()
            }
        }
        return result
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.hexToBytes(): ByteArray? {
        if (length % 2 != 0) return null
        val out = ByteArray(length / 2)
        for (i in out.indices) {
            val hi = Character.digit(this[i * 2], 16)
            val lo = Character.digit(this[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
