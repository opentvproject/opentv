/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A Plex server that an account can use, as plex.tv lists it. */
data class PlexServer(
    val name: String,
    /** The server's own id, its `machineIdentifier`. */
    val id: String,
    /** Opens this server for this account. Not the account's own token. */
    val accessToken: String,
    /** False when somebody else shares it with this account. */
    val owned: Boolean,
    val connections: List<PlexConnection>,
    /** The owner has switched off plain http. */
    val httpsRequired: Boolean = false,
)

/** One way to reach a [PlexServer]. */
data class PlexConnection(
    /** The whole address: as a rule https, on a `plex.direct` name the server has a certificate for. */
    val uri: String,
    val protocol: String,
    /** The bare IP address (or host name) behind [uri]. */
    val address: String,
    val port: Int,
    /** On the server's own network. */
    val local: Boolean,
    /** Through Plex's relay. It works when nothing else does, but it is slow. */
    val relay: Boolean,
)

/** Which of a server's addresses to use, and which of them may see a token. */
internal object PlexConnections {

    /** How long one address gets to answer. A live server needs a fraction of this. */
    const val LIMIT_MILLIS = 5_000L

    /** How much longer the better addresses get once a lesser one has answered. */
    const val GRACE_MILLIS = 1_500L

    /**
     * Whether a token may be sent to [url]. Over https, always. Over plain http anybody on the way
     * can read it, so only when the way is no longer than the user's own network.
     */
    fun mayCarryToken(url: HttpUrl): Boolean = url.isHttps || isPrivate(url.host)

    /**
     * Whether [host] is an address that stays on the local network: 10/8, 172.16/12, 192.168/16,
     * 169.254/16, fc00::/7, fe80::/10 or this device itself.
     *
     * It goes by the text alone. A name is never looked up, since it can point somewhere else by
     * the time the request is made; whatever isn't plainly a private address doesn't count as one.
     */
    fun isPrivate(host: String): Boolean {
        if (host.equals("localhost", ignoreCase = true)) return true
        if (':' in host) return isPrivateV6(host)
        val parts = host.split('.').map { part ->
            // "010" and "0x0a" are numbers to some resolvers, and not the same ones to all of them.
            part.toIntOrNull()?.takeIf { it in 0..255 && it.toString() == part } ?: return false
        }
        if (parts.size != 4) return false
        val (first, second) = parts
        return first == 10 || first == 127 ||
            (first == 172 && second in 16..31) ||
            (first == 192 && second == 168) ||
            (first == 169 && second == 254)
    }

    private fun isPrivateV6(host: String): Boolean {
        val address = host.removePrefix("[").removeSuffix("]")
        if (address == "::1") return true
        val first = address.substringBefore(':').toIntOrNull(16) ?: return false
        return (first and 0xFE00) == 0xFC00 || (first and 0xFFC0) == 0xFE80
    }

    /**
     * The addresses worth trying for [server], best first: on the same network, then across the
     * internet, then through Plex's relay.
     *
     * A local server is offered a second time as plain http on its bare address. The https one is a
     * `plex.direct` name, and plenty of home routers refuse to look up a name that leads back into
     * the house.
     */
    fun inOrder(server: PlexServer): List<String> {
        val (relayed, direct) = server.connections.partition { it.relay }
        val (local, remote) = direct.partition { it.local }
        val addresses = whole(local) + local.mapNotNull(::plain) + whole(remote) + whole(relayed)
        return addresses
            .filter { mayCarryToken(it) && (it.isHttps || !server.httpsRequired) }
            .map { it.toString().trimEnd('/') }
            .distinct()
    }

    private fun whole(connections: List<PlexConnection>): List<HttpUrl> =
        connections.mapNotNull { it.uri.toHttpUrlOrNull() }.sortedByDescending { it.isHttps }

    private fun plain(connection: PlexConnection): HttpUrl? = try {
        HttpUrl.Builder().scheme("http").host(connection.address).port(connection.port).build()
    } catch (e: IllegalArgumentException) {
        null
    }

    /**
     * Asks every address at once and returns the best one for which [isRight] holds, or null.
     *
     * [addresses] come best first, but the first to answer often isn't the best: a server on the
     * same network can also be reached the long way round. So once one has answered, the better ones
     * get a moment more. Not longer, because a server lists every network it is on, Docker's and a
     * VPN's included, and most of those never answer anybody.
     */
    suspend fun choose(addresses: List<String>, isRight: suspend (String) -> Boolean): String? = coroutineScope {
        val answers = Channel<Pair<Int, Boolean>>(Channel.UNLIMITED)
        addresses.forEachIndexed { place, address ->
            launch { answers.send(place to (withTimeoutOrNull(LIMIT_MILLIS) { isRight(address) } == true)) }
        }
        val waitingFor = addresses.indices.toMutableSet()
        var best = addresses.size
        suspend fun hearNext() {
            val (place, right) = answers.receive()
            waitingFor -= place
            if (right && place < best) best = place
        }
        while (waitingFor.isNotEmpty() && best == addresses.size) hearNext()
        withTimeoutOrNull(GRACE_MILLIS) { while (waitingFor.any { it < best }) hearNext() }
        coroutineContext.cancelChildren()
        addresses.getOrNull(best)
    }
}
