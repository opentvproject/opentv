/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.ROWS_AT_A_TIME
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.VodFailure
import app.opentv.data.repo.describeVodFailure
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * A provider's lists are read while they come in. All of a large provider's films at once were more
 * than a television with little memory could take (#236).
 */
class XtreamListInPartsTest {

    private var answer: () -> ResponseBody = { "[]".toResponseBody() }

    private val http = OkHttpClient.Builder()
        .addInterceptor(
            Interceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("-").body(answer()).build()
            },
        )
        .build()

    private val api = XtreamApi(http)

    private val source = Source(
        id = 1, name = "Panel", kind = SourceKind.XTREAM, url = "http://panel.example", username = "user", password = "pass",
    )

    /** An answer that is only written while it is read. After [rows] it is at its end, or fails with [then]. */
    private class Written(private val rows: Int, private val then: IOException? = null, private val row: (Int) -> String) : ResponseBody() {
        var written = 0L
            private set
        private var next = 0
        private val source = object : okio.Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val text = when {
                    next < rows -> (if (next == 0) "[" else ",") + row(next)
                    then != null -> throw then
                    next == rows -> "]"
                    else -> return -1
                }
                next++
                sink.writeUtf8(text)
                written += text.length
                return text.length.toLong()
            }

            override fun timeout() = Timeout.NONE
            override fun close() = Unit
        }.buffer()

        override fun contentLength() = -1L
        override fun contentType(): MediaType? = null
        override fun source(): BufferedSource = source
    }

    private fun filmRow(n: Int) = """{"num":$n,"name":"The Lighthouse $n","stream_id":$n,"container_extension":"mkv","plot":"${"A keeper finds a letter. ".repeat(8)}"}"""

    private fun json(text: String, type: String = "application/json") = { text.toResponseBody(type.toMediaType()) }

    @Test
    fun `the first films are handed over while most of the list is still on its way`() = runBlocking<Unit> {
        val list = Written(rows = 50_000) { filmRow(it) }
        answer = { list }
        val sizes = ArrayList<Int>()
        var writtenAtFirst = 0L
        api.movies(source, categoryId = null) { part ->
            if (sizes.isEmpty()) writtenAtFirst = list.written
            sizes += part.size
        }
        assertThat(sizes.sum()).isEqualTo(50_000)
        assertThat(sizes.max()).isAtMost(ROWS_AT_A_TIME)
        // Not more than the first part and what fits in the buffers on the way.
        assertThat(writtenAtFirst).isLessThan(list.written / 10)
    }

    @Test
    fun `every part is a list of its own, and none is empty`() = runBlocking<Unit> {
        answer = { Written(rows = 2 * ROWS_AT_A_TIME + 500) { filmRow(it) } }
        val parts = ArrayList<List<Movie>>()
        api.movies(source, categoryId = null) { parts += it }
        assertThat(parts.map { it.size }).containsExactly(ROWS_AT_A_TIME, ROWS_AT_A_TIME, 500).inOrder()
        assertThat(parts.flatten().map { it.streamId }).isEqualTo((0 until 2 * ROWS_AT_A_TIME + 500).map { "$it" })

        parts.clear()
        answer = json("[ ]")
        api.movies(source, categoryId = null) { parts += it }
        assertThat(parts).isEmpty()
    }

    @Test
    fun `a list that ends in the middle is an error, and what came before has been handed over`() {
        answer = json((0 until ROWS_AT_A_TIME + 200).joinToString(",", prefix = "[") { filmRow(it) } + ""","{"num":1""")
        var films = 0
        val e = assertThrows(XtreamApi.XtreamException::class.java) {
            runBlocking { api.movies(source, categoryId = null) { films += it.size } }
        }
        assertThat(e).hasMessageThat().contains("not a valid catalogue")
        assertThat(films).isEqualTo(ROWS_AT_A_TIME)
        // Live TV has nothing to fall back on. Half a list must not pass for all of it there.
        answer = json("""[{"stream_id":1,"name":"Harbour News"},{"stream_id":2""")
        assertThrows(XtreamApi.XtreamException::class.java) { runBlocking { api.liveStreams(source) } }
    }

    @Test
    fun `a connection that breaks in the middle is told apart from a bad answer`() {
        for ((broken, kind) in listOf(IOException("reset") to VodFailure.Kind.NETWORK, SocketTimeoutException() to VodFailure.Kind.TIMEOUT)) {
            answer = { Written(rows = 1_500, then = broken) { filmRow(it) } }
            val e = assertThrows(IOException::class.java) { runBlocking { api.movies(source) } }
            assertThat(describeVodFailure(e).kind).isEqualTo(kind)
        }
    }

    @Test
    fun `an array is recognised behind blank lines and a byte order mark`() = runBlocking<Unit> {
        for (front in listOf("", " \r\n\t", "\uFEFF", "\uFEFF\n\n  ")) {
            answer = json("$front[${filmRow(1)}]\n")
            assertWithMessage(front.map { it.code }.toString()).that(api.movies(source).single().streamId).isEqualTo("1")
        }
    }

    @Test
    fun `another alphabet than UTF-8 is still read by its own rules`() = runBlocking<Unit> {
        val name = "Le Phare de la Côte"
        answer = { """[{"stream_id":1,"name":"$name"}]""".toByteArray(Charsets.ISO_8859_1).toResponseBody("application/json; charset=ISO-8859-1".toMediaType()) }
        assertThat(api.movies(source).single().name).isEqualTo(name)
        assertThat(api.liveStreams(source).single().name).isEqualTo(name)
        answer = { """[{"stream_id":1,"name":"$name"}]""".toByteArray(Charsets.UTF_16BE).toResponseBody("application/json; charset=UTF-16BE".toMediaType()) }
        assertThat(api.movies(source).single().name).isEqualTo(name)
    }

    /**
     * Rows of all kinds, some of them longer than any buffer on the way. Wrapped in an object, a list is
     * read as a whole, the way every list was up to 0.19.1. So both ways have to come to the same.
     */
    @Test
    fun `row by row, a list says the same as it does as a whole`() = runBlocking<Unit> {
        var films = 0
        var shows = 0
        for (seed in 1..150) {
            val list = RandomList(Random(seed)).text()
            suspend fun <T> both(ask: suspend () -> List<T>): List<T> {
                answer = json(list)
                val inParts = ask()
                answer = json("""{"data":$list}""")
                assertWithMessage("seed $seed").that(inParts).isEqualTo(ask())
                return inParts
            }
            films += both<Movie> { api.movies(source) }.size
            shows += both<Series> { api.series(source) }.size
            // Anything but an array is no channels, so here it is the alphabet that asks for the old way.
            val plain = list.map { if (it.code < 128) "$it" else "\\u%04x".format(it.code) }.joinToString("")
            answer = json(plain)
            val channels = api.liveStreams(source)
            answer = json(plain, "application/json; charset=ISO-8859-1")
            assertWithMessage("seed $seed").that(channels).isEqualTo(api.liveStreams(source))
        }
        assertThat(films).isAtLeast(2_000)
        assertThat(shows).isAtLeast(2_000)
    }

    /** A list as a panel in a bad mood would send it. */
    private class RandomList(private val random: Random) {
        fun text(): String {
            val rows = List(random.nextInt(60)) { if (random.nextInt(12) == 0) value(1) else row() }
            return rows.joinToString(",", "${blank()}[${blank()}", "${blank()}]${blank()}") { it + blank() }
        }

        private fun row(): String {
            val fields = ArrayList<String>()
            for (key in KEYS) if (random.nextInt(5) > 0) fields += "\"$key\"${blank()}:${blank()}${if (random.nextInt(4) == 0) value(2) else usual(key)}"
            fields.shuffle(random)
            return fields.joinToString(",${blank()}", "{", "}")
        }

        private fun usual(key: String): String {
            val number = random.nextInt(100_000)
            return when (key) {
                "name", "title", "plot", "cast", "genre" -> text(if (key == "plot" && random.nextInt(20) == 0) 40_000 else 60)
                "backdrop_path" -> "[\"http://panel.example/$number.jpg\"]"
                "rating" -> "\"${number % 10}.${number % 7}\""
                else -> if (random.nextBoolean()) "$number" else "\"$number\""
            }
        }

        private fun value(depth: Int): String = when (random.nextInt(if (depth > 0) 9 else 7)) {
            0 -> "null"
            1 -> "true"
            2 -> "\"\""
            3 -> "${random.nextInt()}"
            4 -> "-${random.nextInt(1_000)}.5e2"
            5 -> "\"null\""
            6 -> text(30)
            7 -> List(random.nextInt(4)) { value(depth - 1) }.joinToString(",", "[", "]")
            else -> List(random.nextInt(4)) { "\"k$it\":${value(depth - 1)}" }.joinToString(",", "{", "}")
        }

        private fun text(longest: Int) = buildString {
            append('"')
            repeat(random.nextInt(longest)) { append(LETTERS[random.nextInt(LETTERS.size)]) }
            append('"')
        }

        private fun blank() = BLANKS[random.nextInt(BLANKS.size)]

        private companion object {
            val KEYS = listOf(
                "num", "name", "title", "stream_id", "series_id", "id", "category_id", "stream_icon", "cover", "rating", "year", "releaseDate",
                "plot", "cast", "genre", "added", "last_modified", "backdrop_path", "container_extension", "epg_channel_id", "tv_archive", "stream_type", "tmdb",
            )
            val BLANKS = listOf("", "", "", "", " ", "\n", "\r\n\t")
            val LETTERS = ('a'..'z').map { "$it" } +
                listOf(" ", " ", "[", "]", "{", "}", ",", ":", "\\\"", "\\\\", "\\/", "\\n", "\\u00e9", "\\ud83c\\udfac", "é", "ß", "ж", "中", "🎬", "'")
        }
    }
}
