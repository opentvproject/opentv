/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.model.SourceKind
import app.opentv.data.remote.LanBroadcast
import app.opentv.data.remote.Nearby
import app.opentv.data.remote.server.JellyfinNearby
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Jellyfin and Emby servers that answer when they are called on the home network. */
class JellyfinNearbyTest {

    private val questions = ArrayList<String>()

    private fun found(kind: SourceKind, vararg answers: Pair<String, String>): List<Nearby> = runBlocking {
        JellyfinNearby.ask(kind) { question ->
            questions += question.decodeToString()
            answers.map { (from, text) -> LanBroadcast.Answer(from, text.toByteArray()) }.asFlow()
        }.toList()
    }

    private val attic = """{"Address":"http://192.168.1.5:8096","Id":"c0a80105","Name":"Attic","EndpointAddress":null}"""

    @Test
    fun `each kind of server is called by its own name`() {
        found(SourceKind.JELLYFIN)
        found(SourceKind.EMBY)
        assertThat(questions).containsExactly("who is JellyfinServer?", "who is EmbyServer?").inOrder()
    }

    @Test
    fun `a server is listed once, however often it answers`() {
        val shed = """{"Address":"https://shed.example/media/","Id":"c0a80106","Name":"Shed"}"""
        assertThat(found(SourceKind.JELLYFIN, "192.168.1.5" to attic, "192.168.1.6" to shed, "192.168.1.5" to attic)).containsExactly(
            Nearby("c0a80105", "Attic", "http://192.168.1.5:8096"),
            Nearby("c0a80106", "Shed", "https://shed.example/media", answeredFrom = "http://192.168.1.6:443"),
        ).inOrder()
    }

    @Test
    fun `a server in a container can be reached where its answer came from`() {
        val inside = attic.replace("192.168.1.5:8096", "172.17.0.2:8920")
        assertThat(found(SourceKind.JELLYFIN, "192.168.1.5" to inside).single())
            .isEqualTo(Nearby("c0a80105", "Attic", "http://172.17.0.2:8920", answeredFrom = "http://192.168.1.5:8920"))
    }

    @Test
    fun `an answer without an address or a name still leads somewhere`() {
        assertThat(found(SourceKind.EMBY, "192.168.1.5" to """{"Id":"c0a80105"}"""))
            .containsExactly(Nearby("c0a80105", "192.168.1.5", "http://192.168.1.5:8096"))
    }

    @Test
    fun `what isn't an answer is left out`() {
        assertThat(found(SourceKind.JELLYFIN, "192.168.1.9" to "hello", "192.168.1.9" to "[1]", "192.168.1.9" to """{"Name":"x"}""", "192.168.1.9" to ""))
            .isEmpty()
    }
}
