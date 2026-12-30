/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import com.google.common.truth.Truth.assertThat
import java.net.Socket
import java.net.URI
import org.junit.Test

class FakeStationTest {
    @Test
    fun `replacing closed streams does not report an overlap`() {
        FakeStation().use { station ->
            repeat(20) { id ->
                listen(station, id).use {
                    assertThat(station.open.get()).isEqualTo(1)
                }
            }
            assertThat(station.mostOpen.get()).isEqualTo(1)
        }
    }

    @Test
    fun `real overlaps are counted and closing the station ends accepted streams`() {
        FakeStation().use { station ->
            listen(station, 1).use {
                listen(station, 2).use {
                    assertThat(station.open.get()).isEqualTo(2)
                    assertThat(station.mostOpen.get()).isEqualTo(2)
                    station.close()
                    assertThat(station.open.get()).isEqualTo(0)
                    assertThat(station.mostOpen.get()).isEqualTo(2)
                }
            }
        }
    }

    private fun listen(station: FakeStation, id: Int): Socket {
        val socket = Socket("127.0.0.1", URI(station.url).port)
        try {
            socket.soTimeout = 5_000
            socket.getOutputStream().write("GET /$id HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray(Charsets.US_ASCII))
            val response = socket.getInputStream().bufferedReader()
            assertThat(response.readLine()).isEqualTo("HTTP/1.1 200 OK")
            while (response.readLine().isNotEmpty()) Unit
            return socket
        } catch (problem: Throwable) {
            socket.close()
            throw problem
        }
    }
}
