/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.addons

import app.opentv.testing.FakeHttpServer
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/** A Stremio add-on that answers with what it was given, by path: `/catalog/movie/top.json`. */
class FakeAddon(manifest: String, private val below: String = "") : Closeable {
    val answers = ConcurrentHashMap<String, String>()

    /** Answers with this error instead, as long as it isn't zero. */
    @Volatile var failing = 0

    /** Holds every answer but the manifest back until this is over. */
    @Volatile var waiting: java.util.concurrent.CountDownLatch? = null

    private val server = FakeHttpServer { request ->
        val path = request.path.removePrefix(below)
        if (path != "/manifest.json") waiting?.await()
        when {
            failing != 0 -> FakeHttpServer.Response(failing, "{}")
            else -> answers[path]?.let { FakeHttpServer.Response(200, it) } ?: FakeHttpServer.Response(404, """{"err":"not found"}""")
        }
    }
    val address get() = "${server.url}$below/manifest.json"
    val url get() = server.url

    /** What it was asked for, the manifest left out. */
    val asked get() = server.requests.map { it.path.removePrefix(below) }.filter { it != "/manifest.json" }
    val requests get() = server.requests

    init {
        answers["/manifest.json"] = manifest
    }

    override fun close() = server.close()
}
