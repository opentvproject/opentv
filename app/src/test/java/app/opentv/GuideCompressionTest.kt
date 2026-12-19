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
import app.opentv.data.parser.GuideCompression
import app.opentv.data.parser.GuideCompression.Format
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.EpgRepository
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

/**
 * Compressed XMLTV guides (#115): gzip, xz and zip, recognised by their first bytes.
 *
 * The `.xz` fixtures were made with Python's `lzma` module from `fixtures/epg.xml`;
 * `epg_huge_dict.xml.xz` declares a 192 MiB dictionary, which is over the decoder's limit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class GuideCompressionTest {

    private fun fixture(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("fixtures/$name")!!.use { it.readBytes() }

    private val xml by lazy { fixture("epg.xml") }

    private fun unpack(bytes: ByteArray): ByteArray =
        GuideCompression.open(ByteArrayInputStream(bytes)).use { it.readBytes() }

    private fun gzip(bytes: ByteArray) = ByteArrayOutputStream().also { out ->
        GZIPOutputStream(out).use { it.write(bytes) }
    }.toByteArray()

    private fun xz(bytes: ByteArray) = ByteArrayOutputStream().also { out ->
        XZOutputStream(out, LZMA2Options(1)).use { it.write(bytes) }
    }.toByteArray()

    // ---- Sniffing --------------------------------------------------------------------------

    @Test
    fun `magic bytes decide the format`() {
        assertThat(GuideCompression.sniff(byteArrayOf(0x1F, 0x8B.toByte(), 8))).isEqualTo(Format.GZIP)
        assertThat(GuideCompression.sniff(byteArrayOf(0xFD.toByte(), 0x37, 0x7A, 0x58, 0x5A, 0x00)))
            .isEqualTo(Format.XZ)
        assertThat(GuideCompression.sniff(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0))).isEqualTo(Format.ZIP)
        assertThat(GuideCompression.sniff("<?xml ".toByteArray())).isEqualTo(Format.PLAIN)
    }

    @Test
    fun `a short or truncated header is plain, not a crash`() {
        assertThat(GuideCompression.sniff(ByteArray(0))).isEqualTo(Format.PLAIN)
        // The first five bytes of the xz magic are not enough.
        assertThat(GuideCompression.sniff(byteArrayOf(0xFD.toByte(), 0x37, 0x7A, 0x58, 0x5A)))
            .isEqualTo(Format.PLAIN)
        assertThat(unpack(ByteArray(0))).isEmpty()
        assertThat(unpack("<tv".toByteArray())).isEqualTo("<tv".toByteArray())
    }

    // ---- Decoding --------------------------------------------------------------------------

    @Test
    fun `plain XML passes through untouched`() {
        assertThat(unpack(xml)).isEqualTo(xml)
    }

    @Test
    fun `gzip still works`() {
        assertThat(unpack(gzip(xml))).isEqualTo(xml)
    }

    @Test
    fun `an xz guide made by another tool decodes`() {
        val packed = fixture("epg.xml.xz")
        assertThat(GuideCompression.sniff(packed)).isEqualTo(Format.XZ)
        assertThat(unpack(packed)).isEqualTo(xml)
    }

    @Test
    fun `concatenated xz streams decode as one guide`() {
        assertThat(unpack(xz(xml) + xz(xml))).isEqualTo(xml + xml)
    }

    @Test
    fun `a large xz guide streams through`() {
        // ~6 MB of XML; read in small chunks to make sure nothing depends on one big read.
        val big = buildString {
            append("<tv>")
            repeat(40_000) { append("<programme channel=\"c$it\"><title>Show $it</title></programme>\n") }
            append("</tv>")
        }.toByteArray()
        val out = ByteArrayOutputStream()
        GuideCompression.open(ByteArrayInputStream(xz(big))).use { input ->
            val buf = ByteArray(1000)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
        }
        assertThat(out.toByteArray()).isEqualTo(big)
    }

    @Test
    fun `a corrupt xz guide fails with an IOException`() {
        val packed = fixture("epg.xml.xz").copyOf()
        packed[packed.size / 2] = (packed[packed.size / 2].toInt() xor 0xFF).toByte()
        assertThrows(IOException::class.java) { unpack(packed) }
    }

    @Test
    fun `an xz guide wanting too much memory is refused with a reason`() {
        val e = assertThrows(IOException::class.java) { unpack(fixture("epg_huge_dict.xml.xz")) }
        assertThat(e.message).contains(".xz guide needs")
    }

    @Test
    fun `a zip holding one guide decodes`() {
        val zipped = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("folder/"))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("folder/guide.xml"))
                zip.write(xml)
                zip.closeEntry()
            }
        }.toByteArray()
        assertThat(unpack(zipped)).isEqualTo(xml)
    }

    // ---- Through the repository -------------------------------------------------------------

    private lateinit var db: OpenTvDatabase
    private var body: ByteArray = ByteArray(0)

    // The fixture's programmes run 00:00–02:00 UTC on 20 Oct 2026.
    private val now = 1_792_458_000_000L

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenTvDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun repo(): EpgRepository {
        // Served as octet-stream from a URL with no extension: only the bytes say it is xz.
        val http = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                },
            )
            .build()
        return EpgRepository(
            programmeDao = db.programmes(),
            feedDao = db.epgFeeds(),
            aliasDao = db.epgAliases(),
            channelDao = db.channels(),
            sourceDao = db.sources(),
            api = XtreamApi(http),
            http = http,
            settings = AppSettings.get(ApplicationProvider.getApplicationContext()),
        )
    }

    private suspend fun addFeed(): EpgFeed {
        db.epgFeeds().insert(EpgFeed(name = "Lab", url = "http://lab.invalid/guide", enabled = true))
        return db.epgFeeds().all().first { it.name == "Lab" }
    }

    @Test
    fun `an xz feed syncs into the guide`() = runBlocking<Unit> {
        body = fixture("epg.xml.xz")
        addFeed()

        val summary = repo().syncAll(now, force = true)

        assertThat(summary.feedsSucceeded).isEqualTo(1)
        val titles = db.programmes().observeWindow(0, Long.MAX_VALUE).first().map { it.title }
        assertThat(titles).containsExactly("Programa Gravado", "Outro Programa")
    }

    @Test
    fun `an xz feed over the memory limit fails and says why`() = runBlocking<Unit> {
        body = fixture("epg_huge_dict.xml.xz")
        val feed = addFeed()

        val summary = repo().syncAll(now, force = true)

        assertThat(summary.feedsFailed).isEqualTo(1)
        val after = db.epgFeeds().all().first { it.id == feed.id }
        assertThat(after.lastResult).contains(".xz guide needs")
    }
}
