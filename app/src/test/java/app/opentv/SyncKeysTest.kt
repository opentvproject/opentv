/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.PortalTitle
import app.opentv.sync.SyncKeys
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SyncKeysTest {

    private fun server(url: String, id: String? = "abc") = Source(name = "Attic", kind = SourceKind.JELLYFIN, url = url, serverId = id)

    @Test
    fun `a film on a server is the same film at the server's other address`() {
        val home = SyncKeys.key("http://192.168.1.5:8096/Videos/f1/stream.mkv", listOf(server("http://192.168.1.5:8096")))
        val away = SyncKeys.key("https://tv.example/jellyfin/Videos/f1/stream.mkv", listOf(server("https://tv.example/jellyfin")))
        assertThat(away).isEqualTo(home)
    }

    @Test
    fun `another server's film with the same number is another film`() {
        val one = SyncKeys.key("http://nas/Videos/f1/stream.mkv", listOf(server("http://nas")))
        val two = SyncKeys.key("http://nas/Videos/f1/stream.mkv", listOf(server("http://nas", id = "other")))
        assertThat(two).isNotEqualTo(one)
    }

    @Test
    fun `everything else keeps the key that older versions and the Apple app give it`() {
        val url = "http://provider.invalid:8080/movie/alice/secret/4242.mp4"
        assertThat(SyncKeys.key(url, listOf(server("http://provider.invalid")))).isEqualTo(SyncKeys.key(url))
        assertThat(SyncKeys.key("http://nas/Videos/f1/stream.mkv", listOf(server("http://nas", id = null))))
            .isEqualTo(SyncKeys.key("http://nas/Videos/f1/stream.mkv"))
        assertThat(SyncKeys.key("", listOf(server("http://nas")))).isEmpty()
    }

    private fun portal(id: Long, url: String, mac: String = "00:1A:79:00:00:01") =
        Source(id = id, name = "Portal", kind = SourceKind.STALKER, url = url, macAddress = mac)

    @Test
    fun `what a portal has is the same on a device that numbers its providers differently`() {
        val here = listOf(portal(1, "http://portal.invalid/c/"))
        val there = listOf(server("http://nas"), portal(7, "http://Portal.invalid:80/stalker_portal/c", "00:1a:79:00:00:01 "))
        for ((mine, theirs) in listOf(
            "stalker://1/4242" to "stalker://7/4242",
            PortalTitle(1, "2301", cmd = "one").address to PortalTitle(7, "2301", cmd = "other").address,
            PortalTitle(1, "88", number = 3, seasonId = "2", episodeId = "9").address to PortalTitle(7, "88", number = 3, seasonId = "2", episodeId = "9").address,
        )) {
            assertThat(SyncKeys.key(mine, here)).isEqualTo(SyncKeys.key(theirs, there))
        }
    }

    @Test
    fun `another portal's, another box's and another episode are others`() {
        val address = PortalTitle(1, "88", number = 3).address
        val key = SyncKeys.key(address, listOf(portal(1, "http://portal.invalid")))
        assertThat(SyncKeys.key(address, listOf(portal(1, "http://other.invalid")))).isNotEqualTo(key)
        assertThat(SyncKeys.key(address, listOf(portal(1, "http://portal.invalid", "00:1A:79:00:00:02")))).isNotEqualTo(key)
        assertThat(SyncKeys.key(PortalTitle(1, "88", number = 4).address, listOf(portal(1, "http://portal.invalid")))).isNotEqualTo(key)
        assertThat(SyncKeys.key("stalker://1/88", listOf(portal(1, "http://portal.invalid")))).isNotEqualTo(key)
        // Nothing of the login shows, and one whose provider is gone still gets a key.
        assertThat(key).matches("[0-9a-f]{32}")
        assertThat(SyncKeys.key(address, emptyList())).isEqualTo(SyncKeys.key(address))
    }
}
