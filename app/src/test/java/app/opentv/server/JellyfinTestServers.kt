/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.server.JellyfinApi
import app.opentv.data.remote.server.ServerDevice
import app.opentv.testing.FakeHttpServer
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.rules.ExternalResource

/** Stand-ins for a Jellyfin or Emby server, closed when the test is over, and a user signed in to them. */
class JellyfinTestServers : ExternalResource() {

    private val running = ArrayList<FakeHttpServer>()

    /**
     * Waits as long for an answer as the app's own client does. So when a test says that something
     * stops at once, that can't be because the request had given up by itself.
     */
    private val http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()

    val api = JellyfinApi(http, ServerDevice(name = "Lounge TV", id = "device-1", appVersion = "0.16.0"))

    /**
     * A server that gives [answer] for `GET /Items` and the like. Where that is null it answers
     * 404, as a real one does for an address it doesn't have.
     */
    fun start(answer: (call: String, request: FakeHttpServer.Request) -> FakeHttpServer.Response?): FakeHttpServer =
        FakeHttpServer { request ->
            answer("${request.method} ${request.path}", request) ?: status(404)
        }.also(running::add)

    override fun after() = running.forEach { it.close() }

    companion object {
        const val TOKEN = "5f1c0ffee5f1c0ffee5f1c0ffee5f1c0"
        const val USER = "a7b1e2d3c4f5a6b7c8d9e0f1a2b3c4d5"

        fun json(body: String) = FakeHttpServer.Response(200, body.trimIndent())

        fun status(code: Int) =
            FakeHttpServer.Response(code, """{"type":"about:blank","title":"Problem","status":$code}""", "application/problem+json")

        fun page(code: Int, html: String) = FakeHttpServer.Response(code, html, "text/html")

        fun moved(to: String) = FakeHttpServer.Response(302, headers = mapOf("Location" to to))

        /** What a success with nothing to say looks like. */
        fun done() = FakeHttpServer.Response(204)

        fun list(vararg rows: String, total: Int = rows.size) =
            json("""{"Items":[${rows.joinToString(",")}],"TotalRecordCount":$total,"StartIndex":0}""")

        fun source(server: FakeHttpServer, kind: SourceKind = SourceKind.JELLYFIN, path: String = "") = Source(
            id = 7,
            name = "Home",
            kind = kind,
            url = server.url + path,
            authToken = TOKEN,
            serverUserId = USER,
        )

        val FILMS = Category(id = "lib-films", sourceId = 7, name = "Films", kind = StreamKind.MOVIE)
        val SHOWS = Category(id = "lib-shows", sourceId = 7, name = "Shows", kind = StreamKind.SERIES)

        fun channel(id: String) = Channel(
            sourceId = 7,
            streamId = id,
            name = "BBC One",
            categoryId = null,
            logoUrl = null,
            epgChannelId = id,
            number = 1,
            streamUrl = "http://nas/LiveTv/Channels/$id",
            cmd = "server:$id",
        )

        /** What was sent to the server with a request, by name. */
        val FakeHttpServer.Request.sent: JsonObject get() = Json.parseToJsonElement(body).jsonObject

        fun JsonObject.value(name: String): String? = get(name)?.jsonPrimitive?.content

        fun FakeHttpServer.calls(): List<String> = requests.map { "${it.method} ${it.path}" }

        fun FakeHttpServer.last(call: String): FakeHttpServer.Request = requests.last { "${it.method} ${it.path}" == call }
    }
}
