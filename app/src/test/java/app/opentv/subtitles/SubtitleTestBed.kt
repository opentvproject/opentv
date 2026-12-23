/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Request
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.testing.TestCatalog
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.rules.ExternalResource

/**
 * Three films and an episode, and a pretend OpenSubtitles to find subtitles for them. The films:
 * 1 is Nosferatu with its public number, 2 The Kid (1921) and 3 The General without. 5 is Harbour Lights S1E3.
 */
class SubtitleTestBed : ExternalResource() {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    val settings = AppSettings.get(context)
    private val db = Room.inMemoryDatabaseBuilder(context, OpenTvDatabase::class.java).allowMainThreadQueries().build()
    val catalog = TestCatalog(db, settings)

    /** What there is to be found (see [entry]), by the parameters it is found with. */
    @Volatile var found: (Map<String, String>) -> List<String> = { emptyList() }
    @Volatile var leftToday = 5
    @Volatile var refuseTokens = false
    @Volatile var unreachable = false
    val server = FakeHttpServer { answer(it) }
    private val client = OpenSubtitlesClient(
        OkHttpClient.Builder().addInterceptor { if (unreachable) throw IOException("no internet") else it.proceed(it.request()) }.build(),
        OpenSubtitlesConfig("key", "${server.url}/".toHttpUrl()),
    ) { }
    val account = SubtitleAccount(context, client)
    val folder = File(context.filesDir, "subtitles")
    val subtitles = Subtitles(catalog.repository, SubtitleShelf(folder), settings, client, account)

    val downloads get() = server.requests.count { it.path == "/download" }

    fun entry(id: Int, title: String = "The Kid", year: Int = 1921, downloads: Int = 10, more: String = "") =
        """{"attributes":{"language":"en","download_count":$downloads,"release":"r$id"$more,
        "feature_details":{"title":"$title","year":$year},"files":[{"file_id":$id}]}}"""

    private fun answer(request: Request): Response = when {
        refuseTokens && request.headers["authorization"] != null -> Response(401, """{"message":"invalid token"}""")
        request.path == "/login" -> Response(200, """{"token":"t"}""")
        request.path == "/subtitles" -> Response(200, """{"data":[${found(request.query).joinToString()}]}""")
        request.path == "/download" -> if (leftToday-- > 0) {
            val id = request.body.filter { it.isDigit() }
            Response(200, """{"link":"http://${request.headers["host"]}/file/$id","remaining":$leftToday}""")
        } else {
            Response(406, """{"remaining":-1,"message":"used up"}""")
        }
        else -> Response(200, "1\n00:00:01,000 --> 00:00:02,000\nNumber ${request.path.substringAfterLast('/')}\n", "text/plain")
    }

    override fun before() = runBlocking<Unit> {
        val source = db.sources().insert(Source(name = "Mine", kind = SourceKind.M3U, url = "http://x/list.m3u"))
        fun film(id: Long, name: String, year: Int?, imdbId: String? = null) = Movie(
            id = id, sourceId = source, streamId = "$id", name = name, categoryId = null, posterUrl = null, rating = null, year = year,
            plot = null, durationSeconds = null, containerExtension = null, streamUrl = "http://x/$id.mp4", imdbId = imdbId,
        )
        db.movies().upsertAll(
            listOf(film(1, "EN | Nosferatu (1922) 4K", null, imdbId = "tt0013442"), film(2, "The Kid", 1921), film(3, "The General", null)),
        )
        db.series().upsertAll(
            listOf(
                Series(
                    id = 1, sourceId = source, seriesId = "9", name = "Harbour Lights", categoryId = null, posterUrl = null,
                    rating = null, year = 2011, plot = null, tmdbId = "1399",
                ),
            ),
        )
        db.episodes().upsertAll(
            listOf(
                Episode(
                    id = 5, sourceId = source, seriesId = "9", episodeId = "95", season = 1, episodeNumber = 3, title = "Fog Warning",
                    plot = null, durationSeconds = null, stillUrl = null, streamUrl = "http://x/95.mp4",
                ),
            ),
        )
        settings.setSubtitleLanguage("en")
        settings.setSubtitlesForHardOfHearing(false)
    }

    override fun after() {
        server.close()
        catalog.close()
        db.close()
        folder.deleteRecursively()
        context.getSharedPreferences(SubtitleAccount.FILE, 0).edit().clear().commit()
    }
}
