/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import android.app.Application
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The connection test at a provider whose name has an address that leads nowhere, too (issue #153). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class NetworkProbeTest {

    private val app: Application = RuntimeEnvironment.getApplication()
    private val server = FakeHttpServer { FakeHttpServer.Response(200, "here") }
    private val works = InetAddress.getByName("127.0.0.1")
    private val leadsNowhere = InetAddress.getByName("127.0.0.2")
    private val bothTried = CountDownLatch(1)

    @After
    fun tidyUp() = server.close()

    /** Gets through to [works] once the other one has been tried as well, where nobody ever answers. */
    private inner class TestSocket : Socket() {
        private val closed = CountDownLatch(1)

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            if ((endpoint as InetSocketAddress).address == works) {
                bothTried.await(LIMIT_SECONDS, TimeUnit.SECONDS)
                return super.connect(endpoint, timeout)
            }
            bothTried.countDown()
            closed.await(LIMIT_SECONDS, TimeUnit.SECONDS)
            throw SocketException("Socket closed")
        }

        override fun close() {
            super.close()
            closed.countDown()
        }
    }

    private val sockets = object : SocketFactory() {
        override fun createSocket(): Socket = TestSocket()
        override fun createSocket(host: String, port: Int) = error("not used")
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) = error("not used")
        override fun createSocket(host: InetAddress, port: Int) = error("not used")
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int) = error("not used")
    }

    /** Counted from when the other one was tried, a slow way to the provider would pass for a fast one. */
    @Test
    fun `the address that answered is the one that is timed`() = runBlocking<Unit> {
        val client = OkHttpClient.Builder()
            .fastFallback(true)
            .dns(object : Dns { override fun lookup(hostname: String) = listOf(works, leadsNowhere) })
            .socketFactory(sockets)
            .callTimeout(LIMIT_SECONDS, TimeUnit.SECONDS)
            .build()
        val result = NetworkProbe(app, client).portal(1, "Provider", "http://provider.test:${server.port}/", "OpenTV")
        assertThat(result.ok).isTrue()
        assertThat(bothTried.count).isEqualTo(0)
        // The other one is tried a quarter of a second after the first.
        assertThat(result.connectMillis).isAtLeast(200)
    }

    private companion object {
        const val LIMIT_SECONDS = 10L
    }
}
