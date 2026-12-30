/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sync

import android.app.Application
import app.opentv.R
import app.opentv.backup.BackupCodec
import app.opentv.backup.BackupFile
import app.opentv.backup.BackupSource
import app.opentv.data.model.SourceKind
import com.google.common.truth.Truth.assertThat
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.AEADBadTagException
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Two devices with one network between them, which is written down as a listener would hear it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class DeviceCopyTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val announced = CopyOnWriteArrayList<String>()
    private val server = SyncServer(scope) { session ->
        announced += "on ${session.port} ${session.everything}"
        Closeable { announced += "off" }
    }
    private val http = OkHttpClient()
    private val client = SyncClient(http)

    private val backup = BackupFile(
        createdAtMillis = 1,
        includesCredentials = true,
        sources = listOf(
            BackupSource(ref = 3, name = "Maison é", kind = SourceKind.XTREAM, url = "http://provider.invalid", username = "viewer-7", password = "s3cret-word"),
        ),
    )

    @After
    fun stop() {
        server.stop()
        scope.cancel()
    }

    private fun share(everything: Boolean = true): SyncServer.Session {
        if (everything) server.startCopy(BackupCodec.encode(backup)) else server.start("""{"version":4}""")
        return (server.state.value as SyncServer.State.Sharing).session
    }

    private fun wrong(code: String) = code.dropLast(1) + (if (code.last() == '9') '0' else code.last() + 1)

    private fun reasonOf(ask: suspend () -> Unit): Int =
        assertThrows(SyncFailure::class.java) { runBlocking { ask() } }.reason

    @Test
    fun `the other device gets everything, and again for the next one`() = runBlocking<Unit> {
        val session = share()
        assertThat(session.code).matches("[0-9]{8}")
        repeat(3) { assertThat(client.copy(session.address, session.code)).isEqualTo(backup) }
        assertThat(announced).containsExactly("on ${session.port} true")
        server.stop()
        assertThat(announced.last()).isEqualTo("off")
        assertThat(server.state.value).isEqualTo(SyncServer.State.Idle)
        assertThat(reasonOf { client.copy(session.address, session.code) }).isEqualTo(R.string.sync_error_unreachable)
    }

    @Test
    fun `whoever listens finds neither the logins nor the code`() = runBlocking<Unit> {
        val session = share()
        Wire(session.host, session.port).use { wire ->
            assertThat(client.copy("127.0.0.1:${wire.port}", session.code)).isEqualTo(backup)
            val heard = wire.heard()
            assertThat(heard).contains("/copy/take")
            for (it in listOf("s3cret-word", "viewer-7", "provider.invalid", session.code)) assertThat(heard).doesNotContain(it)
        }
    }

    @Test
    fun `a wrong code gets nothing, and the fifth one ends it`() = runBlocking<Unit> {
        val session = share()
        repeat(4) { assertThat(reasonOf { client.copy(session.address, wrong(session.code)) }).isEqualTo(R.string.sync_error_wrong_code) }
        assertThat(server.state.value).isEqualTo(SyncServer.State.Sharing(session))
        assertThat(reasonOf { client.copy(session.address, wrong(session.code)) }).isEqualTo(R.string.sync_error_unreachable)
        assertThat(server.state.value).isEqualTo(SyncServer.State.Failed(R.string.sync_error_codes))
        assertThat(reasonOf { client.copy(session.address, session.code) }).isEqualTo(R.string.sync_error_unreachable)
    }

    @Test
    fun `the right one starts the count again`() = runBlocking<Unit> {
        val session = share()
        repeat(3) {
            repeat(4) { reasonOf { client.copy(session.address, wrong(session.code)) } }
            assertThat(client.copy(session.address, session.code)).isEqualTo(backup)
        }
    }

    /** A guess can be made with the first step alone, so that has to count too. */
    @Test
    fun `asking again and again without proving anything ends it as well`() {
        val session = share()
        fun hello(): Int {
            val message = CodeAgreement(first = true, DeviceCopy.TAKER, DeviceCopy.GIVER, CodeAgreement.numberFor("00000000")).message
            val request = Request.Builder().url("http://${session.address}${DeviceCopy.HELLO}").post(DeviceCopy.hex(message).toRequestBody()).build()
            return http.newCall(request).execute().use { it.code }
        }
        assertThat(List(6) { hello() }).containsExactly(200, 200, 200, 200, 200, 403).inOrder()
        assertThat(server.state.value).isEqualTo(SyncServer.State.Failed(R.string.sync_error_codes))
    }

    @Test
    fun `everything isn't to be had the way the watch history is, and the other way round`() = runBlocking<Unit> {
        val all = share()
        assertThat(reasonOf { client.pull(all.address, all.code) }).isEqualTo(R.string.sync_error_unreachable)
        server.stop()

        val history = share(everything = false)
        assertThat(history.code).matches("[0-9]{6}")
        assertThat(client.pull(history.address, history.code).version).isEqualTo(4)
        assertThat(reasonOf { client.pull(history.address, wrong(history.code)) }).isEqualTo(R.string.sync_error_wrong_code)
        assertThat(reasonOf { client.copy(history.address, history.code) }).isEqualTo(R.string.sync_error_unreachable)
        assertThat(announced.last()).isEqualTo("on ${history.port} false")
    }

    @Test
    fun `rubbish is answered, and doesn't stop the sharing`() = runBlocking<Unit> {
        val session = share()
        for (path in listOf(DeviceCopy.HELLO, DeviceCopy.TAKE)) for (body in listOf("", "zz", "0", "04ff", "f".repeat(5_000))) {
            val request = Request.Builder().url("http://${session.address}$path").post(body.toRequestBody()).build()
            if (server.state.value is SyncServer.State.Sharing) runCatching { http.newCall(request).execute().use { assertThat(it.code).isAtLeast(400) } }
            // Five of the first kind are as good as five wrong codes.
            if (body == "04ff") client.copy(session.address, session.code)
        }
        assertThat(client.copy(session.address, session.code)).isEqualTo(backup)
    }

    @Test
    fun `an address that is none is nobody there`() {
        for (it in listOf("", "hello", "1.2.3", ":80", "127.0.0.1:1", "http://")) {
            assertThat(reasonOf { client.copy(it, "12345678") }).isEqualTo(R.string.sync_error_unreachable)
        }
    }

    @Test
    fun `what is sealed opens with its own key only`() {
        val key = ByteArray(16) { it.toByte() }
        val text = "Ελλάδα ".repeat(10_000)
        val sealed = DeviceCopy.seal(key, text)
        assertThat(sealed.size).isLessThan(2_000)
        assertThat(DeviceCopy.open(key, sealed)).isEqualTo(text)
        assertThrows(AEADBadTagException::class.java) { DeviceCopy.open(ByteArray(16), sealed) }
        assertThrows(AEADBadTagException::class.java) { DeviceCopy.open(key, sealed.also { it[100] = (it[100] + 1).toByte() }) }
    }

    /** Passes everything on, and keeps it. */
    private class Wire(private val host: String, private val to: Int) : Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = socket.localPort
        private val bytes = java.io.ByteArrayOutputStream()

        init {
            thread(isDaemon = true) {
                while (true) {
                    val near = try { socket.accept() } catch (_: Exception) { break }
                    val far = Socket(host, to)
                    pass(near, far)
                    pass(far, near)
                }
            }
        }

        private fun pass(from: Socket, to: Socket) = thread(isDaemon = true) {
            val buffer = ByteArray(8192)
            runCatching {
                while (true) {
                    val n = from.getInputStream().read(buffer)
                    if (n < 0) break
                    synchronized(bytes) { bytes.write(buffer, 0, n) }
                    to.getOutputStream().write(buffer, 0, n)
                }
            }
            runCatching { to.shutdownOutput() }
        }

        fun heard(): String = synchronized(bytes) { bytes.toByteArray().toString(Charsets.ISO_8859_1) }
        override fun close() = socket.close()
    }
}
