/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.ServiceLocator
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import okhttp3.Dns
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class HappyEyeballsTest {
    @Test
    fun `catalogue streams and images bypass a stalled IPv6 connection`() {
        val graph = ServiceLocator.Graph(ApplicationProvider.getApplicationContext())
        try {
            FakeHttpServer { FakeHttpServer.Response(200, "connected") }.use { server ->
                for ((index, base) in listOf(graph.httpClient, graph.streamingHttpClient, graph.imageHttpClient).withIndex()) {
                    val sockets = StalledIpv6Sockets()
                    val client = base.newBuilder()
                        .dns(object : Dns {
                            override fun lookup(hostname: String) =
                                listOf(InetAddress.getByName("::1"), InetAddress.getByName("127.0.0.1"))
                        })
                        .proxy(Proxy.NO_PROXY)
                        .socketFactory(sockets)
                        .retryOnConnectionFailure(false)
                        .apply { networkInterceptors().clear() }
                        .build()
                    try {
                        val request = Request.Builder()
                            .url("http://dual-stack.test:${server.port}")
                            .post("hello".toRequestBody())
                            .build()
                        client.newCall(request).execute().use {
                            assertThat(it.body!!.string()).isEqualTo("connected")
                        }
                        assertThat(sockets.fallbackWhileIpv6Pending.get()).isTrue()
                        assertThat(server.requests).hasSize(index + 1)
                        assertThat(server.requests.last().method).isEqualTo("POST")
                        assertThat(server.requests.last().body).isEqualTo("hello")
                    } finally {
                        sockets.release.countDown()
                        client.connectionPool.evictAll()
                    }
                }
            }
        } finally {
            graph.closeDatabase()
        }
    }

    private class StalledIpv6Sockets : SocketFactory() {
        val release = CountDownLatch(1)
        val fallbackWhileIpv6Pending = AtomicBoolean()
        private val ipv6Pending = AtomicBoolean()

        override fun createSocket(): Socket = object : Socket() {
            private var ipv6 = false

            override fun connect(endpoint: SocketAddress, timeout: Int) {
                ipv6 = (endpoint as InetSocketAddress).address is Inet6Address
                if (ipv6) {
                    ipv6Pending.set(true)
                    try {
                        release.await(5, TimeUnit.SECONDS)
                    } finally {
                        ipv6Pending.set(false)
                    }
                    throw SocketException("Simulated stalled IPv6 route")
                }
                fallbackWhileIpv6Pending.set(ipv6Pending.get())
                super.connect(endpoint, timeout)
            }

            override fun close() {
                super.close()
                if (ipv6) release.countDown()
            }
        }

        override fun createSocket(host: String, port: Int): Socket = error("Unconnected sockets only")
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
            error("Unconnected sockets only")
        override fun createSocket(host: InetAddress, port: Int): Socket = error("Unconnected sockets only")
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
            error("Unconnected sockets only")
    }
}
