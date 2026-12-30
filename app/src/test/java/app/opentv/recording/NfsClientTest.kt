/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.testing.FakeNfs
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class NfsClientTest {
    private val nas = FakeNfs(listOf("/volume1/video", "/mnt/tank/Filme & Serien"))
    private val config = NfsConfig(nas.host, "/volume1/video", "OpenTV", "")

    @After
    fun tearDown() {
        NfsClient.releaseReadCache()
        nas.close()
    }

    private fun save(name: String, data: ByteArray, how: Opening = Opening.AFRESH, config: NfsConfig = this.config) =
        NfsClient.openForWrite(config, config.locator(name), how).use { file ->
            // In uneven pieces, as they come from a provider.
            var at = 0
            while (at < data.size) {
                val some = minOf(data.size - at, 1 + (at * 7) % 70_001)
                file.output.write(data, at, some)
                at += some
            }
        }

    private fun read(name: String, config: NfsConfig = this.config): ByteArray =
        NfsClient.openForRead(config, config.locator(name)).use { file ->
            val into = ByteArray(file.length.toInt())
            var at = 0
            while (at < into.size) at += file.readAt(into, at.toLong(), at, into.size - at).also { check(it > 0) }
            into
        }

    private fun said(action: () -> Unit): String =
        assertThrows(NfsException::class.java) { action() }.say(ApplicationProvider.getApplicationContext())

    @Test
    fun `a big file is written and read back`() {
        val data = Random(1).nextBytes(9_000_001)
        save("Tatort Weimar 100% #1?.ts", data)

        assertArrayEquals(data, nas.file("OpenTV/Tatort Weimar 100% #1?.ts"))
        assertArrayEquals(data, read("Tatort Weimar 100% #1?.ts"))
        assertTrue("nothing may be left in the server's memory only", nas.also { it.restart() }.file("OpenTV/Tatort Weimar 100% #1?.ts")!!.size == data.size)
    }

    @Test
    fun `names in any script, and folders within folders`() {
        val data = Random(2).nextBytes(1234)
        for (name in listOf("Новости/Вечер.ts", "ニュース 7.ts", "a/b/c/d.ts")) {
            save(name, data)
            assertArrayEquals(name, data, nas.file("OpenTV/$name"))
            assertArrayEquals(name, data, read(name))
        }
    }

    @Test
    fun `another shared folder with odd letters in its name`() {
        val other = config.copy(export = "/mnt/tank/Filme & Serien", folder = "/Aufnahmen/TV/")
        save("x.ts", byteArrayOf(1, 2, 3), config = other)

        assertArrayEquals(byteArrayOf(1, 2, 3), nas.file("Aufnahmen/TV/x.ts", other.export))
        assertArrayEquals(byteArrayOf(1, 2, 3), read("x.ts", other))
        assertEquals("nfs://${nas.host}/%2Fmnt%2Ftank%2FFilme%20%26%20Serien/Aufnahmen/TV/x.ts", other.locator("x.ts"))
    }

    @Test
    fun `a recording is found again after the folder in the settings was changed`() {
        save("x.ts", byteArrayOf(4, 5))
        val locator = config.locator("x.ts")

        val now = config.copy(host = "nas.invalid", export = "/other", folder = "Else")
        assertEquals(2L, NfsClient.openForRead(now, locator).length)
        NfsClient.delete(now, locator)
        assertEquals(null, nas.file("OpenTV/x.ts"))
    }

    @Test
    fun `carrying on at the end of a file, and starting it afresh`() {
        val data = Random(3).nextBytes(700_000)
        save("x.ts", data.copyOf(300_000))
        NfsClient.openForWrite(config, config.locator("x.ts"), Opening.AT_END).use {
            assertEquals(300_000L, it.existingBytes)
            it.output.write(data, 300_000, 400_000)
        }
        assertArrayEquals(data, nas.file("OpenTV/x.ts"))

        save("x.ts", byteArrayOf(9))
        assertArrayEquals(byteArrayOf(9), nas.file("OpenTV/x.ts"))

        assertThrows(AlreadyThere::class.java) { save("x.ts", byteArrayOf(8), Opening.NEW) }
        assertArrayEquals(byteArrayOf(9), nas.file("OpenTV/x.ts"))
        save("y.ts", byteArrayOf(8), Opening.NEW)
        assertArrayEquals(byteArrayOf(8), nas.file("OpenTV/y.ts"))
    }

    @Test
    fun `what a server forgets when it starts again is written again`() {
        val data = Random(4).nextBytes(6_000_000)
        NfsClient.openForWrite(config, config.locator("x.ts"), Opening.AFRESH).use { file ->
            file.output.write(data, 0, 5_000_000)
            nas.restart()
            assertTrue("the test needs something to be forgotten", nas.file("OpenTV/x.ts")!!.size < 4_900_000)
            file.output.write(data, 5_000_000, 1_000_000)
        }
        assertArrayEquals(data, nas.file("OpenTV/x.ts"))
    }

    @Test
    fun `a connection that breaks off, and a server that wants to be asked again later`() {
        val data = Random(5).nextBytes(2_000_000)
        NfsClient.openForWrite(config, config.locator("x.ts"), Opening.AFRESH).use { file ->
            for (i in 0 until 10) {
                if (i == 3) nas.hangUp()
                // The call is carried out, but its answer never comes.
                if (i == 5) nas.hangUpAt = nas.calls.size + 1
                if (i == 7) nas.later = 1
                file.output.write(data, i * 200_000, 200_000)
            }
        }
        assertArrayEquals(data, nas.file("OpenTV/x.ts"))

        val file = NfsClient.openForRead(config, config.locator("x.ts"))
        val some = ByteArray(1000)
        assertEquals(1000, file.readAt(some, 0, 0, 1000))
        nas.hangUp()
        assertEquals(1000, file.readAt(some, 1_500_000, 0, 1000))
        assertArrayEquals(data.copyOfRange(1_500_000, 1_501_000), some)
    }

    @Test
    fun `a server that takes less at a time than it was given`() {
        nas.largestWrite = 5_000
        val data = Random(6).nextBytes(400_000)
        save("x.ts", data)
        assertArrayEquals(data, nas.file("OpenTV/x.ts"))
    }

    @Test
    fun `a file is read while it grows`() {
        val data = Random(7).nextBytes(500_000)
        NfsClient.openForWrite(config, config.locator("x.ts"), Opening.AFRESH).use { writer ->
            writer.output.write(data, 0, 200_000)
            writer.output.flush()
            val reader = NfsClient.openForRead(config, config.locator("x.ts"))
            assertEquals(200_000L, reader.length)
            assertEquals(-1, reader.readAt(ByteArray(10), 200_000, 0, 10))

            writer.output.write(data, 200_000, 300_000)
            writer.output.flush()
            val some = ByteArray(10)
            assertEquals(10, reader.readAt(some, 200_000, 0, 10))
            assertArrayEquals(data.copyOfRange(200_000, 200_010), some)
        }
        assertArrayEquals(data, read("x.ts"))
    }

    @Test
    fun `names are listed, however many there are`() {
        val names = (1..1500).map { "a rather long name for a recording number $it.ts" }
        for (name in names) nas.put("OpenTV/$name", ByteArray(0))

        assertEquals(names.toSet(), NfsClient.list(config, "OpenTV").toSet())
        assertEquals(emptyList<String>(), NfsClient.list(config, "OpenTV/not there"))
    }

    @Test
    fun `the folders a NAS shares, and how much room it has`() {
        assertEquals(listOf("/volume1/video", "/mnt/tank/Filme & Serien"), NfsClient.exports(nas.host))
        assertEquals(2_500_000_000_000L, NfsClient.freeSpace(config))
    }

    @Test
    fun `it comes as the user that is filled in`() {
        for ((typed, sent) in mapOf("" to "1000:1000", "1026" to "1026:1026", " 1026 : 100 " to "1026:100", "0:0" to "0:0")) {
            NfsClient.test(config.copy(ids = typed))
            assertEquals("\"$typed\"", "REMOVE $sent", nas.calls.last())
        }
    }

    @Test
    fun `the test leaves nothing behind but the folder`() {
        NfsClient.test(config.copy(folder = "TV/OpenTV"))
        assertEquals(listOf("TV"), nas.names())
        assertEquals(emptyList<String>(), nas.names("TV/OpenTV"))
    }

    @Test
    fun `what is wrong is said in words that help`() {
        assertEquals("The NAS shares no folder called /volume1/vidoe.", said { NfsClient.test(config.copy(export = "/volume1/vidoe")) })

        nas.readOnly = true
        assertTrue(said { NfsClient.test(config) }, "allowed to write" in said { NfsClient.test(config) })
        nas.readOnly = false

        nas.full = true
        assertEquals("The NAS is full.", said { NfsClient.test(config) })
        nas.full = false

        nas.refuses = true
        assertTrue("turned this device away" in said { NfsClient.test(config) })
        nas.refuses = false

        nas.hasVersion3 = false
        assertTrue("version 3" in said { NfsClient.test(config) })
        assertTrue("version 3" in said { NfsClient.exports(nas.host) })
        nas.hasVersion3 = true

        val nobody = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        assertTrue("answer" in said { NfsClient.test(config.copy(host = "127.0.0.1:$nobody")) })
        assertTrue("answer" in said { NfsClient.exports("127.0.0.1:$nobody") })
    }

    @Test
    fun `a NAS that fills up while it is written to`() {
        val message = said {
            NfsClient.openForWrite(config, config.locator("x.ts"), Opening.AFRESH).use { file ->
                file.output.write(ByteArray(500_000))
                nas.full = true
                file.output.write(ByteArray(500_000))
            }
        }
        assertEquals("The NAS is full.", message)
    }

    @Test
    fun `whole addresses are taken apart`() {
        fun tidied(typed: String) = NfsConfig(typed, "/old", "OpenTV", "").tidied().let { it.host to it.export }

        assertEquals("192.168.1.10" to "/volume1/video", tidied("192.168.1.10:/volume1/video"))
        assertEquals("nas" to "/volume1/video", tidied(" nfs://nas/volume1/video "))
        assertEquals("nas:2049" to "/v", tidied("nfs://nas:2049/v"))
        assertEquals("192.168.1.10" to "/old", tidied("192.168.1.10"))
        assertEquals("nas.local:2049" to "/old", tidied("nas.local:2049"))
        assertFalse(NfsConfig("nas", "", "OpenTV", "").isConfigured)
    }
}
