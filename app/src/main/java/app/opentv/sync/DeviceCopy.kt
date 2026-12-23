/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sync

import android.content.Context
import app.opentv.core.LanAnnouncement
import app.opentv.core.LanDiscovery
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Copying everything that is set up on one device to another one over the home network: the providers
 * with their logins, the settings, and all else a backup holds.
 *
 * Because of the logins it doesn't go the way the watch history does, where the code is part of a
 * plain web address. The device that has the settings shows a code of [CODE_DIGITS] digits. The other
 * one, where that is typed in, does two requests:
 *
 * 1. `POST /copy/hello` with its message of [CodeAgreement]; the answer is the first device's message.
 * 2. `POST /copy/take` with its proof; the answer is the backup, zipped and encrypted with the key that
 *    only two devices with the same code have.
 *
 * Both messages and the proof are in hexadecimal. So nobody else on the network can read the copy, or
 * try out codes on what they overheard, and a wrong code gets nothing.
 */
internal object DeviceCopy {

    /** Longer than the code for the watch history, which tells the two apart when one is typed in. */
    const val CODE_DIGITS = 8

    const val HELLO = "/copy/hello"
    const val TAKE = "/copy/take"

    /** What the two sides are called while they agree on a key. */
    const val TAKER = "opentv-taker"
    const val GIVER = "opentv-giver"

    fun isCodeForAll(code: String): Boolean = code.length == CODE_DIGITS

    /** [key] is good for one text only. */
    fun seal(key: ByteArray, text: String): ByteArray {
        val zipped = ByteArrayOutputStream()
        GZIPOutputStream(zipped).use { it.write(text.toByteArray()) }
        return cipher(Cipher.ENCRYPT_MODE, key).doFinal(zipped.toByteArray())
    }

    /** Throws if [sealed] was made with another key, or changed on its way. */
    fun open(key: ByteArray, sealed: ByteArray): String =
        GZIPInputStream(ByteArrayInputStream(cipher(Cipher.DECRYPT_MODE, key).doFinal(sealed))).use { it.readBytes().toString(Charsets.UTF_8) }

    /** A fixed start value is right here, as no key is used twice. */
    private fun cipher(mode: Int, key: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, ByteArray(12)))
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /** Null if [text] isn't hexadecimal. */
    fun bytes(text: String): ByteArray? {
        val clean = text.trim()
        if (clean.length % 2 != 0) return null
        return ByteArray(clean.length / 2) { i ->
            val high = Character.digit(clean[2 * i], 16)
            val low = Character.digit(clean[2 * i + 1], 16)
            if (high < 0 || low < 0) return null
            (high * 16 + low).toByte()
        }
    }
}

/** A device that is sharing right now: [everything], or its watch history only. */
data class SharingDevice(val name: String, val host: String, val port: Int, val everything: Boolean) {
    val address: String get() = "$host:$port"
}

/** Finds the devices at home that are sharing. */
class SharingDevices(context: Context) : LanDiscovery<SharingDevice>(context, SERVICE) {

    override fun read(serviceName: String, host: String, port: Int, attributes: Map<String, ByteArray?>): SharingDevice? {
        // An IPv6 address would need a bracket and a zone, and a device that shares names its IPv4 one.
        if (':' in host || port <= 0) return null
        fun text(key: String) = attributes[key]?.toString(Charsets.UTF_8)?.trim()?.ifEmpty { null }
        return SharingDevice(text(NAME) ?: serviceName.ifBlank { host }, host, port, text(ALL) == "1")
    }

    override fun arrange(found: Collection<SharingDevice>) = found.sortedBy { it.name.lowercase() }

    companion object {
        private const val SERVICE = "_opentv._tcp"

        /** "1" where everything is to be had. */
        private const val ALL = "all"
        private const val NAME = "name"

        /**
         * Makes this device, called [name], one of those that are found, until the result is closed.
         *
         * The service isn't called [name] alone, as Android TV has one of that name already: for its remote
         * control. Android 14 doesn't put up a second one with it, even of another kind, and says nothing.
         */
        fun announce(context: Context, name: String, port: Int, everything: Boolean): Closeable =
            LanAnnouncement(context, SERVICE, "OpenTV $name", port, mapOf(NAME to name.take(60), ALL to if (everything) "1" else "0"))
    }
}
