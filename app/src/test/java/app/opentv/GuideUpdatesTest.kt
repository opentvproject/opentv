/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.repo.GuideUpdates
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** The queue that all guide updates go through: what is downloaded, in what order, and what it tells. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class GuideUpdatesTest {

    private val graph get() = ServiceLocator.get(RuntimeEnvironment.getApplication())
    private val updates get() = graph.guideUpdates
    private val state: GuideUpdates.State get() = updates.state.value
    private val feeds get() = graph.database.epgFeeds()
    private val now = System.currentTimeMillis()

    /** What the server says to a path, if not a small guide. */
    private val answers = ConcurrentHashMap<String, () -> Response>()
    private val release = CountDownLatch(1)
    private val server = FakeHttpServer { answers[it.path]?.invoke() ?: Response(200, guide(3)) }
    private val downloaded get() = server.requests.map { it.path.removePrefix("/") }

    @After
    fun tearDown() {
        release.countDown()
        server.close()
        ServiceLocator.resetForTests()
    }

    private fun guide(programmes: Int, title: String = "New"): String {
        val time = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        return (0 until programmes).joinToString("", """<tv><channel id="harbour"><display-name>Harbour One</display-name></channel>""", "</tv>") {
            val start = now + it * 60_000L
            """<programme channel="harbour" start="${time.format(Date(start))}" stop="${time.format(Date(start + 60_000))}"><title>$title $it</title></programme>"""
        }
    }

    /** Sends the first [part] of [body] and the rest only after [release]. */
    private fun held(body: ByteArray, part: Int, headers: Map<String, String> = emptyMap()) = Response(
        body = body.copyOf(part),
        headers = headers,
        stream = { out ->
            release.await(30, TimeUnit.SECONDS)
            out.write(body, part, body.size - part)
            out.flush()
        },
    )

    private fun hold(name: String) {
        val body = guide(3).toByteArray()
        answers["/$name"] = { held(body, 10) }
    }

    private suspend fun feed(name: String, on: Boolean = true, recent: Boolean = true): EpgFeed {
        val feed = EpgFeed(name = name, url = "${server.url}/$name", enabled = on, lastSyncMillis = if (recent) now else 0)
        return feed.copy(id = feeds.insert(feed))
    }

    private suspend fun harbourOne(source: Long) = graph.database.channels().upsertAll(
        listOf(
            Channel(
                sourceId = source, streamId = "1", name = "Harbour One", streamUrl = "http://127.0.0.1:1/1", logoUrl = null,
                categoryId = null, number = null, epgChannelId = null,
            ),
        ),
    )

    private suspend fun saved(feed: EpgFeed) = feeds.byId(feed.id)!!

    private suspend fun listings(feed: EpgFeed) = graph.database.programmes().countForFeed(feed.id)

    private fun eventually(what: String, done: suspend () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000
        while (!runBlocking { done() }) {
            assertWithMessage("$what, but $state").that(System.nanoTime()).isLessThan(end)
            Thread.sleep(5)
        }
    }

    private fun GuideUpdates.State.idle() = downloading == null && waiting.isEmpty() && !matching && result != null

    @Test
    fun `a failed guide backs off across launches without hiding other work or claiming success`() = runBlocking<Unit> {
        val bad = feed("bad", recent = false)
        answers["/bad"] = { Response(503, "") }
        assertThat(updates.updateAll(now).feedsFailed).isEqualTo(1)
        assertThat(saved(bad).lastSyncMillis).isEqualTo(0)
        ServiceLocator.resetForTests()

        val waiting = updates.updateAll(now + 60_000)
        assertThat(waiting.feedsSucceeded).isEqualTo(0)
        assertThat(waiting.programmesWritten).isEqualTo(0)
        assertThat(saved(bad).lastFailed).isTrue()
        feed("other", recent = false)
        updates.updateAll(now + 120_000)
        assertThat(downloaded).containsExactly("bad", "other").inOrder()

        answers.clear()
        updates.updateAll(now + 16 * 60_000)
        assertThat(downloaded).containsExactly("bad", "other", "bad").inOrder()
        assertThat(saved(bad).lastFailed).isFalse()
        assertThat(listings(bad)).isEqualTo(3)
    }

    @Test
    fun `single and all manual updates can retry a failed guide immediately`() = runBlocking<Unit> {
        val bad = feed("bad", recent = false)
        answers["/bad"] = { Response(503, "") }
        updates.updateAll(now)
        updates.start(bad.id)
        eventually("a second attempt") { downloaded.size == 2 && state.idle() }
        answers.clear()
        assertThat(updates.updateAll(now, force = true).feedsSucceeded).isEqualTo(1)
        assertThat(saved(bad).lastFailed).isFalse()
        assertThat(downloaded).hasSize(3)
    }

    @Test
    fun `a clock moving backwards cannot strand a failed guide`() = runBlocking<Unit> {
        feed("bad", recent = false)
        answers["/bad"] = { Response(503, "") }
        updates.updateAll(now)
        answers.clear()
        assertThat(updates.updateAll(now - 60_000).feedsSucceeded).isEqualTo(1)
        assertThat(downloaded).hasSize(2)
    }

    @Test
    fun `fresh guides reuse matches across launches but a rename with the same row count rematches`() = runBlocking<Unit> {
        val source = graph.database.sources().insert(
            Source(name = "A", kind = SourceKind.M3U, url = "http://127.0.0.1:1/a", enabled = false),
        )
        harbourOne(source)
        feed("local", recent = false)
        assertThat(updates.updateAll(now).channelsMatched).isEqualTo(1)
        ServiceLocator.resetForTests()
        fun matches() = ShadowLog.getLogsForTag("EpgRepository").count { it.msg.startsWith("Matcher:") }
        val before = matches()
        assertThat(before).isGreaterThan(0)
        assertThat(updates.updateAll(now).channelsMatched).isEqualTo(1)
        assertThat(matches()).isEqualTo(before)

        val dao = graph.database.channels()
        val channel = dao.bySourceStream(source, "1")!!
        dao.upsertAll(listOf(channel.copy(name = "Mountain Three")))
        assertThat(updates.updateAll(now).channelsMatched).isEqualTo(0)
        assertThat(dao.bySourceStream(source, "1")!!.matchedEpgId).isNull()
        assertThat(matches()).isGreaterThan(before)

        dao.upsertAll(listOf(channel))
        assertThat(updates.updateAll(now).channelsMatched).isEqualTo(1)
        graph.database.programmes().deleteForFeed(feeds.enabled().single().id)
        assertThat(updates.updateAll(now).channelsMatched).isEqualTo(0)
        assertThat(downloaded).containsExactly("local")
    }

    @Test
    fun `one guide is updated however recent it is, and no other`() = runBlocking<Unit> {
        val one = feed("one")
        feed("other", recent = false)
        updates.start(one.id)
        eventually("the end of it") { state.idle() }
        assertThat(downloaded).containsExactly("one")
        assertThat(saved(one).programmeCount).isEqualTo(3)
        assertThat(saved(one).channelCount).isEqualTo(1)
    }

    @Test
    fun `updating all takes every guide that is on, and none that is off`() = runBlocking<Unit> {
        feed("recent"); feed("old", recent = false); feed("off", on = false, recent = false)
        assertThat(updates.updateAll(now, force = false).feedsSucceeded).isEqualTo(2)
        assertThat(downloaded).containsExactly("old")
        updates.updateAll(now, force = true)
        assertThat(downloaded).containsExactly("old", "recent", "old")
    }

    @Test
    fun `what is asked for during an update waits its turn, once`() = runBlocking<Unit> {
        val (first, second, third) = listOf(feed("first"), feed("second"), feed("third"))
        hold("first")
        updates.start(first.id)
        eventually("the first download") { state.downloading?.feedId == first.id && "first" in downloaded }
        assertThat(state.total).isEqualTo(1)

        for (feed in listOf(second, third, second, first)) updates.start(feed.id)
        assertThat(state.waiting).containsExactly(second.id, third.id).inOrder()
        assertThat(state.position to state.total).isEqualTo(1 to 3)
        // The refresh in the background joins in instead of starting a second round.
        val all = async(Dispatchers.Default) { updates.updateAll(now, force = true) }

        release.countDown()
        assertThat(all.await().feedsSucceeded).isAtLeast(3)
        eventually("the end of it") { state.idle() }
        assertThat(downloaded.take(3)).containsExactly("first", "second", "third").inOrder()
    }

    @Test
    fun `a cancelled guide stops at once, and the others carry on`() = runBlocking<Unit> {
        val (stopped, dropped, last) = listOf(feed("stopped"), feed("dropped"), feed("last"))
        hold("stopped")
        for (feed in listOf(stopped, dropped, last)) updates.start(feed.id)
        eventually("the first download") { "stopped" in downloaded }

        updates.cancel(dropped.id)
        assertThat(state.waiting).containsExactly(last.id)
        updates.cancel(stopped.id)
        assertThat(state.downloading?.feedId).isNotEqualTo(stopped.id)
        // The server never went on with the first.
        eventually("the end of it") { state.idle() }
        assertThat(downloaded).containsExactly("stopped", "last").inOrder()
        // As if nothing had been asked for.
        assertThat(saved(stopped)).isEqualTo(stopped)
        assertThat(saved(dropped)).isEqualTo(dropped)
    }

    @Test
    fun `a cancelled guide can be asked for again`() = runBlocking<Unit> {
        val feed = feed("again")
        hold("again")
        updates.start(feed.id)
        eventually("the download") { "again" in downloaded }
        answers.clear()
        updates.cancel(feed.id)
        updates.start(feed.id)
        eventually("the second one") { saved(feed).programmeCount == 3 && state.idle() }
    }

    @Test
    fun `switching a guide off cancels its update`() = runBlocking<Unit> {
        val (first, second) = listOf(feed("first"), feed("second"))
        hold("first")
        updates.start(first.id)
        updates.start(second.id)
        eventually("the first download") { "first" in downloaded }
        updates.switch(second, enabled = false)
        assertThat(state.waiting).isEmpty()
        updates.switch(first, enabled = false)
        eventually("the end of it") { state.idle() }
        assertThat(downloaded).containsExactly("first")
        assertThat(saved(first).lastFailed).isFalse()
    }

    @Test
    fun `switching on downloads only that guide, and only if its copy is old`() = runBlocking<Unit> {
        val recent = feed("recent", on = false)
        val old = feed("old", on = false, recent = false)
        feed("another", recent = false)
        updates.switch(recent, enabled = true)
        assertThat(state.idle()).isTrue()
        assertThat(downloaded).isEmpty()
        updates.switch(old, enabled = true)
        eventually("the download") { saved(old).programmeCount == 3 && state.idle() }
        assertThat(downloaded).containsExactly("old")
    }

    @Test
    fun `a guide that fails keeps its listings and says why, and the next one is updated`() = runBlocking<Unit> {
        val (bad, good) = listOf(feed("bad"), feed("good"))
        updates.updateAll(now, force = true)
        val before = saved(bad)
        answers["/bad"] = { Response(503, "") }
        val summary = updates.updateAll(now, force = true)
        assertThat(summary.feedsSucceeded to summary.feedsFailed).isEqualTo(1 to 1)
        assertThat(saved(bad)).isEqualTo(before.copy(lastFailed = true, lastResult = "Guide download failed (HTTP 503)."))
        assertThat(listings(bad)).isEqualTo(3)
        assertThat(saved(good).lastFailed).isFalse()

        answers.clear()
        updates.updateAll(now, force = true)
        assertThat(saved(bad).lastFailed).isFalse()
        assertThat(saved(bad).lastResult).isEmpty()
    }

    @Test
    fun `progress is a percentage when the server says how much there is, compressed too`() = runBlocking<Unit> {
        val feed = feed("sized")
        val body = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(guide(2_000).toByteArray()) } }.toByteArray()
        answers["/sized"] = { held(body, body.size / 2, mapOf("Content-Encoding" to "gzip", "Content-Length" to "${body.size}")) }
        updates.start(feed.id)
        eventually("half of it") { (state.downloading?.progress?.fraction ?: 0f) > 0.45f }
        assertThat(state.downloading!!.progress.fraction).isLessThan(0.55f)
        release.countDown()
        eventually("all of it") { state.idle() }
        assertThat(saved(feed).programmeCount).isEqualTo(2_000)
    }

    @Test
    fun `progress is the programmes so far when the server doesn't say`() = runBlocking<Unit> {
        val feed = feed("endless")
        val body = guide(2_000).toByteArray()
        answers["/endless"] = { held(body, body.size * 3 / 4) }
        updates.start(feed.id)
        eventually("some programmes") { (state.downloading?.progress?.programmes ?: 0) >= 1_000 }
        assertThat(state.downloading!!.progress.fraction).isNull()
        release.countDown()
        eventually("all of it") { state.idle() }
        assertThat(saved(feed).programmeCount).isEqualTo(2_000)
    }

    @Test
    fun `a guide removed during its download leaves nothing behind`() = runBlocking<Unit> {
        val feed = feed("removed")
        val body = guide(2_000).toByteArray()
        answers["/removed"] = { held(body, body.size * 3 / 4) }
        updates.start(feed.id)
        eventually("some programmes") { listings(feed) >= 1_000 }
        updates.remove(feed)
        eventually("the end of it") { state.idle() }
        assertThat(feeds.byId(feed.id)).isNull()
        assertThat(listings(feed)).isEqualTo(0)
    }

    @Test
    fun `an update carries on when whoever asked for it has gone`() = runBlocking<Unit> {
        val feed = feed("kept", recent = false)
        hold("kept")
        val page = async(Dispatchers.Default) { updates.updateAll(now) }
        eventually("the download") { "kept" in downloaded }
        page.cancelAndJoin()
        assertThat(state.downloading?.feedId).isEqualTo(feed.id)
        release.countDown()
        eventually("all of it") { saved(feed).programmeCount == 3 }
    }

    @Test
    fun `a provider removed while its guide downloads leaves nothing behind`() = runBlocking<Unit> {
        val body = guide(2_000).toByteArray()
        answers["/provider"] = { held(body, body.size * 3 / 4) }
        val source = graph.database.sources().insert(Source(name = "P", kind = SourceKind.M3U, url = "http://127.0.0.1:1/list"))
        val feed = feed("provider").copy(providerSourceId = source).also { feeds.update(it) }
        updates.start(feed.id)
        eventually("some programmes") { listings(feed) >= 1_000 }
        graph.catalogRepository.deleteSource(source)
        release.countDown()
        eventually("the end of it") { state.idle() }
        assertThat(feeds.byId(feed.id)).isNull()
        assertThat(listings(feed)).isEqualTo(0)
        assertThat(graph.database.epgAliases().all()).isEmpty()
    }

    @Test
    fun `a guide whose row goes away during its download leaves nothing behind`() = runBlocking<Unit> {
        val feed = feed("gone")
        hold("gone")
        updates.start(feed.id)
        eventually("the download") { "gone" in downloaded }
        // As when Update is pressed while the guide is being removed already.
        graph.epgRepository.removeFeed(feed)
        release.countDown()
        eventually("the end of it") { state.idle() }
        assertThat(listings(feed)).isEqualTo(0)
        assertThat(graph.database.epgAliases().all()).isEmpty()
    }

    @Test
    fun `a guide that fails and then works in the same round has not failed`() = runBlocking<Unit> {
        val (flaky, slow) = listOf(feed("flaky"), feed("slow"))
        answers["/flaky"] = { Response(503, "") }
        hold("slow")
        updates.start(flaky.id)
        updates.start(slow.id)
        eventually("the second download") { "slow" in downloaded }
        answers.remove("/flaky")
        updates.start(flaky.id)
        assertThat(state.position to state.total).isEqualTo(1 to 2)
        release.countDown()
        eventually("the end of it") { state.idle() }
        assertThat(saved(flaky).lastFailed).isFalse()
    }

    @Test
    fun `a switch during a round shows its own count of channels`() = runBlocking<Unit> {
        val (slow, other) = listOf(feed("slow"), feed("other"))
        val source = graph.database.sources().insert(Source(name = "P", kind = SourceKind.M3U, url = "http://127.0.0.1:1/list"))
        harbourOne(source)
        updates.start(other.id)
        eventually("a match") { state.idle() && state.result?.matched == 1 }
        hold("slow")
        updates.start(slow.id)
        eventually("the download") { "slow" in downloaded }
        updates.switch(other, enabled = false)
        assertThat(state.downloading?.feedId).isEqualTo(slow.id)
        assertThat(state.result?.matched).isEqualTo(0)
    }

    @Test
    fun `when a provider is removed, the channels of another look for a guide again`() = runBlocking<Unit> {
        val sources = graph.database.sources()
        val leaving = sources.insert(Source(name = "A", kind = SourceKind.M3U, url = "http://127.0.0.1:1/a"))
        val staying = sources.insert(Source(name = "B", kind = SourceKind.M3U, url = "http://127.0.0.1:1/b"))
        harbourOne(staying)
        val feed = feed("provider").copy(providerSourceId = leaving).also { feeds.update(it) }
        updates.start(feed.id)
        eventually("a match") { state.idle() && state.result?.matched == 1 }
        graph.catalogRepository.deleteSource(leaving)
        eventually("no match") { state.result?.matched == 0 }
        assertThat(graph.database.channels().bySourceStream(staying, "1")!!.matchedEpgId).isNull()
    }
}
