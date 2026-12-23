/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sync

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.math.ec.ECPoint
import org.bouncycastle.math.ec.custom.sec.SecP256R1Curve

/**
 * Makes a key that only two devices have which were told the same short code: SPAKE2, as in RFC 9382,
 * on P-256 with SHA-256.
 *
 * A code of six digits is no key by itself. Whatever is encrypted with it can be tried with all the
 * million codes there are. Here nobody who listens has anything to try them on, and whoever poses as
 * one of the two devices finds out about one code each time, and not about the others.
 *
 * Each side makes one of these, sends its [message], and gives the other's to [agree].
 *
 * @param first the two have to be told apart: one is the first and the other isn't.
 */
internal class CodeAgreement(
    private val first: Boolean,
    private val firstName: String,
    private val secondName: String,
    /** The code as a number, see [numberFor]. */
    private val code: BigInteger,
    /** Known to this side only, and good for one time. */
    private val secret: BigInteger = randomNumber(),
) {
    private val mine: ECPoint = G.multiply(secret).add((if (first) M else N).multiply(code)).normalize()

    val message: ByteArray = mine.getEncoded(false)

    /**
     * @property key 128 bits.
     * @property proof shows the other side that this one had the right code.
     * @property expected what the other side's proof has to be.
     */
    class Agreed(val key: ByteArray, val proof: ByteArray, val expected: ByteArray)

    /** The key, if the other side had the same code: that shows in its proof. Null if [theirs] is no message of this kind. */
    fun agree(theirs: ByteArray): Agreed? {
        // Refuses what isn't on the curve.
        val other = runCatching { CURVE.decodePoint(theirs) }.getOrNull()?.takeUnless { it.isInfinity } ?: return null
        val shared = other.subtract((if (first) N else M).multiply(code)).multiply(secret).normalize()
        if (shared.isInfinity) return null
        val transcript = ByteArrayOutputStream().apply {
            for (part in listOf(
                firstName.toByteArray(),
                secondName.toByteArray(),
                (if (first) mine else other).getEncoded(false),
                (if (first) other else mine).getEncoded(false),
                shared.getEncoded(false),
                code.toBytes(),
            )) {
                write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(part.size.toLong()).array())
                write(part)
            }
        }.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(transcript)
        // HKDF, for no more than one block of it.
        val proofs = hmac(hmac(ByteArray(32), digest.copyOfRange(16, 32)), "ConfirmationKeys".toByteArray() + 1)
        val ofFirst = hmac(proofs.copyOfRange(0, 16), transcript)
        val ofSecond = hmac(proofs.copyOfRange(16, 32), transcript)
        return Agreed(digest.copyOfRange(0, 16), if (first) ofFirst else ofSecond, if (first) ofSecond else ofFirst)
    }

    companion object {
        private val CURVE = SecP256R1Curve()

        private fun point(hex: String): ECPoint = CURVE.decodePoint(BigInteger(hex, 16).toByteArray().takeLast(33).toByteArray())
        private val G = point("036b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296")
        private val M = point("02886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f")
        private val N = point("03d8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292b49")

        /**
         * [code] as a number for the curve. A plain hash is enough: a code lives for some minutes, and
         * there is nothing to try others on.
         */
        fun numberFor(code: String): BigInteger =
            BigInteger(1, MessageDigest.getInstance("SHA-512").digest("OpenTV code $code".toByteArray())).mod(CURVE.order)

        private fun randomNumber(): BigInteger {
            val random = SecureRandom()
            while (true) {
                val number = BigInteger(256, random)
                if (number.signum() > 0 && number < CURVE.order) return number
            }
        }

        private fun BigInteger.toBytes(): ByteArray = toByteArray().let { bytes ->
            ByteArray(32).also { bytes.takeLast(32).toByteArray().copyInto(it, 32 - minOf(32, bytes.size)) }
        }

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
    }
}
