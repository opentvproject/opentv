/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertWithMessage
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A provider that allows one connection refuses the next channel for as long as the last one is still open. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChannelChangeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Down to nothing once the player has read all that the first channel sends, and is waiting for more. */
    private val reads = CountDownLatch(2)
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val answer = chain.proceed(chain.request())
        val counted = object : ForwardingSource(answer.body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                reads.countDown()
                return super.read(sink, byteCount)
            }
        }
        answer.newBuilder().body(counted.buffer().asResponseBody()).build()
    }.build()
    private val player = PlayerController(context, scope, http, sound = null)

    @After
    fun tearDown() {
        player.release()
        scope.cancel()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    }

    /** A picture that stands still is when people change channels, and then nothing wakes up whoever is reading it. */
    @Test
    fun `a channel that has gone quiet is hung up on before the next one is asked for`() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { provider ->
            val firstEnded = CountDownLatch(1)
            val endedInTime = CompletableFuture<Boolean>()
            thread(isDaemon = true) {
                val first = provider.accept()
                first.readRequest()
                first.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\na little".toByteArray())
                thread(isDaemon = true) {
                    runCatching { while (first.getInputStream().read() >= 0) Unit }
                    firstEnded.countDown()
                }
                provider.accept().use { endedInTime.complete(firstEnded.await(2, TimeUnit.SECONDS)) }
                first.close()
            }
            play(provider, 1)
            waitUntil("the first channel") { reads.count == 0L }
            play(provider, 2)
            waitUntil("the second channel") { endedInTime.isDone }
            assertWithMessage("first channel hung up on").that(endedInTime.get()).isTrue()
        }
    }

    private fun play(provider: ServerSocket, id: Int) = player.play(
        PlayerController.Request("http://127.0.0.1:${provider.localPort}/$id", title = "Channel $id", userAgent = "Test"),
        debounce = false,
    )

    private fun Socket.readRequest() = getInputStream().bufferedReader().let { while (it.readLine().isNotEmpty()) Unit }

    private fun waitUntil(what: String, there: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!there()) {
            check(System.nanoTime() < deadline) { "Waited in vain for $what" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(5)
        }
    }
}
