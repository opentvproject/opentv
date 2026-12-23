/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import android.util.Log
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** A media server or a tuner that answered on the home network. */
data class Nearby(
    /** Its own id, the same at every address it has. */
    val id: String,
    val name: String,
    /** Where it says it is. */
    val address: String,
    /**
     * Where its answer came from, if that is somewhere else. A server in a container often gives an
     * address that only means something inside the container.
     */
    val answeredFrom: String? = null,
)

/** Puts one question to everything on the home network at once, and gathers whatever comes back. */
object LanBroadcast {

    class Answer(val from: String, val data: ByteArray)

    /**
     * Sends [question] to [port] on every network this device is on, and passes on the answers as
     * they come in, for [waitMillis]. The same machine can answer more than once.
     */
    fun ask(
        question: ByteArray,
        port: Int,
        waitMillis: Long = 3_000,
        to: () -> List<InetAddress> = ::everyone,
    ): Flow<Answer> = flow {
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = PATIENCE_MILLIS
            val targets = to()
            val began = System.nanoTime()
            var asked = 0
            while (true) {
                coroutineContext.ensureActive()
                val elapsed = (System.nanoTime() - began) / 1_000_000
                if (elapsed >= waitMillis) break
                // More than once, because nothing on the way tells anyone when a packet is lost.
                if (asked < TIMES && elapsed >= asked * waitMillis / (TIMES + 1)) {
                    asked++
                    for (target in targets) send(socket, DatagramPacket(question, question.size, target, port))
                }
                val packet = DatagramPacket(ByteArray(MAX_ANSWER), MAX_ANSWER)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val from = packet.address?.hostAddress ?: continue
                emit(Answer(from, packet.data.copyOf(packet.length)))
            }
        }
    }.flowOn(Dispatchers.IO)

    /** One network that can't be asked, such as a VPN's, doesn't stop the others being asked. */
    private fun send(socket: DatagramSocket, packet: DatagramPacket) {
        try {
            socket.send(packet)
        } catch (e: IOException) {
            Log.i(TAG, "Couldn't ask one of the networks: ${e.message}")
        }
    }

    /** The address that reaches everybody, for each network this device is on. */
    private fun everyone(): List<InetAddress> {
        val found = LinkedHashSet<InetAddress>()
        try {
            for (network in NetworkInterface.getNetworkInterfaces()) {
                if (!network.isUp || network.isLoopback) continue
                network.interfaceAddresses.mapNotNullTo(found) { it.broadcast }
            }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't list the networks", e)
        }
        return found.ifEmpty { listOf(InetAddress.getByName("255.255.255.255")) }.toList()
    }

    private const val TAG = "LanBroadcast"
    private const val PATIENCE_MILLIS = 150
    private const val TIMES = 3
    private const val MAX_ANSWER = 4_096
}
