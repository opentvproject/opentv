/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import okio.ByteString
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

/**
 * Turns the provider's addresses into something only this object can read again, to be part of the
 * addresses that a television is given.
 *
 * A television tells everything on the network that asks what it is playing, down to the address, and
 * a provider's address has the login in it. An address that wasn't sealed here is refused, so nobody
 * who sees one can have the phone fetch anything else.
 *
 * The same address always comes out the same, because players tell a channel's pieces apart by that.
 */
internal class SealedAddresses {
    private val key = SecretKeySpec(random(16), "AES")
    private val stamp = random(32).toByteString()

    fun seal(url: String): String {
        val text = url.encodeUtf8()
        val mark = text.hmacSha256(stamp).substring(0, MARK_BYTES)
        val hidden = cipher(Cipher.ENCRYPT_MODE, mark).doFinal(text.toByteArray())
        return (mark.toByteArray() + hidden).toByteString().base64Url().trimEnd('=')
    }

    /** The address in [sealed], or null if it isn't one of this object's. */
    fun open(sealed: String?): String? {
        val bytes = sealed?.decodeBase64()?.takeIf { it.size > MARK_BYTES } ?: return null
        val mark = bytes.substring(0, MARK_BYTES)
        val text = cipher(Cipher.DECRYPT_MODE, mark).doFinal(bytes.substring(MARK_BYTES).toByteArray()).toByteString()
        return if (text.hmacSha256(stamp).startsWith(mark)) text.utf8() else null
    }

    private fun cipher(mode: Int, mark: ByteString): Cipher =
        Cipher.getInstance("AES/CTR/NoPadding").apply { init(mode, key, IvParameterSpec(mark.toByteArray())) }

    private fun random(size: Int) = ByteArray(size).also { SecureRandom().nextBytes(it) }

    private companion object {
        const val MARK_BYTES = 16
    }
}
