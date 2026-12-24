/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.player.PlayerController
import app.opentv.player.SoundFocus
import app.opentv.player.SoundFocus.Change
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The rules the radio plays by, with the player, the speaker and the app played by the test. */
@OptIn(ExperimentalCoroutinesApi::class)
class RadioSessionTest {
    /** Everything the radio did to the outside, in order. */
    private val done = ArrayList<String>()

    private val harbour = station(1, "Harbour FM", guideId = "harbour.demo")
    private val jazz = station(2, "Jazz Quay")
    private val talk = station(3, "Talk Shoreline", sourceId = 8)
    private val all = listOf(harbour, jazz, talk)

    private val engine = object : RadioEngine {
        override var listener: RadioEngine.Listener? = null
        var loudness = 1f
        override fun open(stream: PlayerController.Request) { done += "open ${stream.title}" }
        override fun pause() { done += "pause" }
        override fun resume() { done += "resume" }
        override fun close() { done += "close" }
        override fun setVolume(volume: Float) { loudness = volume }
        override fun release() { done += "release" }
    }

    private val focus = object : SoundFocus {
        override var onChange: (Change) -> Unit = {}
        var refusals = 0
        var held = false
        override fun request(): Boolean {
            if (refusals > 0) { refusals--; return false }
            held = true
            return true
        }
        override fun release() { held = false }
    }

    private val sleep = MutableStateFlow<Long?>(null)
    private val recording = MutableStateFlow<List<Recording>>(emptyList())
    private var guide: (Long) -> Pair<Programme?, Programme?> = { null to null }
    private val needPin = HashSet<Long>()
    private var awake = false
    private val tuned = ArrayList<String>()

    /** The copies opened, by id. */
    private val opened = ArrayList<Long>()

    private lateinit var radio: RadioSession
    private val phase get() = radio.state.value?.phase

    private fun test(body: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) {
        val host = object : RadioHost {
            override fun stopVideo() { done += "stop video" }
            override suspend fun streamOf(copy: Channel, name: String) =
                PlayerController.Request(url = copy.streamUrl, title = name, userAgent = "Test").also { opened += copy.id }
            override fun needsPin(station: RadioStation) = station.id in needPin
            override fun tuned(station: RadioStation, before: RadioStation?) { tuned += "${before?.name} > ${station.name}" }
            override suspend fun nowNext(station: RadioStation) = guide(testScheduler.currentTime)
            override fun keepRunning() = Unit
            override fun stayAwake(on: Boolean) { awake = on }
            override val sleepAt = sleep
            override fun sleepOver() { sleep.value = null }
            override val recordings = recording
            override suspend fun cutsShort(recording: Recording, copy: Channel) = recording.sourceId == copy.sourceId
        }
        radio = RadioSession(backgroundScope, host, focus, { engine }, clock = { testScheduler.currentTime })
        body()
    }

    private fun TestScope.wait(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    /** Puts [station] on and lets it be heard. */
    private fun listenTo(station: RadioStation = harbour) {
        radio.play(station, all)
        engine.listener!!.onHeard()
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
        done.clear()
    }

    private fun drop(hopeless: Boolean = false) = engine.listener!!.onDropped("gone", hopeless)

    // ---- One connection --------------------------------------------------------------------------

    @Test
    fun `whatever picture is playing ends before the station opens`() = test {
        radio.play(harbour, all)
        assertThat(done).containsExactly("stop video", "open Harbour FM").inOrder()
        assertThat(phase).isEqualTo(RadioPhase.CONNECTING)
        assertThat(focus.held).isTrue()
        assertThat(awake).isTrue()
    }

    @Test
    fun `the old station's stream is closed before the new one's is opened`() = test {
        listenTo(harbour)
        radio.play(jazz, all)
        assertThat(done).containsExactly("close", "stop video", "open Jazz Quay").inOrder()
        assertThat(tuned).containsExactly("null > Harbour FM", "Harbour FM > Jazz Quay").inOrder()
    }

    @Test
    fun `a picture starting anywhere switches it off and frees the connection`() = test {
        listenTo()
        radio.stop() // what VideoStarting calls
        assertThat(done).containsExactly("release")
        assertThat(radio.state.value).isNull()
        assertThat(focus.held).isFalse()
        assertThat(awake).isFalse()

        engine.listener!!.onHeard()
        engine.listener!!.onDropped("late news", hopeless = false)
        focus.onChange(Change.GAINED)
        wait(3_600_000)
        assertThat(radio.state.value).isNull()
        assertThat(done).containsExactly("release")
    }

    @Test
    fun `stopped while the station was still opening, it never opens`() = test {
        focus.refusals = 1
        radio.play(harbour, all)
        radio.stop()
        wait(10_000)
        assertThat(done.none { it.startsWith("open") }).isTrue()
    }

    @Test
    fun `a new recording on the same provider switches it off, one on another provider doesn't`() = test {
        recording.value = listOf(recordingOn(id = 1, sourceId = 7))
        listenTo(harbour)
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)

        recording.value += recordingOn(id = 2, sourceId = 8)
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
        recording.value = recording.value.drop(1)
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
        recording.value += recordingOn(id = 3, sourceId = 7)
        assertThat(radio.state.value).isNull()
    }

    // ---- Pausing ---------------------------------------------------------------------------------

    @Test
    fun `a short pause keeps the stream`() = test {
        listenTo()
        radio.pause()
        assertThat(phase).isEqualTo(RadioPhase.PAUSED)
        assertThat(focus.held).isFalse()
        wait(59_000)
        radio.resume()
        assertThat(done).containsExactly("pause", "resume").inOrder()
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
        wait(300_000)
        assertThat(done).hasSize(2)
    }

    @Test
    fun `after a minute the connection goes back to the provider, and playing opens it again`() = test {
        listenTo()
        radio.pause()
        assertThat(awake).isTrue()
        wait(60_000)
        assertThat(done).containsExactly("pause", "close").inOrder()
        assertThat(phase).isEqualTo(RadioPhase.PAUSED)
        assertThat(awake).isFalse()

        done.clear()
        radio.togglePlaying()
        assertThat(phase).isEqualTo(RadioPhase.CONNECTING)
        assertThat(done).containsExactly("stop video", "open Harbour FM").inOrder()
        assertThat(awake).isTrue()
    }

    @Test
    fun `left paused for half an hour, it is off`() = test {
        listenTo()
        radio.pause()
        wait(60_000 + 29 * 60_000)
        assertThat(phase).isEqualTo(RadioPhase.PAUSED)
        wait(60_000)
        assertThat(radio.state.value).isNull()
    }

    @Test
    fun `paused while it is still opening, it stays silent when it gets there`() = test {
        radio.play(harbour, all)
        radio.pause()
        done.clear()
        engine.listener!!.onHeard()
        assertThat(phase).isEqualTo(RadioPhase.PAUSED)
        assertThat(done).containsExactly("pause")
        radio.resume()
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
    }

    @Test
    fun `a stream lost during a pause is opened afresh by play`() = test {
        listenTo()
        radio.pause()
        drop()
        assertThat(phase).isEqualTo(RadioPhase.PAUSED)
        done.clear()
        radio.resume()
        assertThat(done).containsExactly("stop video", "open Harbour FM").inOrder()
    }

    @Test
    fun `choosing the station that is paused goes on with it`() = test {
        listenTo()
        radio.pause()
        radio.play(harbour, all)
        assertThat(done).containsExactly("pause", "resume").inOrder()
        radio.play(harbour, all)
        assertThat(done).hasSize(2)
    }

    @Test
    fun `pulling the headphones out pauses`() = test {
        listenTo()
        engine.listener!!.onUnplugged()
        assertThat(phase).isEqualTo(RadioPhase.PAUSED)
    }

    // ---- Sharing the speaker ---------------------------------------------------------------------

    @Test
    fun `a call silences it, and it goes on afterwards`() = test {
        listenTo()
        focus.onChange(Change.INTERRUPTED)
        assertThat(phase).isEqualTo(RadioPhase.INTERRUPTED)
        assertThat(focus.held).isTrue()
        focus.onChange(Change.GAINED)
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
        assertThat(done).containsExactly("pause", "resume").inOrder()
    }

    @Test
    fun `after a long call the station is opened again`() = test {
        listenTo()
        focus.onChange(Change.INTERRUPTED)
        wait(10 * 60_000)
        assertThat(done).containsExactly("pause", "close").inOrder()
        focus.onChange(Change.GAINED)
        assertThat(phase).isEqualTo(RadioPhase.CONNECTING)
        assertThat(done.last()).isEqualTo("open Harbour FM")
    }

    @Test
    fun `paused by hand during a call, it stays paused`() = test {
        listenTo()
        focus.onChange(Change.INTERRUPTED)
        radio.pause()
        focus.onChange(Change.GAINED)
        assertThat(phase).isEqualTo(RadioPhase.PAUSED)
    }

    @Test
    fun `another app playing pauses it for good`() = test {
        listenTo()
        focus.onChange(Change.LOST)
        assertThat(phase).isEqualTo(RadioPhase.PAUSED)
        focus.onChange(Change.GAINED)
        assertThat(phase).isEqualTo(RadioPhase.PAUSED)
    }

    @Test
    fun `spoken directions turn it down for a moment`() = test {
        listenTo()
        focus.onChange(Change.QUIETER)
        assertThat(engine.loudness).isLessThan(0.5f)
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
        focus.onChange(Change.GAINED)
        assertThat(engine.loudness).isEqualTo(1f)
    }

    @Test
    fun `turned down and then paused, it comes back at full volume`() = test {
        listenTo()
        focus.onChange(Change.QUIETER)
        radio.pause()
        radio.resume()
        assertThat(engine.loudness).isEqualTo(1f)
    }

    @Test
    fun `a refused speaker is asked for again, then it stays paused without opening anything`() = test {
        focus.refusals = 2
        radio.play(harbour, all)
        assertThat(done).isEmpty()
        wait(600)
        assertThat(done).contains("open Harbour FM")

        radio.stop()
        done.clear()
        focus.refusals = 100
        radio.play(jazz, all)
        wait(5_000)
        assertThat(phase).isEqualTo(RadioPhase.PAUSED)
        assertThat(done).isEmpty()
    }

    // ---- Lost stations ---------------------------------------------------------------------------

    @Test
    fun `a stream the provider ends every half minute is opened again each time`() = test {
        listenTo()
        repeat(40) {
            wait(30_000)
            drop()
            engine.listener!!.onHeard()
        }
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
        assertThat(done.count { it == "open Harbour FM" }).isEqualTo(40)
    }

    @Test
    fun `one that keeps breaking off at once is given up`() = test {
        listenTo()
        repeat(9) {
            wait(2_000)
            drop()
            if (phase == RadioPhase.CONNECTING) engine.listener!!.onHeard()
        }
        assertThat(phase).isEqualTo(RadioPhase.FAILED)
        assertThat(radio.state.value?.message).isEqualTo("gone")
        assertThat(focus.held).isFalse()

        radio.togglePlaying()
        assertThat(phase).isEqualTo(RadioPhase.CONNECTING)
        assertThat(radio.state.value?.message).isNull()
        assertThat(done.last()).isEqualTo("open Harbour FM")
    }

    @Test
    fun `a station that was playing is waited for through a long tunnel`() = test {
        listenTo()
        drop()
        repeat(13) {
            drop()
            assertThat(phase).isEqualTo(RadioPhase.CONNECTING)
            wait(60_000)
        }
        engine.listener!!.onHeard()
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
    }

    @Test
    fun `it doesn't wait for ever`() = test {
        listenTo()
        drop()
        repeat(15) {
            drop()
            wait(60_000)
        }
        assertThat(phase).isEqualTo(RadioPhase.FAILED)
    }

    @Test
    fun `a station that never started is tried three times`() = test {
        radio.play(harbour, all)
        repeat(3) {
            assertThat(phase).isEqualTo(RadioPhase.CONNECTING)
            drop()
            wait(2_000)
        }
        assertThat(phase).isEqualTo(RadioPhase.FAILED)
        assertThat(done.count { it == "open Harbour FM" }).isEqualTo(3)
    }

    @Test
    fun `one whose address is wrong is tried once`() = test {
        radio.play(harbour, all)
        drop(hopeless = true)
        assertThat(phase).isEqualTo(RadioPhase.FAILED)
        wait(120_000)
        assertThat(done.count { it.startsWith("open") }).isEqualTo(1)
    }

    @Test
    fun `when the best copy won't start, the next one gets its turn`() = test {
        val twice = RadioStation(harbour.copies + station(9, "Harbour FM", sourceId = 8).copies)
        radio.play(twice, listOf(twice, jazz))
        drop(hopeless = true)
        assertThat(opened).containsExactly(1L, 9L).inOrder()
        assertThat(phase).isEqualTo(RadioPhase.CONNECTING)
        engine.listener!!.onHeard()

        // It stays with the copy that plays, and minds the recordings of that provider.
        radio.pause()
        wait(120_000)
        radio.resume()
        assertThat(opened).containsExactly(1L, 9L, 9L).inOrder()
        engine.listener!!.onHeard()
        recording.value = listOf(recordingOn(id = 1, sourceId = 7))
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
        recording.value += recordingOn(id = 2, sourceId = 8)
        assertThat(radio.state.value).isNull()
    }

    @Test
    fun `when no copy starts it says so, and trying again begins with the best`() = test {
        val twice = RadioStation(harbour.copies + station(9, "Harbour FM", sourceId = 8).copies)
        radio.play(twice)
        drop(hopeless = true)
        drop(hopeless = true)
        assertThat(phase).isEqualTo(RadioPhase.FAILED)
        radio.resume()
        assertThat(opened).containsExactly(1L, 9L, 1L).inOrder()
    }

    @Test
    fun `a stall shows as connecting until there is sound again`() = test {
        listenTo()
        engine.listener!!.onWaiting()
        assertThat(phase).isEqualTo(RadioPhase.CONNECTING)
        assertThat(radio.state.value!!.wantsSound).isTrue()
        engine.listener!!.onHeard()
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
    }

    // ---- Next and previous -----------------------------------------------------------------------

    @Test
    fun `next and previous go round, past the stations behind the PIN`() = test {
        radio.play(harbour, all)
        radio.previous()
        assertThat(radio.state.value?.station).isEqualTo(talk)
        radio.next()
        assertThat(radio.state.value?.station).isEqualTo(harbour)

        needPin += jazz.id
        radio.next()
        assertThat(radio.state.value?.station).isEqualTo(talk)
    }

    @Test
    fun `pressed several times, only the last station is opened`() = test {
        listenTo(harbour)
        radio.next()
        wait(200)
        radio.next()
        wait(200)
        radio.next()
        radio.next()
        wait(1_000)
        assertThat(radio.state.value?.station).isEqualTo(jazz)
        assertThat(done.filter { it.startsWith("open") }).containsExactly("open Jazz Quay")
        assertThat(done.first()).isEqualTo("close")
    }

    @Test
    fun `with nowhere to go the buttons aren't offered and do nothing`() = test {
        radio.play(harbour)
        assertThat(radio.state.value!!.canStep).isFalse()
        radio.next()
        radio.previous()
        assertThat(radio.state.value?.station).isEqualTo(harbour)

        needPin += listOf(jazz.id, talk.id)
        radio.play(harbour, all)
        assertThat(radio.state.value!!.canStep).isFalse()
        needPin.clear()
        radio.play(harbour, all)
        assertThat(radio.state.value!!.canStep).isTrue()
    }

    @Test
    fun `a new station starts without the last one's song`() = test {
        listenTo(harbour)
        engine.listener!!.onSong("Artist - Song")
        assertThat(radio.state.value?.song).isEqualTo("Artist - Song")
        radio.next()
        assertThat(radio.state.value?.song).isNull()
    }

    // ---- The guide and the sleep timer -----------------------------------------------------------

    @Test
    fun `what is on changes when the programme does`() = test {
        val hour = 3_600_000L
        guide = { now -> programme("Hour ${now / hour}", now / hour * hour) to programme("Hour ${now / hour + 1}", (now / hour + 1) * hour) }
        radio.play(harbour, all)
        assertThat(radio.state.value?.now?.title).isEqualTo("Hour 0")
        assertThat(radio.state.value?.next?.title).isEqualTo("Hour 1")
        wait(hour)
        assertThat(radio.state.value?.now?.title).isEqualTo("Hour 1")
        // No guide for this one, and nothing left over from the last.
        radio.play(jazz, all)
        assertThat(radio.state.value?.now).isNull()
    }

    @Test
    fun `the sleep timer switches it off`() = test {
        listenTo()
        sleep.value = 15 * 60_000
        wait(14 * 60_000)
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
        wait(60_000)
        assertThat(radio.state.value).isNull()
    }

    @Test
    fun `a sleep timer that ran out earlier doesn't stop a station put on now`() = test {
        wait(100_000)
        sleep.value = 50_000
        listenTo()
        wait(1_000)
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
        assertThat(sleep.value).isNull()
    }

    @Test
    fun `a sleep timer switched off again leaves it on`() = test {
        listenTo()
        sleep.value = 60_000
        wait(30_000)
        sleep.value = null
        wait(120_000)
        assertThat(phase).isEqualTo(RadioPhase.PLAYING)
    }

    private fun station(id: Long, name: String, sourceId: Long = 7, guideId: String? = null) = RadioStation(
        listOf(
            Channel(
                id = id, sourceId = sourceId, streamId = "$id", name = name, categoryId = "4", logoUrl = null,
                epgChannelId = guideId, number = null, streamUrl = "http://example.test/$id", radio = true,
            ),
        ),
    )

    private fun programme(title: String, start: Long) = Programme(
        feedId = 1, epgChannelId = "harbour.demo", startUtcMillis = start, endUtcMillis = start + 3_600_000, title = title,
    )

    private fun recordingOn(id: Long, sourceId: Long) = Recording(
        id = id, channelId = 50, sourceId = sourceId, channelName = "One", title = "One", filePath = "", streamUrl = "",
        status = RecordingStatus.RECORDING,
    )
}
