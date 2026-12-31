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
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.ROWS_AT_A_TIME
import app.opentv.data.repo.CatalogRepository
import app.opentv.data.repo.VodFailure
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Films and series go into the database while the rest of the list is still on its way (#236). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TitlesStoredInPartsTest {

    private lateinit var db: OpenTvDatabase
    private lateinit var catalog: TestCatalog

    /** What the panel answers to an action, or to one for a category: "get_vod_streams/5". Null hangs up. */
    private val answers = HashMap<String, () -> String?>()
    private val asked = ArrayList<String>()

    /** Lists that break off before their last [BREAKS_BEFORE] letters. */
    private val breaking = HashSet<String>()

    private val source = Source(
        id = 7, name = "Panel", kind = SourceKind.XTREAM, url = "http://panel.example", username = "user", password = "pass",
    )

    @Before
    fun setUp() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, OpenTvDatabase::class.java).allowMainThreadQueries().build()
        db.sources().insert(source)
        val http = OkHttpClient.Builder().addInterceptor(
            Interceptor { chain ->
                val url = chain.request().url
                val what = listOfNotNull(url.queryParameter("action"), url.queryParameter("category_id")).joinToString("/")
                synchronized(asked) { asked += what }
                val text = answers[what]?.invoke() ?: if (what in answers) throw IOException("reset") else "[]"
                val whole = Buffer().writeUtf8(text)
                val left = if (what in breaking) whole.size - BREAKS_BEFORE else Long.MAX_VALUE
                val body = object : ForwardingSource(whole) {
                    private var gone = 0L
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (gone >= left) throw IOException("reset")
                        return super.read(sink, minOf(byteCount, left - gone)).also { gone += it }
                    }
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("-")
                    .body(body.buffer().asResponseBody()).build()
            },
        ).build()
        catalog = TestCatalog(db, AppSettings.get(context), http)
    }

    @After
    fun tearDown() {
        catalog.close()
        db.close()
    }

    private fun film(id: Int, name: String = "Film $id", category: String? = "1") =
        """{"stream_id":$id,"name":"$name","container_extension":"mkv"${category?.let { ",\"category_id\":\"$it\"" }.orEmpty()}}"""

    private fun list(rows: List<String>) = rows.joinToString(",", "[", "]")

    private fun categories(vararg ids: String) = list(ids.map { """{"category_id":"$it","category_name":"Category $it"}""" })

    private suspend fun films() = db.movies().all().associateBy { it.streamId }

    private suspend fun sync() = checkNotNull(catalog.repository.syncVod(source, nowUtcMillis = 1))

    @Test
    fun `the films are stored before the series are asked for`() = runBlocking<Unit> {
        answers["get_vod_streams"] = { list((1..ROWS_AT_A_TIME + 300).map { film(it) }) }
        var storedByThen = -1
        answers["get_series"] = {
            storedByThen = runBlocking { db.movies().count() }
            """[{"series_id":1,"name":"Harbour Lights"}]"""
        }
        val report = sync()
        assertThat(report.movies).isNull()
        assertThat(report.series).isNull()
        assertThat(storedByThen).isEqualTo(ROWS_AT_A_TIME + 300)
        assertThat(db.series().all().map { it.name }).containsExactly("Harbour Lights")
    }

    /** What hiding a language comes to is remembered for as long as the names are the same. */
    @Test
    fun `a refresh that brings nothing but another name counts where a language is hidden`() = runBlocking<Unit> {
        val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
        answers[""] = { """{"user_info":{"auth":1,"status":"Active"}}""" }
        fun bring(language: String) {
            for (kind in listOf("live", "vod", "series")) answers["get_${kind}_categories"] = { categories("1") }
            answers["get_live_streams"] = { list(listOf("""{"stream_id":1,"name":"$language| Harbour","category_id":"1"}""")) }
            answers["get_vod_streams"] = { list(listOf(film(1, "$language - Harbour"))) }
            answers["get_series"] = { """[{"series_id":1,"name":"$language - Harbour Lights","category_id":"1"}]""" }
        }
        bring("FR")
        assertThat(catalog.repository.sync(source, 1)).isInstanceOf(CatalogRepository.SyncResult.Success::class.java)
        settings.setLanguageHidden("fr", true)
        val emptied = StreamKind.entries.map { catalog.repository.observeEmptiedCategories(it).produceIn(this) }
        try {
            for (keys in emptied) assertThat(withTimeout(20_000) { keys.receive() }).containsExactly("7|1")
            bring("UK")
            catalog.repository.sync(source, 2)
            for (keys in emptied) assertThat(withTimeout(20_000) { keys.receive() }).isEmpty()
        } finally {
            emptied.forEach { it.cancel() }
            settings.setLanguageHidden("fr", false)
            settings.guideCache.edit().clear().commit()
        }
    }

    @Test
    fun `a film that is listed twice is stored the way it was listed first, however far apart`() = runBlocking<Unit> {
        answers["get_vod_streams"] = { list((1..ROWS_AT_A_TIME + 500).map { film(it) } + film(3, "Another name") + film(ROWS_AT_A_TIME + 400, "Another name")) }
        repeat(2) {
            sync()
            assertThat(films()).hasSize(ROWS_AT_A_TIME + 500)
            assertThat(films().getValue("3").name).isEqualTo("Film 3")
            assertThat(films().getValue("${ROWS_AT_A_TIME + 400}").name).isEqualTo("Film ${ROWS_AT_A_TIME + 400}")
        }
    }

    @Test
    fun `where the list breaks off, the categories bring the rest`() = runBlocking<Unit> {
        answers["get_vod_categories"] = { categories("1", "2") }
        val last = ROWS_AT_A_TIME + 1_000
        answers["get_vod_streams"] = { list((1..last).map { film(it) }) }
        breaking += "get_vod_streams"
        // By category, a panel says less about a title, or calls it something else.
        answers["get_vod_streams/1"] = { list((1..2_000).map { film(it, "By category $it", category = null) }) }
        answers["get_vod_streams/2"] = { list((1_900..last).map { film(it, "By category $it", category = null) }) }

        assertThat(sync().movies).isNull()

        val films = films()
        assertThat(films).hasSize(last)
        assertThat(films.getValue("1").name).isEqualTo("Film 1")
        assertThat(films.getValue("$last").name).isEqualTo("By category $last")
        assertThat(films.getValue("$last").categoryId).isEqualTo("2")
        assertThat(asked).containsAtLeast("get_vod_streams", "get_vod_streams/1", "get_vod_streams/2")
    }

    @Test
    fun `where nothing brings the rest, what came stays and the failure is told`() = runBlocking<Unit> {
        answers["get_vod_streams"] = { list((1..ROWS_AT_A_TIME + 1_000).map { film(it) }) }
        breaking += "get_vod_streams"
        val report = sync()
        assertThat(report.movies?.kind).isEqualTo(VodFailure.Kind.NETWORK)
        assertThat(report.canStampFresh).isFalse()
        assertThat(films()).hasSize(ROWS_AT_A_TIME)
        assertThat(films()).containsKey("1")
    }

    @Test
    fun `films that are here already survive a refresh that brings none`() = runBlocking<Unit> {
        answers["get_vod_categories"] = { categories("1") }
        answers["get_vod_streams"] = { list(listOf(film(1), film(2))) }
        sync()
        db.movies().setFavourite(films().getValue("2").id, true)

        answers["get_vod_streams"] = { null }
        answers["get_vod_streams/1"] = { null }
        assertThat(sync().movies?.kind).isEqualTo(VodFailure.Kind.NETWORK)

        assertThat(films().keys).containsExactly("1", "2")
        assertThat(films().getValue("2").favourite).isTrue()
        assertThat(db.categories().allByKind(StreamKind.MOVIE).map { it.name }).containsExactly("Category 1")
    }

    private companion object {
        const val BREAKS_BEFORE = 5_000L
    }
}
