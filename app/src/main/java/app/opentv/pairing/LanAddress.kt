/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.pairing

import android.util.Log
import java.net.NetworkInterface

/** The address at which the other devices at home reach this one: what the small servers here show. */
internal object LanAddress {

    /** An address this device has. [tunnel]: on a line to one other end, as a VPN's is. */
    data class Candidate(val network: String, val address: String, val tunnel: Boolean = false)

    /** Goes through the interfaces instead of asking ConnectivityManager, because television boxes are often on a cable, sometimes on both. */
    fun find(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { nic -> nic.inetAddresses.toList().map { Candidate(nic.name.orEmpty(), it.hostAddress.orEmpty(), nic.isPointToPoint) } }
    }.onFailure { Log.w("OpenTV", "Could not list the network's addresses", it) }.getOrDefault(emptyList()).let(::best)

    /**
     * A phone has an address from its mobile network as well, and one from a VPN. Those are private ones
     * too, and nobody at home gets anywhere with them.
     */
    fun best(all: List<Candidate>): String? = all
        .filter { ':' !in it.address && !it.address.startsWith("127.") && PairingHttp.isPrivateAddress(it.address) }
        .minByOrNull { candidate ->
            when {
                // Self-assigned: there was no answer from a router.
                candidate.address.startsWith("169.254.") -> 3
                candidate.tunnel || AWAY.any { candidate.network.startsWith(it) } -> 2
                // A tailnet's, or that of a provider without enough addresses.
                candidate.address.startsWith("100.") -> 2
                HOME.any { candidate.network.startsWith(it) } -> 0
                else -> 1
            }
        }?.address

    private val HOME = listOf("wlan", "eth", "swlan", "ap", "br", "en")
    private val AWAY = listOf("rmnet", "v4-", "ccmni", "pdp", "wwan", "tun", "tap", "ppp", "wg", "ipsec")
}
