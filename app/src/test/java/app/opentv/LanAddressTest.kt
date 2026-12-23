/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.pairing.LanAddress
import app.opentv.pairing.LanAddress.Candidate
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LanAddressTest {

    private fun best(vararg all: Candidate): String? {
        // Whatever order Android lists them in.
        val found = setOf(LanAddress.best(all.toList()), LanAddress.best(all.reversed()))
        assertThat(found).hasSize(1)
        return found.single()
    }

    private val wifi = Candidate("wlan0", "192.168.1.20")

    @Test
    fun `the home network's address wins over the mobile network's and a VPN's`() {
        for (other in listOf(
            Candidate("rmnet_data0", "10.45.3.2"),
            Candidate("v4-rmnet_data1", "192.0.0.4"),
            Candidate("ccmni1", "100.84.2.1"),
            Candidate("tun0", "10.8.0.2", tunnel = true),
            Candidate("tailscale0", "100.127.202.74"),
            Candidate("wlan1", "169.254.7.7"),
            Candidate("dummy0", "10.0.0.9"),
            Candidate("lo", "127.0.0.1"),
            Candidate("wlan0", "fe80::1%wlan0"),
        )) assertThat(best(wifi, other)).isEqualTo("192.168.1.20")
    }

    @Test
    fun `without one the next best is still something`() {
        assertThat(best(Candidate("tun0", "100.90.1.1", tunnel = true), Candidate("wlan0", "169.254.7.7"))).isEqualTo("100.90.1.1")
        assertThat(best(Candidate("weird7", "10.1.1.1"), Candidate("tun0", "10.8.0.2", tunnel = true))).isEqualTo("10.1.1.1")
        assertThat(best(Candidate("eth0", "172.20.0.4"))).isEqualTo("172.20.0.4")
        assertThat(best(Candidate("eth0", "81.2.69.142"))).isNull()
        assertThat(best()).isNull()
    }
}
