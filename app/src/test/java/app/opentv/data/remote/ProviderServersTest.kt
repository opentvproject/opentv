/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which of a provider's servers is asked, and when the app goes on with another (#303). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class ProviderServersTest {
    private val provider = Source(
        id = 7, name = "Harbour", kind = SourceKind.XTREAM, url = ONE, otherUrls = "$TWO\n$THREE", username = "ann", password = "x",
    )
    private val memory = ProviderServers.forNow()
    private val asked = ArrayList<String>()

    /** After how long each server answers, and whether it lets us in. */
    private val answers = HashMap<String, Pair<Long, Boolean>>()

    private val TestScope.servers
        get() = ProviderServers(memory, clock = { currentTime }) { source ->
            assertThat(source.otherUrls).isNull()
            asked += source.url
            val (after, letsIn) = answers.getValue(source.url)
            delay(after)
            letsIn
        }

    private fun ProviderServers.now() = inUse(provider).url

    @Test
    fun `the one in use stays in use as long as it answers, however slow it is`() = runTest {
        answers += mapOf(ONE to (1_400L to true), TWO to (10L to true), THREE to (10L to true))
        val servers = servers
        assertThat(servers.now()).isEqualTo(ONE)
        assertThat(servers.goOn(provider, ONE)).isFalse()
        assertThat(servers.now()).isEqualTo(ONE)
        // Nobody else has been troubled.
        assertThat(asked).containsExactly(ONE)
    }

    @Test
    fun `once it refuses, the first of the others to answer takes over, and keeps it`() = runTest {
        answers += mapOf(ONE to (20L to false), TWO to (900L to true), THREE to (300L to true))
        val servers = servers
        assertThat(servers.goOn(provider, ONE)).isTrue()
        assertThat(currentTime).isEqualTo(320)
        assertThat(servers.now()).isEqualTo(THREE)
        // The first is back, which is no reason to change again.
        answers[ONE] = 1L to true
        advanceTimeBy(60_000)
        assertThat(servers.goOn(provider, THREE)).isFalse()
        assertThat(servers.now()).isEqualTo(THREE)
    }

    @Test
    fun `one that says nothing is not waited for`() = runTest {
        answers += mapOf(ONE to (60_000L to false), TWO to (50L to false), THREE to (400L to true))
        val servers = servers
        assertThat(servers.goOn(provider, ONE)).isTrue()
        assertThat(currentTime).isEqualTo(1_900)
        assertThat(servers.now()).isEqualTo(THREE)
    }

    @Test
    fun `with no connection at all everything stays as it is`() = runTest {
        answers += listOf(ONE, TWO, THREE).associateWith { 100L to false }
        val servers = servers
        assertThat(servers.goOn(provider, ONE)).isFalse()
        assertThat(servers.now()).isEqualTo(ONE)
        assertThat(asked).containsExactly(ONE, TWO, THREE)
    }

    @Test
    fun `however many notice it, the servers are asked once`() = runTest {
        answers += mapOf(ONE to (100L to false), TWO to (100L to true), THREE to (5_000L to true))
        val servers = servers
        assertThat(List(5) { async { servers.goOn(provider, ONE) } }.awaitAll()).containsExactly(true, true, true, true, true)
        assertThat(asked).containsExactly(ONE, TWO, THREE)
        assertThat(servers.now()).isEqualTo(TWO)
    }

    @Test
    fun `a channel that is off the air doesn't have them asked again and again`() = runTest {
        answers += mapOf(ONE to (100L to true))
        val servers = servers
        repeat(5) {
            assertThat(servers.goOn(provider, ONE)).isFalse()
            advanceTimeBy(1_500)
        }
        assertThat(asked).hasSize(1)
        advanceTimeBy(5_000)
        servers.goOn(provider, ONE)
        assertThat(asked).hasSize(2)
    }

    @Test
    fun `what is stored is asked for at the server in use`() {
        val servers = ProviderServers(memory, clock = { 0 }) { error("Not asked") }
        val channel = "$ONE/live/ann/x/12.ts"
        assertThat(servers.at(provider, channel)).isEqualTo(channel)
        memory[7] = TWO
        assertThat(servers.at(provider, channel)).isEqualTo("http://two.example/iptv/live/ann/x/12.ts")
        assertThat(servers.at(provider, "$TWO/live/ann/x/12.ts")).isEqualTo("http://two.example/iptv/live/ann/x/12.ts")
        // A channel that the provider has somewhere else altogether.
        assertThat(servers.at(provider, "http://one.example:80801/live/1.ts")).isEqualTo("http://one.example:80801/live/1.ts")
        memory[7] = ONE
        assertThat(servers.at(provider, "$TWO/live/ann/x/12.ts")).isEqualTo(channel)
    }

    @Test
    fun `a server that was taken off the list isn't asked any more`() = runTest {
        answers += mapOf(ONE to (0L to false), TWO to (0L to true), THREE to (9L to true))
        val servers = servers
        servers.goOn(provider, ONE)
        assertThat(servers.inUse(provider.copy(otherUrls = THREE)).url).isEqualTo(ONE)
        servers.forget(7)
        assertThat(servers.now()).isEqualTo(ONE)
    }

    @Test
    fun `a provider with one server is left alone`() = runTest {
        val single = provider.copy(otherUrls = null)
        val servers = ProviderServers(memory, clock = { 0 }) { error("Not asked") }
        assertThat(servers.goOn(single, ONE)).isFalse()
        servers.check(single)
        assertThat(servers.inUse(single)).isSameInstanceAs(single)
        assertThat(servers.at(single, "$TWO/live/1.ts")).isEqualTo("$TWO/live/1.ts")
    }

    private companion object {
        const val ONE = "http://one.example:8080"
        const val TWO = "http://two.example/iptv"
        const val THREE = "http://three.example"
    }
}
