/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.remote.LanBroadcast
import com.google.common.truth.Truth.assertThat
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test

/** A question put to everything on the network. Here the network is this machine alone. */
class LanBroadcastTest {

    private val here = InetAddress.getByName("127.0.0.1")
    private val device = DatagramSocket(0, here)
    private val heard = CopyOnWriteArrayList<String>()

    @After
    fun tearDown() = device.close()

    /** Something on the network that gives [answers] whenever it is asked. */
    private fun answering(vararg answers: String) = thread(isDaemon = true) {
        while (true) {
            val packet = DatagramPacket(ByteArray(500), 500)
            try {
                device.receive(packet)
            } catch (_: SocketException) {
                return@thread
            }
            heard += String(packet.data, 0, packet.length)
            for (answer in answers) device.send(DatagramPacket(answer.toByteArray(), answer.length, packet.socketAddress))
        }
    }

    private fun ask(waitMillis: Long) = LanBroadcast.ask("who is there?".toByteArray(), device.localPort, waitMillis) { listOf(here) }

    @Test
    fun `every answer is passed on, with where it came from`() = runBlocking<Unit> {
        answering("first", "second")
        val answers = ask(400).toList()
        assertThat(answers.map { it.data.decodeToString() }.distinct()).containsExactly("first", "second").inOrder()
        assertThat(answers.map { it.from }.distinct()).containsExactly("127.0.0.1")
        // More than once, because a packet can get lost on the way.
        assertThat(heard).containsExactly("who is there?", "who is there?", "who is there?")
    }

    @Test
    fun `an answer doesn't have to wait for the others`() = runBlocking<Unit> {
        answering("here")
        val took = measureTimeMillis { assertThat(ask(20_000).first().data.decodeToString()).isEqualTo("here") }
        assertThat(took).isLessThan(5_000)
    }

    @Test
    fun `silence comes to an end`() = runBlocking<Unit> {
        val took = measureTimeMillis { assertThat(ask(300).toList()).isEmpty() }
        assertThat(took).isIn(com.google.common.collect.Range.closed(300L, 5_000L))
    }
}
