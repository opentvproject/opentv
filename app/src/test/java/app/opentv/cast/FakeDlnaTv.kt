/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A stand-in television that has DLNA. It describes itself like one of the big makers' does, takes
 * its orders and, with [fetches], really gets what it is told to play.
 */
internal class FakeDlnaTv(private val fetches: Boolean = false, private val sink: String = SINK) : Closeable {
    private class Showing(val url: String) {
        @Volatile var connection: HttpURLConnection? = null
        @Volatile var isOver = false
    }

    /** Every order there has been, with what came with it. */
    val orders = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()

    /** The refusals that are still to come, by order. */
    val refusals = ConcurrentHashMap<String, MutableList<Int>>()

    @Volatile var state = "NO_MEDIA_PRESENT"
        private set
    @Volatile var trouble = false
    @Volatile var uri = ""
    @Volatile var volume = 19
    @Volatile var length = 0.0

    /** What it says about where it is; null while it knows. */
    @Volatile var placeWords: String? = null

    /** Says this in place of the truth, for so many times. */
    @Volatile var fib: Pair<String, Int>? = null

    /** For how long it goes on playing once it has got everything. */
    @Volatile var inHandMillis = 0L

    /** Everything it got of the last thing that it played, if it [fetches]. */
    val got = java.io.ByteArrayOutputStream()
    @Volatile var gotType: String? = null

    @Volatile private var place = 0.0
    @Volatile private var since = System.nanoTime()
    @Volatile private var showing: Showing? = null

    val server = FakeHttpServer { request ->
        when {
            request.path == "/desc.xml" -> Response(200, DESCRIPTION, "text/xml")
            request.method == "POST" -> order(request.headers["soapaction"].orEmpty().trim('"'), request.body)
            else -> Response(404)
        }
    }

    val device get() = CastDevice(
        "Living Room TV", "127.0.0.1", server.port,
        dlna = DlnaControls(
            DlnaControls.Service(TRANSPORT, server.url + "/control/transport"),
            DlnaControls.Service(RENDERING, server.url + "/control/rendering"),
            dlnaTypes(sink),
        ),
    )

    fun names() = orders.map { it.first }.filter { !it.startsWith("Get") }
    fun last(action: String) = orders.last { it.first == action }.second

    /** Somebody uses its own remote control, or its film comes to an end. */
    fun become(state: String) {
        place = where()
        since = System.nanoTime()
        this.state = state
        if (state == "STOPPED") hangUp()
    }

    fun jumpTo(seconds: Double) {
        place = seconds
        since = System.nanoTime()
    }

    private fun where() = if (state == "PLAYING") place + (System.nanoTime() - since) / 1e9 else place

    private fun hangUp() {
        showing?.let {
            it.isOver = true
            it.connection?.disconnect()
        }
        showing = null
    }

    @Synchronized
    private fun order(action: String, body: String): Response {
        val name = action.substringAfter('#')
        val given = XmlNode.parse(body)!!.all().first { it.name == name }.children.associate { it.name to it.text }
        orders += name to given
        refusals[name]?.removeFirstOrNull()?.let { return refusal(it) }
        val answer: Map<String, String> = when (name) {
            "SetAVTransportURI" -> {
                hangUp()
                uri = given.getValue("CurrentURI")
                state = "STOPPED"
                jumpTo(0.0)
                emptyMap()
            }
            "Play" -> {
                if (state != "PLAYING") {
                    since = System.nanoTime()
                    if (fetches && showing == null) {
                        state = "TRANSITIONING"
                        fetch()
                    } else state = "PLAYING"
                }
                emptyMap()
            }
            "Pause" -> emptyMap<String, String>().also { become("PAUSED_PLAYBACK") }
            "Stop" -> emptyMap<String, String>().also {
                become("STOPPED")
                // It has forgotten.
                jumpTo(0.0)
            }
            "Seek" -> emptyMap<String, String>().also { jumpTo(Didl.seconds(given["Target"])!!) }
            "GetTransportInfo" -> {
                val said = fib?.let { (words, times) ->
                    fib = if (times > 1) words to times - 1 else null
                    words
                } ?: state
                mapOf("CurrentTransportState" to said, "CurrentTransportStatus" to if (trouble) "ERROR_OCCURRED" else "OK", "CurrentSpeed" to "1")
            }
            "GetPositionInfo" -> mapOf(
                "Track" to "1", "TrackDuration" to Didl.clock(length), "TrackMetaData" to "", "TrackURI" to uri,
                "RelTime" to (placeWords ?: Didl.clock(where())), "AbsTime" to "NOT_IMPLEMENTED", "RelCount" to "2147483647", "AbsCount" to "2147483647",
            )
            "GetVolume" -> mapOf("CurrentVolume" to "$volume")
            "SetVolume" -> emptyMap<String, String>().also { volume = given.getValue("DesiredVolume").toInt() }
            "GetProtocolInfo" -> mapOf("Source" to "", "Sink" to sink)
            else -> return refusal(401)
        }
        val inside = answer.entries.joinToString("") { (k, v) -> "<$k>${Soap.escape(v)}</$k>" }
        return Response(200, envelope("<u:${name}Response xmlns:u=\"${action.substringBefore('#')}\">$inside</u:${name}Response>"), "text/xml; charset=\"utf-8\"")
    }

    private fun refusal(code: Int) = Response(
        500,
        envelope("<s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>$code</errorCode><errorDescription>No</errorDescription></UPnPError></detail></s:Fault>"),
        "text/xml",
    )

    private fun envelope(inside: String) =
        "<?xml version=\"1.0\"?>\n<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>$inside</s:Body></s:Envelope>\r\n"

    /** Plays as it comes in, and stops when no more does. */
    private fun fetch() {
        val now = Showing(uri).also { showing = it }
        synchronized(got) { got.reset() }
        thread(isDaemon = true) {
            try {
                val connection = URL(now.url).openConnection() as HttpURLConnection
                now.connection = connection
                gotType = connection.contentType
                connection.inputStream.use { input ->
                    val part = ByteArray(16 * 1024)
                    while (!now.isOver) {
                        val n = input.read(part)
                        if (n < 0) break
                        synchronized(got) { got.write(part, 0, n) }
                        if (state == "TRANSITIONING") {
                            since = System.nanoTime()
                            state = "PLAYING"
                        }
                    }
                }
            } catch (_: Exception) {
                // Nothing there, or nothing more.
            }
            val end = System.nanoTime() + inHandMillis * 1_000_000
            while (!now.isOver && System.nanoTime() < end) Thread.sleep(10)
            if (showing === now) become("STOPPED")
        }
    }

    fun bytes(): ByteArray = synchronized(got) { got.toByteArray() }

    override fun close() {
        hangUp()
        server.close()
    }

    companion object {
        const val TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
        const val RENDERING = "urn:schemas-upnp-org:service:RenderingControl:1"

        /** What a television of 2023 answers, shortened. */
        const val SINK = "http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_SM;DLNA.ORG_FLAGS=8C900000000000000000000000000000," +
            "http-get:*:audio/mpeg:DLNA.ORG_PN=MP3;DLNA.ORG_FLAGS=8D100000000000000000000000000000,http-get:*:audio/wav;rate=44100;channels=2:*," +
            "http-get:*:audio/x-aac:*,http-get:*:video/mp4:*,http-get:*:video/x-mkv:*,http-get:*:video/x-msvideo:*," +
            "http-get:*:video/mpeg:DLNA.ORG_PN=MPEG_TS_HD_EU_ISO;DLNA.ORG_FLAGS=8D100000000000000000000000000000,http-get:*:video/mpeg:*"

        const val DESCRIPTION = """<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
<specVersion><major>1</major><minor>0</minor></specVersion>
<device>
<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
<dlna:X_DLNADOC xmlns:dlna="urn:schemas-dlna-org:device-1-0">DMR-1.50</dlna:X_DLNADOC>
<friendlyName>Living Room TV</friendlyName>
<manufacturer></manufacturer>
<manufacturerURL>http://www.example.com</manufacturerURL>
<modelDescription>#CAP#
region=4
</modelDescription>
<modelName>Renderer</modelName>
<modelNumber>1.0</modelNumber>
<UDN>uuid:11111111-2222-3333-4444-555555555555</UDN>
<iconList><icon><mimetype>image/png</mimetype><url>/MediaServer/icon.png</url></icon></iconList>
<serviceList>
<service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType><serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId><controlURL>/control/connections</controlURL><eventSubURL>/event/cm</eventSubURL><SCPDURL>/cm.xml</SCPDURL></service>
<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><serviceId>urn:upnp-org:serviceId:AVTransport</serviceId><controlURL>/control/transport</controlURL><eventSubURL>/event/avt</eventSubURL><SCPDURL>/avt.xml</SCPDURL></service>
<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId><controlURL>/control/rendering</controlURL><eventSubURL>/event/rcr</eventSubURL><SCPDURL>/rcr.xml</SCPDURL></service>
</serviceList>
</device>
</root>
"""
    }
}

/** Hears the question and answers with the [locations] of those who are there. */
internal class FakeDlnaNetwork : Closeable {
    private val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
    val address = InetSocketAddress("127.0.0.1", socket.localPort)
    val questions = CopyOnWriteArrayList<String>()
    @Volatile var locations = listOf<String>()

    init {
        thread(isDaemon = true) {
            val packet = DatagramPacket(ByteArray(4096), 4096)
            try {
                while (true) {
                    packet.length = 4096
                    socket.receive(packet)
                    questions += String(packet.data, 0, packet.length)
                    for (location in locations) {
                        val answer = "HTTP/1.1 200 OK\r\nEXT:\r\nLOCATION: $location\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\nUSN: uuid:1\r\n\r\n".toByteArray()
                        socket.send(DatagramPacket(answer, answer.size, packet.socketAddress))
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    override fun close() = socket.close()
}
