/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.testing

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * A small HTTP/1.1 server on this machine, for tests that talk to a web API: it answers with
 * whatever [answer] says and remembers every request. One connection per request, unless [keepsConnections].
 */
class FakeHttpServer(private val answer: (Request) -> Response) : Closeable {

    data class Request(
        val method: String,
        /** Path without the query, still encoded. */
        val path: String,
        /** Decoded query parameters. */
        val query: Map<String, String>,
        /** Header names in lower case. */
        val headers: Map<String, String>,
        val body: String,
        /** Which connection it came over, counted from 1. */
        val connection: Int = 0,
        /** What was asked for, exactly as it was written. */
        val target: String = path,
    )

    class Response(
        val code: Int = 200,
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
        /** The connection breaks off at the end of the [body], when there should have been more. */
        val cutOff: Boolean = false,
        /** Sent after the [body], for as long as it goes on. Nobody is told how long that will be. */
        val stream: ((OutputStream) -> Unit)? = null,
    ) {
        constructor(code: Int, body: String, contentType: String = "application/json") :
            this(code, body.toByteArray(), mapOf("Content-Type" to contentType))
    }

    val requests = CopyOnWriteArrayList<Request>()

    /** Whether a connection stays open for the next request, as it does with most real servers. */
    @Volatile var keepsConnections = false
    private val connections = AtomicInteger()
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort
    val url: String get() = "http://127.0.0.1:$port"
    private val door = Door(socket, ::handle)

    private fun handle(client: Socket) {
        val input = BufferedInputStream(client.getInputStream())
        val connection = connections.incrementAndGet()
        while (handleNext(client, input, connection)) Unit
    }

    /** Answers one request. False if it was the last on this connection. */
    private fun handleNext(client: Socket, input: InputStream, connection: Int): Boolean {
        val first = input.line().split(' ')
        // The app asks some addresses in https as well. Those bytes are random, and now and then they
        // have a space and the end of a line in them.
        if (first.size != 3 || !first[2].startsWith("HTTP/1")) return false
        val (method, target) = first
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = input.line()
            if (line.isEmpty()) break
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val body = ByteArray(length).also { bytes ->
            var read = 0
            while (read < length) read += input.read(bytes, read, length - read).also { if (it < 0) error("short body") }
        }
        val query = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }
        val request = Request(method, target.substringBefore('?'), query, headers, body.decodeToString(), connection, target)
        requests += request
        val response = answer(request)
        val last = !keepsConnections || response.cutOff || response.stream != null || headers["connection"].equals("close", ignoreCase = true)
        val out = client.getOutputStream()
        val head = buildString {
            append("HTTP/1.1 ").append(response.code).append(" X\r\n")
            response.headers.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
            if (response.stream == null) append("Content-Length: ").append(response.body.size + if (response.cutOff) 1 else 0).append("\r\n")
            append(if (last) "Connection: close\r\n\r\n" else "\r\n")
        }
        out.write(head.toByteArray())
        if (method != "HEAD") out.write(response.body)
        out.flush()
        response.stream?.invoke(out)
        return !last
    }

    private fun InputStream.line(): String {
        val out = StringBuilder()
        while (true) {
            val b = read()
            if (b < 0) { if (out.isEmpty()) error("closed"); break }
            if (b == '\n'.code) break
            if (b != '\r'.code) out.append(b.toChar())
        }
        return out.toString()
    }

    override fun close() = door.close()
}
