/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.data.parser.GuideCompression
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** One guide file on a server, not asked for until it is [read]. */
class GuideDownload(http: OkHttpClient, request: Request) {

    // A large guide on a slow device takes longer than the few minutes other downloads get in all, as it
    // is saved while it arrives. One that stops coming is still given up on, by the read timeout.
    private val patient = http.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).build()

    // OkHttp asks for gzip by itself too, but then it unpacks the answer unseen and hides how large
    // the download is. Asked for by hand, the answer comes as it is, with its size.
    private val call = patient.newCall(request.newBuilder().header("Accept-Encoding", "gzip").build())

    /**
     * Downloads the guide and gives it to [block] as plain XML while it arrives. [onBytes] hears how
     * much has arrived so far and, if the server says, how much there is.
     *
     * Reading from a server blocks, so a cancelled coroutine would otherwise only notice when the next
     * bytes come, which on a stalled server is a minute later. Here the connection is closed at once.
     */
    suspend fun <T> read(
        onBytes: (read: Long, size: Long?) -> Unit = { _, _ -> },
        block: suspend (InputStream) -> T,
    ): T = withContext(Dispatchers.IO) {
        coroutineScope {
            val hangUp = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw IOException(AddressLogin.describeRefusal("Guide", response))
                    val body = response.body ?: throw IOException("The server returned an empty guide.")
                    val arriving = Counted(body.byteStream(), body.contentLength().takeIf { it > 0 }, onBytes)
                    val packed = response.header("Content-Encoding").equals("gzip", ignoreCase = true)
                    // A server may pack a guide for the way that is a .gz file already: twice, then.
                    block(GuideCompression.open(if (packed) GuideCompression.open(arriving) else arriving))
                }
            } finally {
                hangUp.cancel()
            }
        }
    }

    private class Counted(
        input: InputStream,
        private val size: Long?,
        private val onBytes: (read: Long, size: Long?) -> Unit,
    ) : FilterInputStream(input) {
        private var read = 0L

        override fun read(): Int = super.read().also { if (it >= 0) count(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it) }

        private fun count(more: Int) {
            read += more
            onBytes(read, size)
        }
    }
}
