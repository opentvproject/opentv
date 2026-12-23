/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sync

import android.util.Log
import androidx.annotation.StringRes
import app.opentv.R
import app.opentv.pairing.LanAddress
import app.opentv.pairing.PairingHttp
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Serves this device's watch-history bundle, or a copy of everything ([DeviceCopy]), to another OpenTV
 * on the same wifi.
 *
 * Deliberately the same shape as [app.opentv.pairing.PairingServer]: no cloud, a short-lived
 * server on the LAN, gated by a code shown on screen, private-network only, and torn
 * down on a timeout. What it serves is a snapshot taken when sharing starts.
 */
class SyncServer(
    private val scope: CoroutineScope,
    /** Tells the devices at home that this one is sharing, until the result is closed. */
    private val announce: (Session) -> Closeable? = { null },
) {

    /** [everything] is false for the watch history alone. */
    data class Session(val host: String, val port: Int, val code: String, val everything: Boolean) {
        val address: String get() = "$host:$port"
    }

    sealed interface State {
        data object Idle : State
        data class Sharing(val session: Session) : State
        data class Failed(@StringRes val reason: Int) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private var serverSocket: ServerSocket? = null
    private var announcement: Closeable? = null
    private var timeout: Job? = null
    private var session: Session? = null
    private var content: String = ""
    private var wrongAttempts = 0

    /** Those who said hello, and haven't shown yet that they know the code. */
    private val greeted = ArrayList<CodeAgreement.Agreed>()
    @Volatile private var running = false

    /** Shares the watch history. */
    fun start(bundleJson: String) = open(bundleJson, everything = false)

    /** Shares [backupJson], which holds logins. */
    fun startCopy(backupJson: String) = open(backupJson, everything = true)

    private fun open(content: String, everything: Boolean) {
        if (running) return
        val host = LanAddress.find() ?: run {
            _state.value = State.Failed(R.string.sync_error_no_network)
            return
        }
        val socket = try {
            ServerSocket(0)
        } catch (e: Exception) {
            Log.w(TAG, "Could not open a socket", e)
            _state.value = State.Failed(R.string.sync_error_start)
            return
        }
        val digits = if (everything) DeviceCopy.CODE_DIGITS else HISTORY_CODE_DIGITS
        val random = SecureRandom()
        val session = Session(host, socket.localPort, String(CharArray(digits) { '0' + random.nextInt(10) }), everything)
        this.session = session
        this.content = content
        wrongAttempts = 0
        greeted.clear()
        serverSocket = socket
        running = true
        _state.value = State.Sharing(session)
        announcement = announce(session)

        thread(name = "opentv-sync", isDaemon = true) {
            while (running) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                runCatching { handle(client, session) }.onFailure { Log.w(TAG, "Sync request failed", it) }
                runCatching { client.close() }
            }
        }

        timeout = scope.launch(Dispatchers.Default) {
            delay(TimeUnit.MINUTES.toMillis(TIMEOUT_MINUTES))
            stop(State.Failed(R.string.sync_error_timeout))
        }
    }

    fun stop() = stop(State.Idle)

    @Synchronized
    private fun stop(then: State) {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { announcement?.close() }
        announcement = null
        session = null
        content = ""
        if (_state.value is State.Sharing) _state.value = then
        timeout?.cancel()
        timeout = null
    }

    private fun handle(client: Socket, session: Session) {
        client.soTimeout = SOCKET_TIMEOUT_MILLIS
        if (!PairingHttp.isPrivateAddress(client.inetAddress?.hostAddress)) {
            client.answer("403 Forbidden", "Local network only.")
            return
        }
        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
        val requestLine = reader.readLine() ?: return
        val (method, path, query) = PairingHttp.parseRequestLine(requestLine) ?: return
        var length = 0
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val (name, value) = PairingHttp.parseHeader(line) ?: continue
            if (name == "content-length") length = value.toIntOrNull() ?: 0
        }

        when {
            session.everything && method == "POST" && path == DeviceCopy.HELLO ->
                greet(client, session, PairingHttp.readBody(reader, length.coerceIn(0, MAX_BODY)))
            session.everything && method == "POST" && path == DeviceCopy.TAKE ->
                give(client, PairingHttp.readBody(reader, length.coerceIn(0, MAX_BODY)))
            !session.everything && method == "GET" && path.startsWith("/export") ->
                giveHistory(client, session, query["c"].orEmpty().filter { it.isDigit() })
            else -> client.answer("404 Not Found", "Not found.")
        }
    }

    private fun giveHistory(client: Socket, session: Session, code: String) {
        if (PairingHttp.secretsMatch(code, session.code)) {
            client.getOutputStream().write(PairingHttp.httpResponse("200 OK", "application/json", content))
            return
        }
        wrongAttempts++
        if (wrongAttempts >= MAX_ATTEMPTS) tooMany(client) else client.answer("401 Unauthorized", "Wrong code.")
    }

    /**
     * The first half of a copy. It counts as a wrong attempt until the second half shows that it
     * wasn't one: whoever leaves it at this has learned whether the one code they tried is right.
     */
    private fun greet(client: Socket, session: Session, message: String) {
        if (wrongAttempts >= MAX_ATTEMPTS) return tooMany(client)
        wrongAttempts++
        val mine = CodeAgreement(first = false, DeviceCopy.TAKER, DeviceCopy.GIVER, CodeAgreement.numberFor(session.code))
        val agreed = DeviceCopy.bytes(message)?.let(mine::agree) ?: return client.answer("400 Bad Request", "Not understood.")
        greeted += agreed
        client.answer("200 OK", DeviceCopy.hex(mine.message))
    }

    private fun give(client: Socket, proof: String) {
        val shown = DeviceCopy.bytes(proof) ?: ByteArray(0)
        val agreed = greeted.firstOrNull { MessageDigest.isEqual(it.expected, shown) }
            ?: return if (wrongAttempts >= MAX_ATTEMPTS) tooMany(client) else client.answer("401 Unauthorized", "Wrong code.")
        greeted.clear()
        wrongAttempts = 0
        client.getOutputStream().write(
            PairingHttp.httpResponse("200 OK", "application/octet-stream", DeviceCopy.seal(agreed.key, content)),
        )
    }

    private fun tooMany(client: Socket) {
        stop(State.Failed(R.string.sync_error_codes))
        client.answer("403 Forbidden", "Too many attempts.")
    }

    private fun Socket.answer(status: String, text: String) =
        getOutputStream().write(PairingHttp.httpResponse(status, "text/plain", text))

    private companion object {
        const val TAG = "OpenTV"
        const val TIMEOUT_MINUTES = 5L
        const val SOCKET_TIMEOUT_MILLIS = 10_000
        const val MAX_ATTEMPTS = 5
        const val MAX_BODY = 1_000

        /** What the Apple app and older versions expect. */
        const val HISTORY_CODE_DIGITS = 6
    }
}
