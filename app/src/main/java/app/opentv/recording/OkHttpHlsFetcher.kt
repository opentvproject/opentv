/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * The HLS recorder's network access, sending the channel's own [headers] with every request.
 * [onCall] is told about each request as it starts so that stopping the recording can cancel it.
 */
internal class OkHttpHlsFetcher(
    private val client: OkHttpClient,
    private val headers: Map<String, String>,
    private val onCall: (Call) -> Unit,
) : HlsFetcher {

    override fun playlist(url: String): HlsFetcher.Fetched =
        get(url, null).use { response ->
            val text = response.peekBody(MAX_PLAYLIST_BYTES).string()
            HlsFetcher.Fetched(text, response.request.url.toString())
        }

    override fun open(url: String, range: HlsPlaylist.ByteRange?): InputStream {
        val response = get(url, range)
        val body = response.body?.byteStream() ?: run {
            response.close()
            throw IOException("Empty response")
        }
        return object : FilterInputStream(body) {
            override fun close() = response.close()
        }
    }

    private fun get(url: String, range: HlsPlaylist.ByteRange?): Response {
        val request = Request.Builder()
            .url(url)
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .apply { if (range != null) header("Range", range.header) }
            .build()
        val call = client.newCall(request)
        onCall(call)
        val response = call.execute()
        if (!response.isSuccessful) {
            response.close()
            throw IOException("HTTP ${response.code}")
        }
        return response
    }

    private companion object {
        const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024
    }
}
