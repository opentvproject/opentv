/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.HdHomeRunApi
import app.opentv.data.remote.HdHomeRunApi.HdHomeRunException
import app.opentv.data.remote.HdHomeRunApi.Packets
import app.opentv.data.remote.LanBroadcast
import app.opentv.data.remote.Nearby
import app.opentv.server.JellyfinTestServers.Companion.json
import app.opentv.server.JellyfinTestServers.Companion.page
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.nio.ByteBuffer
import kotlin.random.Random
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test

/** HDHomeRun tuners: finding them on the network, and what they say about themselves. */
class HdHomeRunApiTest {

    private val running = ArrayList<FakeHttpServer>()
    private var onNetwork = emptyList<LanBroadcast.Answer>()
    private val api = HdHomeRunApi(OkHttpClient(), ask = { onNetwork.asFlow() }, guide = "https://guide.example")

    @After
    fun tearDown() = running.forEach { it.close() }

    private fun tuner(id: String = "10A1B2C3", name: String = "HDHomeRun FLEX", more: String = "", lineup: String = "[]") =
        FakeHttpServer { request ->
            when (request.path) {
                "/discover.json" -> json("""{"FriendlyName":"$name","ModelNumber":"HDFX-4UK","DeviceID":"$id","TunerCount":4$more}""")
                "/lineup.json" -> json(lineup)
                else -> page(404, "<html>404</html>")
            }
        }.also(running::add)

    private fun bytes(value: Int) = ByteBuffer.allocate(4).putInt(value).array()

    /** What a device sends back. */
    private fun answer(id: Int = 0x10A1B2C3, url: String? = null, type: Int = 1, kind: Int = 3) = Packets.pack(
        kind,
        buildList {
            add(0x01 to bytes(type))
            add(0x02 to bytes(id))
            add(0x10 to byteArrayOf(4))
            url?.let { add(0x2A to it.toByteArray()) }
        },
    )

    private fun saved(url: String, serverId: String = "10A1B2C3") =
        Source(id = 7, name = "Loft", kind = SourceKind.HDHOMERUN, url = url, serverId = serverId)

    private inline fun <reified T : Throwable> failure(noinline block: suspend () -> Unit): T =
        assertThrows(T::class.java) { runBlocking { block() } }

    // ---- What goes over the network ----

    @Test
    fun `the question is the one every tuner understands`() {
        assertThat(Packets.question().joinToString("") { "%02x".format(it) }).isEqualTo("0002000c0104000000010204ffffffff4e507f35")
    }

    @Test
    fun `an answer says which tuner it is and where`() {
        assertThat(Packets.read(answer(url = "http://192.168.1.20:80"))).isEqualTo("10A1B2C3" to "http://192.168.1.20:80")
        // Older ones leave the address out.
        assertThat(Packets.read(answer())).isEqualTo("10A1B2C3" to null)
        assertThat(Packets.read(answer(url = "http://192.168.1.20\u0000"))).isEqualTo("10A1B2C3" to "http://192.168.1.20")
        // The length of a long value takes two bytes.
        val long = "http://tuner.example/" + "a".repeat(300)
        assertThat(Packets.read(answer(url = long))).isEqualTo("10A1B2C3" to long)
    }

    @Test
    fun `anything else is ignored`() {
        assertThat(Packets.read(answer(type = 5))).isNull()
        assertThat(Packets.read(answer(kind = 2))).isNull()
        assertThat(Packets.read(Packets.question())).isNull()
        val whole = answer(url = "http://192.168.1.20")
        for (length in whole.indices) assertWithMessage("$length bytes").that(Packets.read(whole.copyOf(length))).isNull()
        for (index in whole.indices) {
            val spoilt = whole.copyOf().also { it[index] = (it[index] + 1).toByte() }
            assertWithMessage("byte $index changed").that(Packets.read(spoilt)).isNull()
        }
        val random = Random(1)
        repeat(2_000) { Packets.read(random.nextBytes(random.nextInt(0, 80))) }
        // Sound packets with nonsense in them get past the checksum.
        repeat(2_000) { Packets.read(Packets.pack(3, listOf(random.nextInt(0, 64) to random.nextBytes(random.nextInt(0, 9))))) }
    }

    // ---- Finding one ----

    @Test
    fun `tuners on the network are listed by the name they were given`() = runBlocking<Unit> {
        val loft = tuner(name = "Loft tuner")
        onNetwork = listOf(
            LanBroadcast.Answer("127.0.0.1", answer(url = loft.url)),
            LanBroadcast.Answer("127.0.0.1", answer(url = loft.url)),
            LanBroadcast.Answer("127.0.0.1", "hello".toByteArray()),
            // This one can be heard, but isn't reached at the moment.
            LanBroadcast.Answer("127.0.0.1", answer(id = 0x10FFFFFF, url = "http://127.0.0.1:9")),
        )
        assertThat(api.nearby().toList()).containsExactly(
            Nearby(id = "10A1B2C3", name = "Loft tuner", address = loft.url),
            Nearby(id = "10FFFFFF", name = "HDHomeRun", address = "http://127.0.0.1:9"),
        ).inOrder()
    }

    @Test
    fun `an address can be typed any way it is usually written`() = runBlocking<Unit> {
        val loft = tuner(name = "Loft tuner")
        for (typed in listOf("127.0.0.1:${loft.port}", " ${loft.url}/ ", "${loft.url}/lineup.html?x=1")) {
            val found = api.find(typed)
            assertThat(found.url).isEqualTo(loft.url)
            assertThat(found.id).isEqualTo("10A1B2C3")
            assertThat(found.name).isEqualTo("Loft tuner")
            assertThat(found.tuners).isEqualTo(4)
        }
    }

    @Test
    fun `what is wrong with an address is said in words`() {
        assertThat(failure<HdHomeRunException> { api.find("the loft") }).hasMessageThat().contains("isn't an address")
        assertThat(failure<HdHomeRunException> { api.find("") }).hasMessageThat().contains("isn't an address")
        assertThat(failure<HdHomeRunException> { api.find("127.0.0.1:9") }).hasMessageThat().contains("No HDHomeRun tuner answered at 127.0.0.1")
        for (other in listOf(page(200, "<html>My router</html>"), page(404, ""), json("""{"name":"printer"}"""), json("[1]"))) {
            val device = FakeHttpServer { other }.also(running::add)
            assertThat(failure<HdHomeRunException> { api.find(device.url) }).hasMessageThat().contains("isn't an HDHomeRun tuner")
        }
    }

    @Test
    fun `a tuner is known by its id, wherever it is now`() = runBlocking<Unit> {
        val other = tuner(id = "10000001", name = "Shed")
        val loft = tuner()
        onNetwork = listOf(
            LanBroadcast.Answer("127.0.0.1", answer(id = 0x10000001, url = other.url)),
            LanBroadcast.Answer("127.0.0.1", answer(url = loft.url)),
        )
        assertThat(api.findAgain(saved("http://192.168.1.99", serverId = "10a1b2c3"))!!.url).isEqualTo(loft.url)
        assertThat(api.findAgain(saved("http://192.168.1.99", serverId = "10ABCDEF"))).isNull()
        assertThat(api.findAgain(saved("http://192.168.1.99", serverId = ""))).isNull()
    }

    // ---- What it has ----

    @Test
    fun `the channels come with their numbers, without the ones it won't pass on`() = runBlocking<Unit> {
        val loft = tuner(
            lineup = """[
                {"GuideNumber":"101","GuideName":"BBC ONE HD","HD":1,"Tags":"favorite","URL":"http://192.168.1.20:5004/auto/v101"},
                {"GuideNumber":"5.1","GuideName":"WNYW-HD","URL":"http://192.168.1.20:5004/auto/v5.1"},
                {"GuideNumber":"700","GuideName":"Films","Tags":"favorite, drm","URL":"http://192.168.1.20:5004/auto/v700"},
                {"GuideNumber":"701","GuideName":"More films","DRM":1,"URL":"http://192.168.1.20:5004/auto/v701"},
                {"GuideNumber":"8","URL":"http://192.168.1.20:5004/auto/v8"},
                {"GuideName":"Nothing to go by"},
                "nonsense"]""",
        )
        val channels = api.channels(saved(loft.url))
        assertThat(channels.map { it.name }).containsExactly("BBC ONE HD", "WNYW-HD", "8").inOrder()
        assertThat(channels.map { it.streamId }).containsExactly("101", "5.1", "8").inOrder()
        assertThat(channels.map { "${it.channelNumber}" }).containsExactly("101", "5.1", "8").inOrder()
        assertThat(channels.map { it.streamUrl }.first()).isEqualTo("http://192.168.1.20:5004/auto/v101")
        assertThat(channels.map { it.sortIndex }).isInStrictOrder()
        assertThat(channels.map { it.sourceId }.distinct()).containsExactly(7L)
    }

    @Test
    fun `the guide's address has today's key in it`() = runBlocking<Unit> {
        val loft = tuner(more = ""","DeviceAuth":"a+b/c=="""")
        assertThat(api.guideAddress(saved(loft.url))).isEqualTo("https://guide.example/api/xmltv?DeviceAuth=a%2Bb%2Fc%3D%3D")
        assertThat(failure<HdHomeRunException> { api.guideAddress(saved(tuner().url)) }).hasMessageThat().contains("too old for the guide")
    }
}
