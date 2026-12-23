/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.repo.server.OpenChannels
import app.opentv.data.repo.server.OpenChannels.Key
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Who gets a media server's few tuners, and when they are given back. */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenChannelsTest {

    private val one = Key(1, "one")
    private val two = Key(1, "two")

    /** What was opened (+) and closed (-), and when. */
    private val log = ArrayList<String>()
    private val inUse = MutableStateFlow<Set<String>>(emptySet())

    private fun test(body: suspend TestScope.(OpenChannels) -> Unit) = runTest {
        body(OpenChannels(backgroundScope, inUse, graceMillis = 5_000))
    }

    private fun TestScope.tuner(url: String, takes: Long = 1_000) = OpenChannels.Tuner(
        open = {
            delay(takes)
            log += "+$url@$currentTime"
            url
        },
        close = { log += "-$it@$currentTime" },
    )

    private suspend fun TestScope.tune(channels: OpenChannels, key: Key, takes: Long = 1_000): String? =
        channels.open(key, tuner("${key.sourceId}/${key.channelId}", takes))

    @Test
    fun `a channel is opened once for the guide and the full screen`() = test { channels ->
        val url = tune(channels, one)!!
        inUse.value = setOf(url)
        assertThat(tune(channels, one)).isEqualTo(url)
        assertThat(channels.openAt(one)).isEqualTo(url)
        assertThat(log).containsExactly("+1/one@1000")
    }

    @Test
    fun `it is given back a moment after the last use`() = test { channels ->
        val url = tune(channels, one)!!
        inUse.value = setOf(url)
        advanceTimeBy(60_000)
        inUse.value = emptySet()
        // The guide lets go of the picture before the full screen has it.
        advanceTimeBy(3_000)
        inUse.value = setOf(url)
        advanceTimeBy(60_000)
        assertThat(log).hasSize(1)

        inUse.value = emptySet()
        advanceTimeBy(4_999)
        runCurrent()
        assertThat(log).hasSize(1)
        advanceTimeBy(2)
        assertThat(log.last()).startsWith("-1/one")
        assertThat(channels.openAt(one)).isNull()
    }

    @Test
    fun `another channel doesn't have to wait for that moment`() = test { channels ->
        inUse.value = setOf(tune(channels, one)!!)
        runCurrent()
        inUse.value = emptySet()
        tune(channels, two)
        assertThat(log).containsExactly("+1/one@1000", "-1/one@1000", "+1/two@2000").inOrder()
    }

    @Test
    fun `a channel that is being recorded stays open when the viewer goes elsewhere`() = test { channels ->
        val recorded = tune(channels, one)!!
        inUse.value = setOf(recorded)
        runCurrent()
        inUse.value = setOf(recorded, tune(channels, two)!!)
        advanceTimeBy(600_000)
        assertThat(log).containsExactly("+1/one@1000", "+1/two@2000").inOrder()
    }

    @Test
    fun `zapping past a channel leaves no tuner taken, and the next one waits for it`() = test { channels ->
        val passing = launch { tune(channels, one, takes = 3_000) }
        advanceTimeBy(500)
        passing.cancel()
        val stayed = async { tune(channels, two) }
        // One that was only waiting for its turn is never opened at all.
        val skipped = launch { tune(channels, Key(1, "three")) }
        advanceTimeBy(100)
        skipped.cancel()
        assertThat(stayed.await()).isEqualTo("1/two")
        assertThat(log).containsExactly("+1/one@3000", "-1/one@3000", "+1/two@4000").inOrder()
    }

    @Test
    fun `a server that never answers doesn't hold up the next channel for long`() = test { channels ->
        val stuck = launch { tune(channels, one, takes = 60_000) }
        advanceTimeBy(100)
        stuck.cancel()
        tune(channels, two)
        assertThat(currentTime).isLessThan(15_000)
        // And should it answer after all, its tuner is given back.
        advanceTimeBy(60_000)
        assertThat(log).contains("-1/one@60000")
    }

    @Test
    fun `an address that nobody takes up is given back too`() = test { channels ->
        tune(channels, one)
        advanceTimeBy(5_001)
        assertThat(log.last()).startsWith("-1/one")
    }

    @Test
    fun `a channel that won't open is an error for whoever asked, and only for them`() = test { channels ->
        val failed = runCatching { channels.open(one, OpenChannels.Tuner({ throw IOException("No tuner free") }, {})) }
        assertThat(failed.exceptionOrNull()).hasMessageThat().isEqualTo("No tuner free")
        assertThat(channels.open(one, OpenChannels.Tuner({ null }, {}))).isNull()
        assertThat(tune(channels, one)).isEqualTo("1/one")
    }

    @Test
    fun `removing a server closes what it has open, and not the others`() = test { channels ->
        val other = Key(2, "one")
        inUse.value = setOf("1/one", "2/one")
        tune(channels, one)
        tune(channels, other)
        channels.closeAll(1)
        assertThat(log.last()).startsWith("-1/one")
        assertThat(channels.openAt(one)).isNull()
        assertThat(channels.openAt(other)).isEqualTo("2/one")
    }

    @Test
    fun `an address that stopped working is opened again, once for everybody`() = test { channels ->
        var opened = 0
        val tuner = OpenChannels.Tuner(open = { "1/one?${++opened}" }, close = { log += "-$it" })
        val first = channels.open(one, tuner)!!
        inUse.value = setOf(first)
        runCurrent()
        // Both the viewer and a recording were on it. The viewer notices first.
        val second = channels.open(one, tuner, insteadOf = first)!!
        assertThat(second).isEqualTo("1/one?2")
        inUse.value = setOf(first, second)
        runCurrent()
        assertThat(channels.open(one, tuner, insteadOf = first)).isEqualTo(second)
        inUse.value = setOf(second)
        advanceTimeBy(5_001)
        assertThat(log).containsExactly("-1/one?1")
        assertThat(channels.openAt(one)).isEqualTo(second)
    }

    @Test
    fun `with one tuner, the dead stream gives it up before the channel is opened again`() = test { channels ->
        val first = tune(channels, one)!!
        inUse.value = setOf(first)
        runCurrent()
        inUse.value = emptySet()
        channels.open(one, tuner("1/one again"), insteadOf = first)
        assertThat(log).containsExactly("+1/one@1000", "-1/one@1000", "+1/one again@2000").inOrder()
    }

    @Test
    fun `what is open is noted down, for the next run of the app to close if this one is killed`() = runTest {
        val noted = ArrayList<Pair<Long, Set<String>>>()
        val channels = OpenChannels(backgroundScope, inUse, graceMillis = 5_000, noted = { source, open -> noted += source to open })
        tune(channels, one)
        tune(channels, Key(2, "one"))
        inUse.value = setOf("1/one", "2/one")
        runCurrent()
        inUse.value = setOf("2/one")
        advanceTimeBy(5_001)
        assertThat(noted).containsExactly(1L to setOf("1/one"), 2L to setOf("2/one"), 1L to emptySet<String>()).inOrder()
    }

    @Test
    fun `the converted copy of a channel is another stream`() = test { channels ->
        val plain = tune(channels, one)!!
        inUse.value = setOf(plain)
        assertThat(channels.open(one.copy(converted = true), tuner("1/one.m3u8"))).isEqualTo("1/one.m3u8")
        assertThat(channels.openAt(one)).isEqualTo(plain)
    }
}
