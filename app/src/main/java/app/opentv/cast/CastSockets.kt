/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import app.opentv.pairing.PairingHttp
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Opens the TLS connection to a Cast device.
 *
 * A Cast device signs its own certificate, fresh every day or two, so there is no authority to
 * check it against and no name in it to match: every Cast sender accepts it as presented. What
 * is checked instead is that the address is on the local network — this connection is never
 * made to a host on the internet — and that the certificate is well formed, in date, and uses a
 * key of real strength. Nothing private goes down this connection: the stream address it
 * carries points back at this phone.
 */
object CastSockets {
    private const val CONNECT_TIMEOUT_MILLIS = 6_000

    /** For one that takes the call and then says nothing. */
    private const val GREETING_TIMEOUT_MILLIS = 8_000

    fun open(device: CastDevice, greetingTimeoutMillis: Int = GREETING_TIMEOUT_MILLIS): Socket {
        if (!PairingHttp.isPrivateAddress(device.host)) {
            throw IOException("${device.host} is not on the local network")
        }
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(DeviceTrust), null)
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(device.host, device.port), CONNECT_TIMEOUT_MILLIS)
            val tls = context.socketFactory.createSocket(plain, device.host, device.port, true) as SSLSocket
            tls.soTimeout = greetingTimeoutMillis
            tls.startHandshake()
            tls.soTimeout = 0
            return tls
        } catch (e: Exception) {
            runCatching { plain.close() }
            throw if (e is IOException) e else IOException(e)
        }
    }

    private object DeviceTrust : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("Not a server")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate")
            leaf.checkValidity()
            val strong = when (val key = leaf.publicKey) {
                is RSAPublicKey -> key.modulus.bitLength() >= 2048
                is ECPublicKey -> key.params.order.bitLength() >= 256
                else -> false
            }
            if (!strong) throw CertificateException("Weak device key")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
