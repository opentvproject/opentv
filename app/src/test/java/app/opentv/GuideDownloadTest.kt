/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.remote.GuideDownload
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertThrows
import org.junit.Test

/** How long the download of a guide may take. */
class GuideDownloadTest {

    private fun download(server: FakeHttpServer, client: OkHttpClient.Builder) = runBlocking {
        GuideDownload(client.build(), Request.Builder().url(server.url).build()).read { it.bufferedReader().readText() }
    }

    @Test
    fun `a guide that keeps coming may take longer than other downloads`() {
        val server = FakeHttpServer {
            Response(stream = { out ->
                repeat(8) {
                    Thread.sleep(100)
                    out.write("part ".toByteArray())
                    out.flush()
                }
            })
        }
        server.use {
            assertThat(download(it, OkHttpClient.Builder().callTimeout(400, TimeUnit.MILLISECONDS))).isEqualTo("part ".repeat(8))
        }
    }

    @Test
    fun `a guide that stops coming is given up on`() {
        val over = CountDownLatch(1)
        val server = FakeHttpServer { Response(body = "part ".toByteArray(), stream = { over.await(20, TimeUnit.SECONDS) }) }
        server.use {
            assertThrows(IOException::class.java) { download(it, OkHttpClient.Builder().readTimeout(300, TimeUnit.MILLISECONDS)) }
            over.countDown()
        }
    }
}
