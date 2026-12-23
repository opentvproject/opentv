/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import app.opentv.radio.FakeStation
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertThrows
import org.junit.Test

/** A stopped player's connection is closed by the time the next stream is asked for. */
class StreamCallsTest {
    private val calls = StreamCalls()
    private val client = OkHttpClient.Builder().eventListener(calls).build()

    @Test
    fun `an endless stream ends when it is hung up on`() {
        FakeStation().use { station ->
            client.newCall(Request.Builder().url("${station.url}/1").build()).execute().use { answer ->
                val sound = answer.body!!.source()
                sound.skip(4_000)
                assertThat(station.open.get()).isEqualTo(1)
                calls.hangUp()
                assertThrows(IOException::class.java) { sound.skip(Long.MAX_VALUE) }
            }
            client.newCall(Request.Builder().url("${station.url}/2").build()).execute().close()
            assertThat(station.mostOpen.get()).isEqualTo(1)
        }
    }

    /** What takes the player longest by itself: its thread is waiting for data and can't be woken. */
    @Test
    fun `so does one that has gone quiet`() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val hungUp = CountDownLatch(1)
            thread(isDaemon = true) {
                server.accept().use { listener ->
                    listener.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\na little".toByteArray())
                    while (listener.getInputStream().read() >= 0) Unit
                    hungUp.countDown()
                }
            }
            val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/").build()
            val sound = client.newCall(request).execute().body!!.source()
            val reader = thread { runCatching { sound.skip(Long.MAX_VALUE) } }
            assertThat(hungUp.await(200, TimeUnit.MILLISECONDS)).isFalse()
            calls.hangUp()
            assertThat(hungUp.await(5, TimeUnit.SECONDS)).isTrue()
            reader.join()
        }
    }

    @Test
    fun `hanging up leaves what is asked for afterwards alone`() {
        FakeHttpServer { FakeHttpServer.Response(200, "hello") }.use { server ->
            val request = Request.Builder().url(server.url).build()
            assertThat(client.newCall(request).execute().use { it.body!!.string() }).isEqualTo("hello")
            calls.hangUp()
            assertThat(client.newCall(request).execute().use { it.body!!.string() }).isEqualTo("hello")
        }
    }
}
