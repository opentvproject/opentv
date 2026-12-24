/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.content.Context
import app.opentv.pairing.PairingHttp
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** Everything on the Wi-Fi that a picture can be sent to: what has Google Cast, and what only has DLNA. */
class TvDiscovery internal constructor(context: Context, private val dlna: DlnaDiscovery, scope: CoroutineScope) {
    constructor(context: Context, http: OkHttpClient, scope: CoroutineScope) : this(context, DlnaDiscovery(http, scope), scope)

    private val cast = CastDiscovery(context)

    val devices: StateFlow<List<CastDevice>> =
        combine(cast.devices, dlna.devices, ::together).stateIn(scope, SharingStarted.WhileSubscribed(), emptyList())

    fun start() {
        cast.start()
        dlna.start()
    }

    fun stop() {
        cast.stop()
        dlna.stop()
    }

    /** What has DLNA at an address that somebody typed. */
    suspend fun dlnaAt(host: String): CastDevice? = dlna.at(host)

    companion object {
        /** A television that has both is spoken to in Google's way, which tells more and takes more kinds of stream. */
        internal fun together(cast: List<CastDevice>, dlna: List<CastDevice>): List<CastDevice> =
            (cast + dlna.filter { one -> cast.none { it.host == one.host } }).sortedBy { it.name.lowercase() }
    }
}

/**
 * Finds the televisions that have DLNA. Android has no part that does so: this asks everybody on the
 * network in one small message who can play something, and those who can answer with the address at
 * which they describe themselves. Speakers do as well, and are left out.
 */
internal class DlnaDiscovery(
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    private val group: InetSocketAddress = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(239.toByte(), 255.toByte(), 255.toByte(), 250.toByte())), SSDP_PORT),
    private val port: Int = SSDP_PORT,
) {
    private val _devices = MutableStateFlow<List<CastDevice>>(emptyList())
    val devices: StateFlow<List<CastDevice>> = _devices.asStateFlow()

    private var job: Job? = null

    @Synchronized
    fun start() {
        if (job != null) return
        _devices.value = emptyList()
        val found = ConcurrentHashMap<String, CastDevice>()
        job = scope.launch(Dispatchers.IO) {
            search(group) { id, device ->
                found[id] = device
                _devices.update { found.values.sortedBy { it.name.lowercase() } }
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
    }

    /** The one at [host], or null if there is none that answers. */
    suspend fun at(host: String): CastDevice? {
        if (!PairingHttp.isPrivateAddress(host)) return null
        val answer = CompletableDeferred<CastDevice>()
        return withTimeoutOrNull(ONE_MILLIS) {
            coroutineScope {
                // Most answer when they are asked in person. Some only do when everybody is.
                for (to in listOf(InetSocketAddress(InetAddress.getByName(host), port), group)) {
                    launch(Dispatchers.IO) { search(to, only = host) { _, device -> answer.complete(device) } }
                }
                answer.await().also { currentCoroutineContext().cancelChildren() }
            }
        }
    }

    private suspend fun search(to: InetSocketAddress, only: String? = null, found: (id: String, device: CastDevice) -> Unit) = coroutineScope {
        val asked = ConcurrentHashMap.newKeySet<String>()
        for (way in waysOut(to.address)) launch {
            try {
                listen(to, way) { location ->
                    if (only != null && location.toHttpUrlOrNull()?.host != only) return@listen
                    if (asked.add(location)) launch {
                        val said = describe(location)
                        // Too busy just now: asked again when it next answers.
                        if (said == null) asked.remove(location) else said.second?.let { found(said.first, it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                // No way out to the network here.
            }
        }
    }

    /** One of this device's own addresses, and the network that it is on. */
    private class Way(val address: InetAddress?, val network: NetworkInterface?)

    private fun waysOut(to: InetAddress): List<Way> {
        if (!to.isMulticastAddress) return listOf(Way(null, null))
        // A box may be on Wi-Fi and a cable at once, and a phone may be the Wi-Fi that a television is on.
        val networks = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
        return networks.filter { runCatching { it.isUp && !it.isLoopback && it.supportsMulticast() }.getOrDefault(false) }
            .flatMap { network -> network.inetAddresses.toList().filter { it.address.size == 4 && PairingHttp.isPrivateAddress(it.hostAddress) }.map { Way(it, network) } }
    }

    private suspend fun listen(to: InetSocketAddress, way: Way, answered: (location: String) -> Unit) = withContext(Dispatchers.IO) {
        MulticastSocket(InetSocketAddress(way.address, 0)).use { socket ->
            way.network?.let { socket.networkInterface = it }
            socket.timeToLive = HOPS
            socket.soTimeout = LISTEN_MILLIS
            val began = System.nanoTime()
            var asked = 0
            val packet = DatagramPacket(ByteArray(4096), 4096)
            while (isActive) {
                val at = (System.nanoTime() - began) / 1_000_000
                // More than once, as a message like this may get lost, and then now and again.
                if (at >= (ASK_AT.getOrNull(asked) ?: (ASK_AT.last() + (asked - ASK_AT.size + 1) * ASK_EVERY_MILLIS))) {
                    asked++
                    for (what in WANTED) question(to, what).let { socket.send(DatagramPacket(it, it.size, to)) }
                }
                try {
                    packet.length = 4096
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                location(String(packet.data, 0, packet.length, Charsets.UTF_8))?.let(answered)
            }
        }
    }

    /** Its own number and what there is to know about it, null for what isn't a television. Null altogether if it didn't say. */
    private suspend fun describe(location: String): Pair<String, CastDevice?>? {
        val url = location.toHttpUrlOrNull() ?: return null
        if (!PairingHttp.isPrivateAddress(url.host)) return null
        val calls = DlnaCalls(http)
        return try {
            val about = DlnaDescription.read(calls.read(location), location) ?: return location to null
            val types = about.connections?.let { service ->
                try {
                    dlnaTypes(calls.order(service, "GetProtocolInfo", emptyList())["Sink"].orEmpty())
                } catch (_: Soap.Fault) {
                    null
                }
            }.orEmpty()
            // One that doesn't say what it plays may well be a television.
            if (types.isNotEmpty() && !playsVideo(types)) return about.id to null
            about.id to CastDevice(about.name, url.host, url.port, about.model, DlnaControls(about.transport, about.rendering, types))
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            null
        }
    }

    companion object {
        const val SSDP_PORT = 1900
        private const val HOPS = 4
        private const val LISTEN_MILLIS = 250
        private const val ONE_MILLIS = 6_000L
        private const val ASK_EVERY_MILLIS = 10_000L
        private val ASK_AT = listOf(0L, 700L, 2_500L, 6_000L)
        private val WANTED = listOf("urn:schemas-upnp-org:device:MediaRenderer:1", "urn:schemas-upnp-org:service:AVTransport:1")

        private fun question(to: InetSocketAddress, what: String): ByteArray =
            ("M-SEARCH * HTTP/1.1\r\nHOST: ${to.address.hostAddress}:${to.port}\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $what\r\n\r\n").toByteArray()

        /** Where the one that sent [answer] describes itself. */
        internal fun location(answer: String): String? {
            val lines = answer.lineSequence().map { it.trim() }.toList()
            if (!lines.first().startsWith("HTTP/1.1 200", ignoreCase = true) && !lines.first().startsWith("HTTP/1.0 200", ignoreCase = true)) return null
            return lines.firstOrNull { it.startsWith("location:", ignoreCase = true) }?.substringAfter(':')?.trim()?.takeIf { it.startsWith("http://", ignoreCase = true) }
        }
    }
}
