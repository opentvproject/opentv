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
import app.opentv.data.db.ImportProgrammeDao
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.db.ProgrammeDao
import app.opentv.data.model.Channel
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Programme
import app.opentv.data.parser.XmltvParser
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.EpgRepository
import com.google.common.truth.Truth.assertThat
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.BufferedSource
import okio.buffer
import okio.source
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A big provider's guide goes in without ever being held whole (0.15.2).
 *
 * The guide is generated as it is read — it never exists as one string in the test either — so
 * these show the parser hands programmes out while most of the document is still unread, and
 * the import writes them in bounded batches instead of collecting them first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class LargeGuideImportTest {

    private val now = 1_800_000_000_000L
    private val channels = 2_000
    private val perChannel = 40

    /** An XMLTV document produced a channel at a time, as a slow download would arrive. */
    private class GeneratedGuide(
        private val channels: Int,
        private val perChannel: Int,
        private val startMillis: Long,
    ) : InputStream() {
        var bytesServed = 0L
            private set
        private val fmt = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        private var part = 0 // 0 = header, 1..channels = aliases, then programmes per channel, then footer
        private var chunk = ByteArray(0)
        private var pos = 0

        private fun nextChunk(): Boolean {
            val text = when {
                part == 0 -> "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tv>\n"
                part <= channels -> "<channel id=\"ch${part - 1}\"><display-name>Channel ${part - 1}</display-name></channel>\n"
                part <= 2 * channels -> buildString {
                    val c = part - channels - 1
                    for (k in 0 until perChannel) {
                        val start = startMillis + k * 30 * 60_000L
                        append("<programme start=\"${fmt.format(Date(start))}\" stop=\"${fmt.format(Date(start + 30 * 60_000L))}\" channel=\"ch$c\">")
                        append("<title>Show $k on $c</title><desc>A fictional programme with a description long enough to matter.</desc></programme>\n")
                    }
                }
                part == 2 * channels + 1 -> "</tv>\n"
                else -> return false
            }
            part++
            chunk = text.toByteArray()
            pos = 0
            return true
        }

        override fun read(): Int {
            if (pos >= chunk.size && !nextChunk()) return -1
            bytesServed++
            return chunk[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (pos >= chunk.size && !nextChunk()) return -1
            val n = minOf(len, chunk.size - pos)
            System.arraycopy(chunk, pos, b, off, n)
            pos += n
            bytesServed += n
            return n
        }
    }

    private lateinit var db: OpenTvDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `successive timestamps keep their own precision and offset`() = runBlocking<Unit> {
        val guide = """
            <tv>
              <programme channel="one" start="20260101235742 -0530" stop="20260102083000 +0200"/>
              <programme channel="one" start="bad" stop="20260217141259"/>
              <programme channel="two" start="20260218" stop="2026021801"/>
              <programme channel="two" start="202602180115 +0000"/>
            </tv>
        """.trimIndent()
        val times = mutableListOf<Pair<Long, Long>>()
        val stats = XmltvParser.parse(guide.byteInputStream(), feedId = 1L) {
            times.add(it.startUtcMillis to it.endUtcMillis)
        }
        fun utc(value: String) = XmltvParser.parseXmltvTime(value)!!
        assertThat(stats.programmeCount).isEqualTo(3)
        assertThat(times).containsExactly(
            utc("20260102052742") to utc("20260102063000"),
            utc("20260218000000") to utc("20260218010000"),
            utc("20260218011500") to utc("20260218014500"),
        ).inOrder()
    }

    @Test
    fun `the parser hands programmes out long before the guide has been read`() = runBlocking {
        val guide = GeneratedGuide(channels, perChannel, now)
        var servedAtFirst = -1L
        var count = 0
        val stats = XmltvParser.parse(guide, feedId = 1L) { _ ->
            if (count == 0) servedAtFirst = guide.bytesServed
            count++
        }
        assertThat(stats.programmeCount).isEqualTo(channels * perChannel)
        assertThat(count).isEqualTo(channels * perChannel)
        // The whole document is several megabytes; the first programme comes out of the first
        // few kilobytes past the channel list.
        assertThat(guide.bytesServed).isGreaterThan(10_000_000L)
        assertThat(servedAtFirst).isLessThan(guide.bytesServed / 20)
    }

    /** A client whose every request is answered by streaming [guide]. */
    private fun serving(guide: GeneratedGuide): OkHttpClient {
        val body = object : ResponseBody() {
            override fun contentType(): MediaType = "application/xml".toMediaType()
            override fun contentLength(): Long = -1
            private val source = guide.source().buffer()
            override fun source(): BufferedSource = source
        }
        return OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK").body(body).build()
                },
            )
            .build()
    }

    private fun repo(http: OkHttpClient, programmeDao: ProgrammeDao = db.programmes()) = EpgRepository(
        programmeDao = programmeDao,
        feedDao = db.epgFeeds(),
        aliasDao = db.epgAliases(),
        channelDao = db.channels(),
        sourceDao = db.sources(),
        api = XtreamApi(http),
        http = http,
        settings = AppSettings.get(ApplicationProvider.getApplicationContext()),
    )

    @Test
    fun `a large guide is written in bounded batches as it downloads`() = runBlocking {
        val guide = GeneratedGuide(channels, perChannel, now)
        val http = serving(guide)

        val real = ImportProgrammeDao(db)
        var batches = 0
        var largestBatch = 0
        var written = 0
        val servedAtBatch = mutableListOf<Long>()
        val counting = object : ProgrammeDao by real {
            override suspend fun upsertAll(programmes: List<Programme>) {
                batches++
                largestBatch = maxOf(largestBatch, programmes.size)
                written += programmes.size
                servedAtBatch += guide.bytesServed
                real.upsertAll(programmes)
            }
        }
        val repo = repo(http, counting)
        db.epgFeeds().insert(EpgFeed(name = "Big", url = "http://lab/big.xml", enabled = true))
        // Only this feed: the built-ins stay off, as on a new install.
        val summary = repo.syncAll(now, force = true)

        assertThat(summary.feedsSucceeded).isAtLeast(1)
        assertThat(written).isEqualTo(channels * perChannel)
        assertThat(db.programmes().countForFeed(db.epgFeeds().all().first { it.name == "Big" }.id))
            .isEqualTo(channels * perChannel)
        assertThat(largestBatch).isAtMost(EpgRepository.BATCH_SIZE)
        assertThat(batches).isAtLeast(channels * perChannel / EpgRepository.BATCH_SIZE)
        // Written as it arrives: the first batch lands while almost all of the guide is unread.
        assertThat(servedAtBatch.first()).isLessThan(guide.bytesServed / 20)
    }

    @Test
    fun `every channel of a big line-up is matched, in batches`() = runBlocking {
        val lineUp = 1_200 // more than one batch of matcher updates
        db.channels().upsertAll(
            (0 until lineUp).map { i ->
                Channel(
                    sourceId = 1L,
                    streamId = "s$i",
                    name = "Channel $i",
                    categoryId = null,
                    logoUrl = null,
                    epgChannelId = null,
                    number = null,
                    streamUrl = "http://panel/live/s$i.ts",
                )
            },
        )
        db.epgFeeds().insert(EpgFeed(name = "Big", url = "http://lab/big.xml", enabled = true))

        val summary = repo(serving(GeneratedGuide(lineUp, 2, now))).syncAll(now, force = true)

        assertThat(summary.channelsTotal).isEqualTo(lineUp)
        val stored = db.channels().allForMatching()
        val matched = stored.filter { it.matchedEpgId != null }
        // Every match the matcher made was written, across more than one batch of updates. (A
        // couple of "Channel N" names normalise to a broadcaster's name; that is the matcher's
        // business, not this test's.)
        assertThat(matched.size).isEqualTo(summary.channelsMatched)
        assertThat(matched.size).isGreaterThan(EpgRepository.BATCH_SIZE * 2)
        matched.forEach { channel ->
            assertThat(channel.matchedEpgId).isEqualTo("ch" + channel.name.removePrefix("Channel "))
        }
        assertThat(stored.first { it.name == "Channel 1199" }.matchedEpgId).isEqualTo("ch1199")
    }
}
