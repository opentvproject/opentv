/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sync

import androidx.annotation.StringRes
import app.opentv.R
import app.opentv.backup.BackupCodec
import app.opentv.backup.BackupFile
import java.io.IOException
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Nothing came from the other device, and [reason] says why in the viewer's language. */
class SyncFailure(@StringRes val reason: Int, cause: Throwable? = null) : IOException(cause)

/**
 * Fetches what another OpenTV is currently sharing on the LAN: the address it shows
 * ("192.168.0.14:41234") and its code are all it needs. No retries: the sharing device is up for a few
 * minutes, and somebody is watching both.
 */
class SyncClient(private val httpClient: OkHttpClient) {

    private val json = Json { ignoreUnknownKeys = true }

    /** The watch history. */
    suspend fun pull(address: String, code: String): SyncBundle = asking {
        val request = Request.Builder().url("${base(address)}/export?c=$code").get().build()
        json.decodeFromString(SyncBundle.serializer(), send(request) { it.body!!.string() })
    }

    /** Everything, for a code that says so ([DeviceCopy.isCodeForAll]). */
    suspend fun copy(address: String, code: String): BackupFile = asking {
        val mine = CodeAgreement(first = true, DeviceCopy.TAKER, DeviceCopy.GIVER, CodeAgreement.numberFor(code))
        val theirs = send(post(address, DeviceCopy.HELLO, mine.message)) { it.body!!.string() }
        val agreed = DeviceCopy.bytes(theirs)?.let(mine::agree) ?: throw SyncFailure(R.string.sync_error_unreachable)
        val sealed = send(post(address, DeviceCopy.TAKE, agreed.proof)) { it.body!!.bytes() }
        // Whoever can't be read had another code, even if it took ours for right.
        BackupCodec.decode(try { DeviceCopy.open(agreed.key, sealed) } catch (e: AEADBadTagException) { throw SyncFailure(R.string.sync_error_wrong_code, e) })
    }

    private fun base(address: String) =
        "http://" + address.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')

    private fun post(address: String, path: String, bytes: ByteArray) =
        Request.Builder().url(base(address) + path).post(DeviceCopy.hex(bytes).toRequestBody()).build()

    private fun <T> send(request: Request, read: (Response) -> T): T =
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw SyncFailure(if (response.code == 401) R.string.sync_error_wrong_code else R.string.sync_error_unreachable)
            }
            read(response)
        }

    private suspend fun <T> asking(ask: () -> T): T = withContext(Dispatchers.IO) {
        try {
            ask()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncFailure) {
            throw e
        } catch (e: app.opentv.backup.BackupException) {
            throw e
        } catch (e: Exception) {
            // Nobody there, an address that is none, or an answer that isn't from OpenTV.
            throw SyncFailure(R.string.sync_error_unreachable, e)
        }
    }
}
