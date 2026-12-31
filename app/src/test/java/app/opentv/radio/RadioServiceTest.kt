/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.MediaFormat
import android.os.Looper
import androidx.media3.session.MediaController
import androidx.test.core.app.ApplicationProvider
import app.opentv.MainActivity
import app.opentv.core.ServiceLocator
import app.opentv.core.SleepTimer
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.player.StreamsInUse
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList

/**
 * The radio with its real player, service and notification, listening to a station on this machine.
 * Robolectric's decoder and speaker only pretend; everything up to them is the real thing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class RadioServiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val radio get() = graph.radio
    private val server = FakeStation()
    private val services = mutableListOf<ServiceController<RadioService>>()

    @Before
    fun setUp() = runBlocking<Unit> {
        val mp3 = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_MPEG, 48_000, 2)
        ShadowMediaCodecList.addCodec(
            MediaCodecInfoBuilder.newBuilder().setName("test.mp3.decoder").setCapabilities(
                MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(mp3).build(),
            ).build(),
        )
        graph.database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = server.url))
        graph.database.categories().upsertAll(listOf(Category("r", 1, "Radio", StreamKind.LIVE)))
        graph.database.channels().upsertAll(listOf(station(1, "Harbour FM"), station(2, "Jazz Quay")))
    }

    @After
    fun tearDown() {
        radio.stop()
        // One left behind by a test that failed would take the next ones with it: there can't be two of its session.
        services.toList().forEach { it.end() }
        server.close()
        SleepTimer.clear()
        runBlocking { withContext(Dispatchers.IO) { graph.database.clearAllTables() } }
    }

    private fun waitUntil(what: String, met: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (!met()) {
            assertWithMessage("$what, at ${radio.state.value}, ${server.open.get()} open").that(System.nanoTime()).isLessThan(deadline)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(5))
            Thread.sleep(2)
        }
    }

    private val stations get() = listOf(
        RadioStation(listOf(station(1, "Harbour FM"))), RadioStation(listOf(station(2, "Jazz Quay"))),
    )

    /** Puts a station on and starts the service it asked Android for. */
    private fun listen(): ServiceController<RadioService> {
        radio.play(stations[0], stations)
        val asked = shadowOf(context as Application).nextStartedService
        assertThat(asked.component?.className).isEqualTo(RadioService::class.java.name)
        waitUntilItPlays()
        waitUntil("the song") { radio.state.value?.song != null }
        return Robolectric.buildService(RadioService::class.java, asked).also { services += it }.create().startCommand(0, 1)
    }

    private fun ServiceController<RadioService>.end() {
        if (services.remove(this)) destroy()
    }

    /** On a busy machine it may have to wait for more of the station now and then. */
    private fun waitUntilItPlays() = waitUntil("playing") { radio.state.value?.phase == RadioPhase.PLAYING }

    private fun ServiceController<RadioService>.notification(): Notification? = shadowOf(get()).lastForegroundNotification

    private fun controllerOf(service: RadioService): MediaController {
        val coming = MediaController.Builder(context, service.sessions.single().token).buildAsync()
        waitUntil("the controls") { coming.isDone }
        return coming.get()
    }

    @Test
    fun `the notification shows the station, its song and the buttons`() {
        val service = listen()
        waitUntil("the notification") { service.notification()?.actions?.size == 4 }
        val notification = service.notification()!!
        assertThat(notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()).isEqualTo("The Example Band - A Song")
        assertThat(notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).isEqualTo("Harbour FM")
        assertThat(notification.actions.map { it.title.toString() }.last()).isEqualTo("Switch off")
        assertThat(shadowOf(notification.contentIntent).savedIntent.action).isEqualTo(MainActivity.ACTION_OPEN_RADIO)
        service.end()
    }

    @Test
    fun `the system's controls work the radio, and never learn the stream's address`() {
        val service = listen()
        val controls = controllerOf(service.get())
        waitUntil("playing there too") { controls.isPlaying }
        assertThat(controls.mediaMetadata.station.toString()).isEqualTo("Harbour FM")
        assertThat(controls.currentMediaItem?.localConfiguration).isNull()
        assertThat(controls.currentMediaItem?.requestMetadata?.mediaUri).isNull()

        controls.pause()
        waitUntil("the pause") { radio.state.value?.phase == RadioPhase.PAUSED && !controls.playWhenReady }
        controls.play()
        waitUntil("playing again") { radio.state.value?.phase == RadioPhase.PLAYING }
        assertThat(server.paths).containsExactly("/1")

        controls.seekToNext()
        waitUntil("the next station") { controls.mediaMetadata.station.toString() == "Jazz Quay" }
        controls.seekToPreviousMediaItem()
        waitUntil("the one before") { controls.mediaMetadata.station.toString() == "Harbour FM" }

        controls.stop()
        waitUntil("off") { radio.state.value == null && shadowOf(service.get()).isStoppedBySelf }
        controls.release()
        service.end()
    }

    @Test
    fun `switched off from the notification`() {
        val service = listen()
        val controls = controllerOf(service.get())
        val stop = controls.mediaButtonPreferences.single().sessionCommand!!
        controls.sendCustomCommand(stop, android.os.Bundle.EMPTY)
        waitUntil("off") { radio.state.value == null && shadowOf(service.get()).isStoppedBySelf }
        waitUntil("the connection back") { server.open.get() == 0 }
        controls.release()
        service.end()
        assertThat(shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications).isEmpty()
    }

    @Test
    fun `swiped away while it plays it goes on, and paused it ends`() {
        val service = listen()
        service.get().onTaskRemoved(null)
        waitUntil("a moment") { true }
        waitUntilItPlays()
        radio.pause()
        service.get().onTaskRemoved(null)
        waitUntil("off") { radio.state.value == null && shadowOf(service.get()).isStoppedBySelf }
        service.end()
    }

    @Test
    fun `a phone's screen going dark doesn't end it`() {
        val service = listen()
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        waitUntil("a moment") { true }
        waitUntilItPlays()
        service.end()
    }

    @Test
    fun `a television's standby ends it`() {
        shadowOf(context.packageManager).setSystemFeature("android.software.leanback", true)
        val service = listen()
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        waitUntil("off") { radio.state.value == null && shadowOf(service.get()).isStoppedBySelf }
        service.end()
    }

    @Test
    fun `it plays, says what is on, and never has two streams open`() {
        radio.play(stations[0], stations)
        waitUntil("the song") { radio.state.value?.song == "The Example Band - A Song" }
        waitUntil("playing") { radio.state.value?.phase == RadioPhase.PLAYING }

        radio.next()
        waitUntil("the next station") { radio.state.value?.phase == RadioPhase.PLAYING && server.paths.size == 2 }
        assertThat(server.paths).containsExactly("/1", "/2").inOrder()
        assertThat(server.mostOpen.get()).isEqualTo(1)

        radio.stop()
        waitUntil("the connection back") { server.open.get() == 0 }
    }

    /**
     * A Jellyfin server that gives [answer] when it is asked to open station [id]. Another one in each
     * test: a channel left a moment ago is still open on the server, and is gone back to without asking.
     */
    private fun home(id: Long, answer: FakeHttpServer.Response, test: (FakeHttpServer, RadioStation) -> Unit) {
        FakeHttpServer { request ->
            if (request.path == "/Items/$id/PlaybackInfo") answer else FakeHttpServer.Response(204)
        }.use { home ->
            val quay = station(id, "Quay FM").copy(sourceId = 3, streamUrl = "${home.url}/LiveTv/Channels/$id")
            runBlocking {
                graph.database.sources().insert(
                    Source(id = 3, name = "Home", kind = SourceKind.JELLYFIN, url = home.url, authToken = "secret", serverUserId = "user"),
                )
                graph.database.channels().upsertAll(listOf(quay))
            }
            test(home, RadioStation(listOf(quay)))
        }
    }

    @Test
    fun `a station on a server of one's own is opened there, and given back`() {
        val opened = """{"MediaSources":[{"Id":"src","Container":"mp3","SupportsDirectStream":true,"LiveStreamId":"tuner_1",
            "DirectStreamUrl":"${server.url}/3"}],"PlaySessionId":"play-1"}"""
        home(3, FakeHttpServer.Response(200, opened)) { _, quay ->
            radio.play(quay)
            waitUntil("playing") { radio.state.value?.phase == RadioPhase.PLAYING }
            assertThat(server.paths).containsExactly("/3")
            assertThat(StreamsInUse.urls.value).containsExactly("${server.url}/3")
            radio.stop()
            assertThat(StreamsInUse.urls.value).isEmpty()
        }
    }

    @Test
    fun `a server that won't open a station says why`() {
        home(4, FakeHttpServer.Response(500)) { home, quay ->
            radio.play(quay)
            waitUntil("the reason") { radio.state.value?.phase == RadioPhase.FAILED }
            assertThat(radio.state.value?.message).isEqualTo("Home couldn't open Quay FM. Its tuners may all be in use.")
            assertThat(home.requests).hasSize(1)
        }
    }

    private fun station(id: Long, name: String) = Channel(
        id = id, sourceId = 1, streamId = "$id", name = name, categoryId = "r", logoUrl = null, epgChannelId = null,
        number = null, streamUrl = "${server.url}/$id", radio = true,
    )
}
