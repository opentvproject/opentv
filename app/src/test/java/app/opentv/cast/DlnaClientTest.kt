/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class DlnaClientTest {
    private val tv = FakeDlnaTv()

    /** For how long a television may say that it has stopped before it has failed to start. */
    private var startMillis = 500L
    private val client by lazy { DlnaClient(tv.device, OkHttpClient(), pollMillis = 30, lostMillis = 400, startMillis = startMillis, silentMillis = 300) }

    private val channel = CastMedia("http://127.0.0.1:1/0123456789abcdef/live.ts", "video/mpeg", "News & more", live = true)
    private val film = CastMedia("http://127.0.0.1:1/0123456789abcdef/film.mkv", "video/x-mkv", "A film", live = false)

    @After
    fun tearDown() {
        runBlocking { client.close(stopPlayer = false) }
        tv.close()
    }

    private fun until(what: String, seconds: Int = 8, holds: (CastStatus) -> Boolean): CastStatus = runBlocking {
        withTimeoutOrNull(seconds * 1_000L) { while (!holds(client.status.value)) delay(10) }
        client.status.value.also { assertWithMessage("Never: $what ($it, ${tv.orders.map { o -> o.first }.distinct()})").that(holds(it)).isTrue() }
    }

    private fun start(media: CastMedia): Boolean = runBlocking {
        client.connect()
        client.load(media)
    }

    /** It plays, and has been seen to. */
    private fun playing(media: CastMedia) {
        assertThat(start(media)).isTrue()
        until("playing") { it.playerState == CastPlayerState.PLAYING }
        looks(4)
    }

    /** Waits until the television has been asked how things stand so many times more. */
    private fun looks(times: Int) {
        val before = tv.orders.count { it.first == "GetPositionInfo" }
        until("asked") { tv.orders.count { it.first == "GetPositionInfo" } >= before + times }
    }

    @Test
    fun `a television is told what to play, and to play it`() {
        playing(channel)
        assertThat(client.answered).isTrue()
        assertThat(tv.names()).containsExactly("SetAVTransportURI", "Play").inOrder()
        val given = tv.last("SetAVTransportURI")
        assertThat(given["InstanceID"]).isEqualTo("0")
        assertThat(given["CurrentURI"]).isEqualTo(channel.url)
        assertThat(XmlNode.parse(given["CurrentURIMetaData"]!!)!!.child("item")!!.textOf("title")).isEqualTo("News & more")
        assertThat(tv.last("Play")["Speed"]).isEqualTo("1")
        // As the rules have it: the service with the order after it, in quotation marks.
        val headers = tv.server.requests.last { "SetAVTransportURI" in it.body }.headers
        assertThat(headers["soapaction"]).isEqualTo("\"${FakeDlnaTv.TRANSPORT}#SetAVTransportURI\"")
        assertThat(headers["content-type"]).isEqualTo("text/xml; charset=\"utf-8\"")
    }

    @Test
    fun `what is on is stopped first`() {
        tv.become("PLAYING")
        playing(channel)
        assertThat(tv.names()).containsExactly("Stop", "SetAVTransportURI", "Play").inOrder()
    }

    @Test
    fun `one that is put off by the description gets the address alone`() {
        tv.refusals["SetAVTransportURI"] = mutableListOf(402)
        playing(channel)
        assertThat(tv.names()).containsExactly("SetAVTransportURI", "SetAVTransportURI", "Play").inOrder()
        assertThat(tv.last("SetAVTransportURI")["CurrentURIMetaData"]).isEmpty()
        assertThat(tv.last("SetAVTransportURI")["CurrentURI"]).isEqualTo(channel.url)
    }

    @Test
    fun `one that is still getting ready is told again`() {
        tv.refusals["Play"] = mutableListOf(701)
        playing(channel)
        assertThat(tv.names()).containsExactly("SetAVTransportURI", "Play", "Play").inOrder()
    }

    @Test
    fun `one that won't have it says so`() {
        tv.refusals["SetAVTransportURI"] = mutableListOf(714, 714)
        assertThat(start(film)).isFalse()
        assertThat(client.status.value.loadFailed).isTrue()
        assertThat(client.status.value.ended).isNull()
        assertThat(tv.names()).doesNotContain("Play")
    }

    @Test
    fun `one that refuses to play it isn't asked for ever`() {
        tv.refusals["Play"] = mutableListOf(714)
        assertThat(start(film)).isFalse()
        assertThat(tv.names().count { it == "Play" }).isEqualTo(1)
    }

    @Test
    fun `nobody there`() {
        tv.close()
        assertThrows(IOException::class.java) { runBlocking { client.connect() } }
        assertThat(client.answered).isFalse()
    }

    @Test
    fun `a film goes on where it was left`() {
        tv.length = 5_400.0
        assertThat(start(film.copy(startSeconds = 600.0))).isTrue()
        // It never looks as if it had begun again.
        assertThat(client.status.value.positionSeconds).isEqualTo(600.0)
        until("there") { it.playerState == CastPlayerState.PLAYING && it.durationSeconds == 5_400.0 }
        looks(3)
        assertThat(tv.last("Seek")).containsExactly("InstanceID", "0", "Unit", "REL_TIME", "Target", "00:10:00")
        assertThat(tv.names().count { it == "Seek" }).isEqualTo(1)
        assertThat(client.status.value.positionSeconds).isAtLeast(600.0)
    }

    @Test
    fun `one that can't yet be moved on is asked again, but not for ever`() {
        tv.refusals["Seek"] = mutableListOf(701, 710)
        assertThat(start(film.copy(startSeconds = 600.0))).isTrue()
        until("moved on") { tv.names().count { it == "Seek" } == 3 }
        looks(3)
        assertThat(tv.names().count { it == "Seek" }).isEqualTo(3)

        tv.refusals["Seek"] = MutableList(20) { 710 }
        runBlocking { client.load(film.copy(startSeconds = 900.0)) }
        until("given up") { it.playerState == CastPlayerState.PLAYING && it.positionSeconds < 600.0 }
        assertThat(tv.names().count { it == "Seek" }).isLessThan(12)
    }

    @Test
    fun `where it is, and how long it lasts`() {
        tv.length = 100.0
        playing(film)
        tv.jumpTo(42.0)
        val status = until("there") { it.positionSeconds >= 42.0 }
        assertThat(status.durationSeconds).isEqualTo(100.0)
        tv.placeWords = "NOT_IMPLEMENTED"
        looks(3)
        assertThat(client.status.value.positionSeconds).isAtLeast(42.0)
    }

    @Test
    fun `where a film is on one that never says so is counted here`() {
        tv.placeWords = "00:00:00"
        playing(film.copy(startSeconds = 600.0, lengthSeconds = 5_400.0))
        assertThat(tv.last("Seek")["Target"]).isEqualTo("00:10:00")
        val status = until("counted") { it.positionSeconds > 600.5 }
        assertThat(status.positionSeconds).isLessThan(610.0)
        assertThat(status.durationSeconds).isEqualTo(5_400.0)

        runBlocking { client.pause() }
        until("paused") { it.playerState == CastPlayerState.PAUSED }
        val at = client.status.value.positionSeconds
        looks(6)
        assertThat(client.status.value.positionSeconds).isEqualTo(at)

        runBlocking { client.seek(5_390.0) }
        assertThat(client.status.value.positionSeconds).isEqualTo(5_390.0)
        runBlocking { client.play() }
        until("counted on") { it.positionSeconds > 5_390.2 }
        tv.become("STOPPED")
        assertThat(until("over") { it.idleReason != null }.idleReason).isEqualTo("FINISHED")
    }

    @Test
    fun `one that says so late is believed from then on`() {
        tv.length = 5_400.0
        tv.placeWords = "00:00:00"
        playing(film)
        until("counted") { it.positionSeconds > 0.2 }
        tv.jumpTo(1_200.0)
        tv.placeWords = null
        assertThat(until("told") { it.positionSeconds >= 1_200.0 }.positionSeconds).isLessThan(1_210.0)
        // Whatever it says then: somebody may have moved it with its own remote control.
        tv.jumpTo(300.0)
        assertThat(until("moved") { it.positionSeconds < 1_200.0 }.positionSeconds).isAtLeast(300.0)
    }

    @Test
    fun `one that still says where it was before it was moved isn't believed`() {
        tv.length = 5_400.0
        playing(film)
        tv.jumpTo(200.0)
        until("there") { it.positionSeconds >= 200.0 }
        tv.placeWords = "00:03:21"
        runBlocking { client.seek(600.0) }
        looks(5)
        assertThat(client.status.value.positionSeconds).isAtLeast(600.0)
        tv.placeWords = null
        looks(3)
        assertThat(client.status.value.positionSeconds).isAtLeast(600.0)
        assertThat(client.status.value.positionSeconds).isLessThan(610.0)
    }

    @Test
    fun `a film that is sent from the middle counts from there`() {
        playing(film.copy(fromSeconds = 1_800.0, lengthSeconds = 5_400.0, seekable = false))
        val status = client.status.value
        assertThat(status.positionSeconds).isAtLeast(1_800.0)
        assertThat(status.positionSeconds).isLessThan(1_830.0)
        assertThat(status.durationSeconds).isEqualTo(5_400.0)
        assertThat(tv.names()).doesNotContain("Seek")
    }

    @Test
    fun `it can be paused, played on and moved`() {
        playing(film)
        runBlocking { client.pause() }
        until("paused") { it.playerState == CastPlayerState.PAUSED }
        runBlocking { client.play() }
        until("playing") { it.playerState == CastPlayerState.PLAYING }
        runBlocking { client.seek(75.0) }
        assertThat(client.status.value.positionSeconds).isEqualTo(75.0)
        assertThat(tv.last("Seek")["Target"]).isEqualTo("00:01:15")
    }

    @Test
    fun `the volume is its own`() {
        playing(channel)
        until("heard") { it.volume == 0.19 }
        runBlocking { client.setVolume(0.255) }
        assertThat(tv.volume).isEqualTo(26)
        assertThat(client.status.value.volume).isEqualTo(0.26)
        tv.volume = 40
        until("turned up over there") { it.volume == 0.4 }
    }

    @Test
    fun `a word that is only said once isn't believed`() {
        playing(channel)
        tv.fib = "STOPPED" to 1
        looks(4)
        assertThat(client.status.value.playerState).isEqualTo(CastPlayerState.PLAYING)
        assertThat(client.status.value.idleReason).isNull()
        tv.fib = "SOMETHING_OF_ITS_OWN" to 3
        looks(5)
        assertThat(client.status.value.playerState).isEqualTo(CastPlayerState.PLAYING)
    }

    @Test
    fun `one that takes its time isn't taken for one that failed`() {
        startMillis = 60_000
        tv.fib = "STOPPED" to 6
        assertThat(start(channel)).isTrue()
        val status = until("playing") { it.playerState == CastPlayerState.PLAYING || it.loadFailed }
        assertThat(status.loadFailed).isFalse()
    }

    @Test
    fun `one that never begins has failed`() {
        tv.fib = "STOPPED" to 1_000
        assertThat(start(channel)).isTrue()
        until("failed") { it.loadFailed }
    }

    @Test
    fun `one that tried and gave up has failed at once`() {
        tv.fib = "TRANSITIONING" to 3
        assertThat(start(film)).isTrue()
        until("trying") { it.playerState == CastPlayerState.BUFFERING }
        tv.fib = null
        tv.become("STOPPED")
        until("failed", seconds = 1) { it.loadFailed }
    }

    @Test
    fun `one that says that something is wrong is believed`() {
        assertThat(start(film)).isTrue()
        tv.trouble = true
        tv.become("STOPPED")
        until("failed") { it.loadFailed }
    }

    @Test
    fun `a film that comes to its end is finished`() {
        tv.length = 100.0
        playing(film)
        tv.jumpTo(97.0)
        until("near the end") { it.positionSeconds >= 97.0 }
        tv.become("STOPPED")
        tv.jumpTo(0.0)
        val status = until("over") { it.idleReason != null }
        assertThat(status.idleReason).isEqualTo("FINISHED")
        assertThat(status.playerState).isEqualTo(CastPlayerState.IDLE)
        // Where it was last seen, and not where it says it is once it has forgotten.
        assertThat(status.positionSeconds).isAtLeast(97.0)
        assertThat(status.loadFailed).isFalse()
    }

    @Test
    fun `one that forgets where it was a while before it stops has come to the end all the same`() {
        tv.length = 100.0
        playing(film)
        tv.jumpTo(97.0)
        until("near the end") { it.positionSeconds >= 97.0 }
        tv.placeWords = "00:00:00"
        looks(5)
        assertThat(client.status.value.positionSeconds).isAtLeast(97.0)
        tv.become("STOPPED")
        assertThat(until("over") { it.idleReason != null }.idleReason).isEqualTo("FINISHED")
    }

    @Test
    fun `one that is stopped in the middle was stopped by somebody`() {
        tv.length = 5_400.0
        playing(film)
        tv.jumpTo(700.0)
        until("there") { it.positionSeconds >= 700.0 }
        tv.become("STOPPED")
        tv.jumpTo(0.0)
        val status = until("over") { it.idleReason != null }
        assertThat(status.idleReason).isEqualTo("CANCELLED")
        assertThat(status.positionSeconds).isAtLeast(700.0)
    }

    @Test
    fun `a channel has no end that it could have come to`() {
        playing(channel)
        tv.become("STOPPED")
        assertThat(until("over") { it.idleReason != null }.idleReason).isEqualTo("CANCELLED")
    }

    @Test
    fun `somebody else has it now`() {
        playing(channel)
        tv.uri = "http://127.0.0.1:9/another/film.mp4"
        assertThat(until("noticed") { it.ended != null }.ended).isEqualTo(CastStatus.EndReason.TAKEN_OVER)
        // It is theirs, and nothing is stopped on the way out.
        runBlocking { client.close(stopPlayer = true) }
        assertThat(tv.names()).doesNotContain("Stop")
    }

    @Test
    fun `a television that shortens or leaves out the address isn't taken for another`() {
        playing(channel)
        tv.uri = ""
        looks(4)
        tv.uri = "dlna-playsingle://uuid:1234"
        looks(4)
        assertThat(client.status.value.ended).isNull()
    }

    @Test
    fun `a television that is switched off is missed`() {
        playing(channel)
        tv.close()
        val status = until("missed") { it.ended != null }
        assertThat(status.ended).isEqualTo(CastStatus.EndReason.LOST)
        assertThat(status.connected).isFalse()
    }

    @Test
    fun `it is only stopped if that is wanted`() {
        playing(channel)
        runBlocking { client.close(stopPlayer = false) }
        assertThat(tv.names()).doesNotContain("Stop")
        assertThat(client.status.value.ended).isEqualTo(CastStatus.EndReason.CLOSED)
    }

    @Test
    fun `it is stopped when the cast is`() {
        playing(channel)
        runBlocking { client.close(stopPlayer = true) }
        assertThat(tv.names().last()).isEqualTo("Stop")
        val asked = tv.orders.size
        Thread.sleep(120)
        assertThat(tv.orders.size).isEqualTo(asked)
    }

    @Test
    fun `it is left alone even if whoever stopped it has no time to see it through`() {
        playing(channel)
        // Begins what it is given, and never goes on with it.
        val busy = object : CoroutineDispatcher() {
            private val begun = AtomicBoolean()
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (begun.compareAndSet(false, true)) block.run()
            }
        }
        CoroutineScope(busy).launch { client.close(stopPlayer = true) }
        until("over") { it.ended == CastStatus.EndReason.CLOSED }
        assertThat(tv.names().last()).isEqualTo("Stop")
        val asked = tv.orders.size
        Thread.sleep(300)
        assertThat(tv.orders.size).isEqualTo(asked)
    }
}
