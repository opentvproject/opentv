/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.content.Context
import android.view.KeyEvent.KEYCODE_CHANNEL_DOWN
import android.view.KeyEvent.KEYCODE_CHANNEL_UP
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_LAST_CHANNEL
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.player.PlaybackErrors.Reach
import app.opentv.radio.FakeStation
import app.opentv.testing.AppDriver
import app.opentv.trakt.forgetOtherTests
import app.opentv.ui.player.DeadChannels.Move
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Channels that don't start, for viewers who would rather not be left with them (#112). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class DeadChannelsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val settings get() = graph.settings
    private val controller get() = graph.livePlaybackSession.controller
    private val station = FakeStation()
    private val modeAsBefore = settings.appMode.value
    private var driver: AppDriver? = null
    private val app get() = driver!!

    @Before
    fun setUp() {
        forgetOtherTests()
        ServiceLocator.resetForTests()
        FakeStation.addDecoder()
    }

    @After
    fun tearDown() {
        driver?.close()
        controller.release()
        station.close()
        settings.setAppMode(modeAsBefore)
        settings.setSkipsDeadChannels(false)
        settings.lastChannelId = 0
        ServiceLocator.resetForTests()
        forgetOtherTests()
    }

    private fun channel(id: Long, name: String, group: String = name, quality: Int = 0) = Channel(
        id = id, sourceId = 1, streamId = "$id", name = name, categoryId = "b", logoUrl = null, epgChannelId = null,
        number = id.toInt(), streamUrl = "${station.url}/$id", sortIndex = id.toInt(),
        displayName = name, groupKey = group.lowercase(), qualityRank = quality,
    )
    private val harbour = channel(1, "Harbour")
    private val quay = channel(2, "Quay")
    private val pier = channel(3, "Pier")
    private val light = channel(4, "Lighthouse")

    // ---- Where to go -------------------------------------------------------------------------

    private fun DeadChannels.at(channel: Channel, copies: List<Channel> = listOf(channel), reach: Reach = Reach.CHANNEL): Move? {
        opens(channel.id)
        return next(channel, copies, reach)
    }

    @Test
    fun `another copy comes first, and then the next channel, the way the viewer is going`() {
        val dead = DeadChannels()
        val copies = (10L..14L).map { channel(it, "Quay") }
        dead.walks(-1)
        assertThat(dead.at(copies[2], copies)).isEqualTo(Move.Copy(copies[0]))
        assertThat(dead.at(copies[0], copies)).isEqualTo(Move.Copy(copies[1]))
        // Not all of them: the next channel is what the viewer is waiting for.
        assertThat(dead.at(copies[1], copies)).isEqualTo(Move.Step(-1))
        assertThat(dead.at(harbour)).isEqualTo(Move.Step(-1))
        dead.opens(pier.id)
        dead.plays()
        assertThat(dead.at(light)).isEqualTo(Move.Step(1))
    }

    @Test
    fun `it doesn't go on for ever`() {
        val dead = DeadChannels()
        // A short list, all the way round.
        assertThat(listOf(harbour, quay, pier, harbour).map { dead.at(it) }).containsExactly(Move.Step(1), Move.Step(1), Move.Step(1), null).inOrder()
        // The viewer picks another one: a fresh start.
        val many = (20L..40L).map { channel(it, "Channel $it") }
        assertThat(many.takeWhile { dead.at(it) != null }).hasSize(DeadChannels.MOST_SKIPPED)
        // The provider has had enough of us.
        assertThat(many.map { DeadChannels().at(it, reach = Reach.ALL) }.toSet()).containsExactly(null)
        assertThat(many.takeWhile { dead.at(it, reach = Reach.PERHAPS_ALL) != null }).hasSize(DeadChannels.MOST_TURNED_AWAY - 1)
    }

    // ---- In the app --------------------------------------------------------------------------

    private fun open(vararg channels: Channel, skips: Boolean = true) {
        settings.setAppMode(AppSettings.AppMode.TV)
        settings.setSkipsDeadChannels(skips)
        settings.lastChannelId = 0
        runBlocking {
            graph.database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = station.url))
            graph.database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
            graph.database.channels().upsertAll(channels.toList())
        }
        driver = AppDriver(remote = true)
        app.waitFor("the preview") { channels[0].name in app.focused && controller.player.isPlaying }
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("full screen") { !shows(channels.last().name) }
        app.settle()
    }

    private fun shows(what: String) = app.words.any { what in it }
    private fun plays(channel: Channel) = settings.lastChannelId == channel.id && controller.hasPlayed(channel.id) && controller.player.isPlaying

    @Test
    fun `dead channels are passed over until one plays, and the way back leads to the last that did`() {
        station.refuses += mapOf("/2" to 404, "/3" to 404)
        open(harbour, quay, pier, light)
        app.press(KEYCODE_CHANNEL_UP)
        app.waitFor("the first notice") { shows("Skipped Quay") }
        app.waitFor("the second") { shows("Skipped Pier") }
        app.waitFor("the first that plays") { plays(light) }
        assertThat(station.paths.distinct()).containsExactly("/1", "/2", "/3", "/4").inOrder()
        app.waitFor("the end of the notice") { !shows("Skipped") }
        app.press(KEYCODE_LAST_CHANNEL)
        app.waitFor("the one before") { plays(harbour) }
    }

    @Test
    fun `it goes up when the viewer does`() {
        station.refuses += mapOf("/4" to 404)
        open(harbour, quay, pier, light)
        app.press(KEYCODE_CHANNEL_DOWN)
        app.waitFor("the one above") { plays(pier) }
        assertThat("/2" in station.paths).isFalse()
    }

    @Test
    fun `without the switch the viewer stays with it, and reads why`() {
        station.refuses += mapOf("/2" to 404)
        open(harbour, quay, pier, light, skips = false)
        app.press(KEYCODE_CHANNEL_UP)
        app.waitFor("the reason") { shows("no longer exists") }
        app.settle(3_000)
        assertThat(shows("Try again")).isTrue()
        assertThat(station.paths.distinct()).containsExactly("/1", "/2").inOrder()
    }

    @Test
    fun `another copy of the channel takes its place`() {
        station.refuses += mapOf("/5" to 404, "/6" to 404)
        open(harbour, channel(5, "Quay", quality = 3), channel(6, "Quay", quality = 2), quay, pier)
        app.press(KEYCODE_CHANNEL_UP)
        app.waitFor("the notice") { shows("Switched to another copy") }
        app.waitFor("the copy that plays") { plays(quay) }
        assertThat(shows("Skipped") || shows("steadier")).isFalse()
        // One after the other, and never back to one that has failed.
        assertThat(station.paths.filterIndexed { i, path -> path != station.paths.getOrNull(i - 1) })
            .containsExactly("/1", "/5", "/6", "/2").inOrder()
    }

    @Test
    fun `without the switch it is the rescue from a poor copy that looks for a better one`() {
        station.refuses += mapOf("/5" to 404)
        open(harbour, channel(5, "Quay", quality = 3), quay, pier, skips = false)
        app.press(KEYCODE_CHANNEL_UP)
        app.waitFor("the notice") { shows("Switched to a steadier copy") }
        app.waitFor("the other copy") { plays(quay) }
        assertThat(shows("Switched to another copy")).isFalse()
    }

    @Test
    fun `a provider that turns us away isn't asked for one channel after the other`() {
        val many = (2L..9L).map { channel(it, "Channel $it") }
        station.refuses += many.associate { "/${it.id}" to 403 }
        open(harbour, *many.toTypedArray())
        app.press(KEYCODE_CHANNEL_UP)
        app.waitFor("the third to be refused") { "/4" in station.paths }
        app.waitFor("the reason") { shows("The server refused this stream") && shows("Try again") }
        app.settle(5_000)
        assertThat(station.paths.distinct()).containsExactly("/1", "/2", "/3", "/4").inOrder()
        assertThat(shows("Try again")).isTrue()
    }

    @Test
    fun `one that never answers is passed over too, but not while nobody is watching or something is open`() {
        station.refuses += mapOf("/2" to 0)
        open(harbour, quay, pier, light)
        app.press(KEYCODE_CHANNEL_UP)
        app.waitFor("the silent one") { "/2" in station.paths }
        app.leave()
        app.settle(DeadChannels.START_MILLIS + 2_000)
        assertThat("/3" in station.paths).isFalse()
        app.comeBack()
        app.waitFor("the notice") { shows("Skipped Quay") }
        app.waitFor("the next one") { plays(pier) }
    }
}
