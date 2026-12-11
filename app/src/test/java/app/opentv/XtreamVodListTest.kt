/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.XtreamApi
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The movie and series lists in the shapes panels actually send (#36, #9).
 *
 * Each body here is the shape of a real panel's answer, trimmed to two rows. The point of
 * every test is the same: a list the panel did send must not be read as "no movies", and a
 * refusal must not be read as an empty list either.
 */
class XtreamVodListTest {

    private var body: String = "[]"
    /** What player_api.php answers with. */
    private var code = 200
    /** What the bare address answers with, for the 404 probe. */
    private var rootCode = 200
    private val requested = mutableListOf<String>()

    private val http = OkHttpClient.Builder()
        .addInterceptor(
            Interceptor { chain ->
                val url = chain.request().url
                requested += url.toString()
                val isApi = url.encodedPath.endsWith("/player_api.php")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(if (isApi) code else rootCode)
                    .message("-")
                    .body((if (isApi) body else "").toResponseBody("application/json".toMediaType()))
                    .build()
            },
        )
        .build()

    private val api = XtreamApi(http)

    private val source = Source(
        id = 1,
        name = "Panel",
        kind = SourceKind.XTREAM,
        url = "http://panel.example",
        username = "user",
        password = "pass",
    )

    @Test
    fun `a plain array still reads`() = runBlocking<Unit> {
        body = """[{"stream_id":1,"name":"Alpha","container_extension":"mkv","category_id":"5"},
                   {"stream_id":"2","name":"Beta"}]"""
        val movies = api.movies(source)
        assertThat(movies.map { it.streamId }).containsExactly("1", "2").inOrder()
        assertThat(movies[0].streamUrl).endsWith("/movie/user/pass/1.mkv")
    }

    @Test
    fun `an object keyed by position is read as its values`() = runBlocking<Unit> {
        body = """{"0":{"stream_id":"11","name":"Alpha"},"1":{"stream_id":"12","name":"Beta"}}"""
        assertThat(api.movies(source).map { it.name }).containsExactly("Alpha", "Beta").inOrder()
    }

    @Test
    fun `a list wrapped in an object is unwrapped`() = runBlocking<Unit> {
        body = """{"data":[{"series_id":"7","name":"Show A"},{"series_id":"8","name":"Show B"}],"total":2}"""
        assertThat(api.series(source).map { it.seriesId }).containsExactly("7", "8").inOrder()
    }

    @Test
    fun `a single row collapsed to a bare object is a list of one`() = runBlocking<Unit> {
        body = """{"stream_id":"3","name":"Only one"}"""
        assertThat(api.movies(source).map { it.name }).containsExactly("Only one")
    }

    @Test
    fun `an empty object is an empty list, not an error`() = runBlocking<Unit> {
        body = "{}"
        assertThat(api.movies(source)).isEmpty()
    }

    @Test
    fun `a refused login is an error, not an empty list`() {
        body = """{"user_info":{"auth":0}}"""
        val e = assertThrows(XtreamApi.XtreamException::class.java) {
            runBlocking { api.movies(source) }
        }
        assertThat(e).hasMessageThat().contains("rejected")
    }

    @Test
    fun `a refused login is flagged as refused`() {
        body = """{"user_info":{"auth":0}}"""
        val e = assertThrows(XtreamApi.XtreamException::class.java) {
            runBlocking { api.series(source) }
        }
        assertThat(e.refused).isTrue()
    }

    @Test
    fun `an account answer in place of a list means the account has none of it`() = runBlocking<Unit> {
        body = """{"user_info":{"auth":1,"status":"Active"},"server_info":{"url":"panel.example"}}"""
        assertThat(api.series(source)).isEmpty()
        assertThat(api.movies(source)).isEmpty()
    }

    @Test
    fun `a falsy error field is not an error`() = runBlocking<Unit> {
        for (falsy in listOf("false", "0", "\"0\"", "\"\"", "null")) {
            body = """{"error":$falsy,"data":[{"stream_id":"1","name":"Alpha"}]}"""
            assertThat(api.movies(source).map { it.name }).containsExactly("Alpha")
            body = """{"error":$falsy}"""
            assertThat(api.movies(source)).isEmpty()
        }
    }

    @Test
    fun `a 404 from an address that answers means the panel offers none`() = runBlocking<Unit> {
        code = 404
        rootCode = 200
        assertThat(api.movies(source)).isEmpty()
        assertThat(api.series(source, categoryId = "3")).isEmpty()
    }

    @Test
    fun `a 404 from a provider that is down is still a failure`() {
        code = 404
        rootCode = 503
        assertThrows(XtreamApi.XtreamException::class.java) {
            runBlocking { api.movies(source) }
        }
    }

    @Test
    fun `a 403 is a refusal`() {
        code = 403
        val e = assertThrows(XtreamApi.XtreamException::class.java) {
            runBlocking { api.movies(source) }
        }
        assertThat(e.refused).isTrue()
    }

    @Test
    fun `a 5xx is a failure, not a refusal`() {
        code = 502
        val e = assertThrows(XtreamApi.XtreamException::class.java) {
            runBlocking { api.series(source) }
        }
        assertThat(e.refused).isFalse()
    }

    @Test
    fun `a body that starts with a byte order mark still parses`() = runBlocking<Unit> {
        body = "\uFEFF[{\"stream_id\":\"1\",\"name\":\"Alpha\"}]"
        assertThat(api.movies(source).map { it.name }).containsExactly("Alpha")
        body = "\uFEFF{\"user_info\":{\"auth\":1,\"status\":\"Active\",\"username\":\"u\"}}"
        assertThat(api.authenticate(source).username).isEqualTo("u")
    }

    @Test
    fun `live keeps its old reading - anything but an array is no rows, never an error`() = runBlocking<Unit> {
        body = """{"0":{"stream_id":"1","name":"Channel"}}"""
        assertThat(api.liveStreams(source)).isEmpty()
        body = """{"user_info":{"auth":0}}"""
        assertThat(api.liveStreams(source)).isEmpty()
        assertThat(api.liveCategories(source)).isEmpty()
        body = """{"error":"Access denied"}"""
        assertThat(api.liveCategories(source)).isEmpty()
    }

    @Test
    fun `an explicit error object is an error`() {
        body = """{"error":"Access denied"}"""
        val e = assertThrows(XtreamApi.XtreamException::class.java) {
            runBlocking { api.movies(source) }
        }
        assertThat(e).hasMessageThat().contains("Access denied")
    }

    @Test
    fun `title and stream_display_name stand in for a missing name`() = runBlocking<Unit> {
        body = """[{"stream_id":"1","title":"From title"},
                   {"stream_id":"2","name":"","stream_display_name":"From display name"},
                   {"stream_id":"3"}]"""
        // The third row has no name of any kind and is the only one skipped.
        assertThat(api.movies(source).map { it.name })
            .containsExactly("From title", "From display name").inOrder()
    }

    @Test
    fun `a series row keyed by id instead of series_id is kept`() = runBlocking<Unit> {
        body = """[{"id":"42","title":"Keyed by id"},{"series_id":"43","name":"Keyed properly"}]"""
        assertThat(api.series(source).map { it.seriesId to it.name })
            .containsExactly("42" to "Keyed by id", "43" to "Keyed properly").inOrder()
    }

    @Test
    fun `a category request names the category`() = runBlocking<Unit> {
        body = "[]"
        api.movies(source, categoryId = "99")
        api.series(source, categoryId = "98")
        assertThat(requested[0]).contains("action=get_vod_streams")
        assertThat(requested[0]).contains("category_id=99")
        assertThat(requested[1]).contains("action=get_series")
        assertThat(requested[1]).contains("category_id=98")
    }

    @Test
    fun `categories accept the object shape too`() = runBlocking<Unit> {
        body = """{"1":{"category_id":"10","category_name":"Action"},"2":{"category_id":"11","category_name":"Drama"}}"""
        assertThat(api.movieCategories(source).map { it.name }).containsExactly("Action", "Drama").inOrder()
    }

    @Test
    fun `an HTML page is still reported as not a catalogue`() {
        body = "<html><body>Blocked</body></html>"
        val e = assertThrows(XtreamApi.XtreamException::class.java) {
            runBlocking { api.movies(source) }
        }
        assertThat(e).hasMessageThat().contains("not a valid catalogue")
    }
}
