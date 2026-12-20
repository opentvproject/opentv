/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.EpgFeed
import app.opentv.data.parser.GuideAddresses
import app.opentv.data.model.Programme
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.EpgRepository
import com.google.common.truth.Truth.assertThat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A provider that moves its schedule between two refreshes.
 *
 * Programmes are keyed by channel and start time, so a programme moved from 20:00 to 20:05
 * used to leave its 20:00 row behind: the guide showed both, overlapping, until they expired.
 * A refresh now removes the rows the new guide replaces, and only those.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class GuideRetimeTest {

    private lateinit var db: OpenTvDatabase
    private lateinit var repo: EpgRepository

    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private val hour = 60 * min

    /** What the provider serves on the next download. */
    @Volatile private var guide = ""

    /** Per-path answers, for a feed that names several guides; anything else gets [guide]. */
    private val byPath = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val xmltvTime = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    private fun programme(channel: String, start: Long, end: Long, title: String) =
        """<programme start="${xmltvTime.format(Date(start))}" stop="${xmltvTime.format(Date(end))}" channel="$channel"><title>$title</title></programme>"""

    private fun guideOf(vararg programmes: String) =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tv>\n" +
            "<channel id=\"one\"><display-name>One</display-name></channel>\n" +
            "<channel id=\"two\"><display-name>Two</display-name></channel>\n" +
            programmes.joinToString("\n") + "\n</tv>\n"

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenTvDatabase::class.java,
        ).allowMainThreadQueries().build()
        val http = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .code(if (byPath.isEmpty() || byPath.containsKey(chain.request().url.encodedPath)) 200 else 404)
                        .body((byPath[chain.request().url.encodedPath] ?: guide).toResponseBody("application/xml".toMediaType()))
                        .build()
                },
            )
            .build()
        repo = EpgRepository(
            programmeDao = db.programmes(),
            feedDao = db.epgFeeds(),
            aliasDao = db.epgAliases(),
            channelDao = db.channels(),
            sourceDao = db.sources(),
            api = XtreamApi(http),
            http = http,
            settings = AppSettings.get(ApplicationProvider.getApplicationContext()),
        )
        runBlocking { db.epgFeeds().insert(EpgFeed(name = "Lab", url = "http://lab/guide.xml", enabled = true)) }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun rows(channel: String): List<Programme> =
        db.programmes().observeWindow(0, Long.MAX_VALUE).first()
            .filter { it.epgChannelId == channel }
            .sortedBy { it.startUtcMillis }

    @Test
    fun `a programme moved by five minutes leaves no copy behind`() = runBlocking<Unit> {
        guide = guideOf(
            programme("one", now, now + hour, "News"),
            programme("one", now + hour, now + 2 * hour, "Film"),
        )
        repo.syncAll(now, force = true)

        guide = guideOf(
            programme("one", now, now + hour + 5 * min, "News"),
            programme("one", now + hour + 5 * min, now + 2 * hour, "Film"),
        )
        repo.syncAll(now + 10 * min, force = true)

        val one = rows("one")
        assertThat(one.map { it.title }).containsExactly("News", "Film").inOrder()
        assertThat(one[1].startUtcMillis).isEqualTo(now + hour + 5 * min)
        // News kept its start, so it is the same row rewritten: its new end must have landed.
        assertThat(one[0].endUtcMillis).isEqualTo(now + hour + 5 * min)
    }

    @Test
    fun `a corrected title replaces the old one`() = runBlocking<Unit> {
        guide = guideOf(programme("one", now, now + hour, "To be announced"))
        repo.syncAll(now, force = true)
        guide = guideOf(programme("one", now, now + hour, "Match of the Day"))
        repo.syncAll(now + min, force = true)

        assertThat(rows("one").map { it.title }).containsExactly("Match of the Day")
    }

    @Test
    fun `history before the new guide and channels it left out are kept`() = runBlocking<Unit> {
        guide = guideOf(
            programme("one", now - 3 * hour, now - 2 * hour, "Earlier"),
            programme("one", now, now + hour, "News"),
            programme("two", now, now + hour, "Cartoons"),
        )
        repo.syncAll(now, force = true)

        // The next download starts at "now" and has nothing for channel two this time.
        guide = guideOf(programme("one", now, now + hour, "News"))
        repo.syncAll(now + min, force = true)

        assertThat(rows("one").map { it.title }).containsExactly("Earlier", "News").inOrder()
        assertThat(rows("two").map { it.title }).containsExactly("Cartoons")
    }

    @Test
    fun `a dropped programme inside the new guide goes`() = runBlocking<Unit> {
        guide = guideOf(
            programme("one", now, now + hour, "News"),
            programme("one", now + hour, now + 2 * hour, "Cancelled"),
            programme("one", now + 2 * hour, now + 3 * hour, "Late film"),
        )
        repo.syncAll(now, force = true)
        guide = guideOf(
            programme("one", now, now + hour, "News"),
            programme("one", now + 2 * hour, now + 3 * hour, "Late film"),
        )
        repo.syncAll(now + min, force = true)

        assertThat(rows("one").map { it.title }).containsExactly("News", "Late film").inOrder()
    }

    @Test
    fun `a download that fails part way removes nothing`() = runBlocking<Unit> {
        guide = guideOf(
            programme("one", now, now + hour, "News"),
            programme("one", now + hour, now + 2 * hour, "Film"),
        )
        repo.syncAll(now, force = true)
        guide = """<?xml version="1.0"?><tv><programme start="${xmltvTime.format(Date(now + 5 * min))}" channel="one"><title>Half"""
        repo.syncAll(now + min, force = true)

        assertThat(rows("one").map { it.title }).containsAtLeast("News", "Film")
    }

    @Test
    fun `a feed naming two guides reads both (#115)`() = runBlocking<Unit> {
        db.epgFeeds().insert(
            EpgFeed(name = "Two", url = "http://lab/epg-a.xml,http://lab/epg-b.xml", enabled = true),
        )
        db.epgFeeds().all().filter { it.name == "Lab" }.forEach { db.epgFeeds().setEnabled(it.id, false) }
        byPath["/epg-a.xml"] = guideOf(programme("one", now, now + hour, "From A"))
        byPath["/epg-b.xml"] = guideOf(programme("two", now, now + hour, "From B"))

        val summary = repo.syncAll(now, force = true)

        assertThat(summary.feedsFailed).isEqualTo(0)
        assertThat(rows("one").map { it.title }).containsExactly("From A")
        assertThat(rows("two").map { it.title }).containsExactly("From B")
    }

    @Test
    fun `guide address lists are split only where a new link starts`() {
        assertThat(GuideAddresses.split("https://a.invalid/e1.xml.xz,https://b.invalid/e2.xml.xz"))
            .containsExactly("https://a.invalid/e1.xml.xz", "https://b.invalid/e2.xml.xz").inOrder()
        assertThat(GuideAddresses.split(" http://a.invalid/x.xml , http://b.invalid/y.xml "))
            .containsExactly("http://a.invalid/x.xml", "http://b.invalid/y.xml").inOrder()
        assertThat(GuideAddresses.split("http://a.invalid/x.php?ids=1,2,3"))
            .containsExactly("http://a.invalid/x.php?ids=1,2,3")
        assertThat(GuideAddresses.split("")).isEmpty()
        assertThat(GuideAddresses.split(null)).isEmpty()
    }
}
