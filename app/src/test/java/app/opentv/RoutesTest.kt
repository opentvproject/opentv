/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Names and addresses reach the page they are meant for as they were. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class RoutesTest {
    @get:Rule val screen = ComposeScreen()

    private val names = listOf(
        "100% Wolf", "Romeo + Juliet", "50/50", "Mr. & Mrs. Smith", "What's Up, Doc?", "#Alive", "S.W.A.T. = 1", "C++ %41 %2B",
        "Ирония судьбы", "となりのトトロ", "", "a\nb",
    )
    private val addresses = listOf(
        "http://tv.invalid/movie/ada/pa%23ss%2Fword/7.mkv",
        "https://files.invalid/d/AB+C/The%20Film%20%5B1080p%5D+x.mkv?token=a%2Bb%2Fc%3D%3D&e=1#x",
        "nfs://nas:2049/%2Fvolume1%2Fvideo/OpenTV/News - 100%.ts",
        "http://tv.invalid/1.ts|Referer=https%3A%2F%2Ftv.invalid%2F%3Fa%3D1%26b%3D2&User-Agent=A%2FB",
        "stalker://ffmpeg%20http%3A%2F%2Flocalhost%2Fch%2F1_",
    )

    @Test
    fun `nothing in a name or an address gets lost on the way to a page`() {
        lateinit var nav: NavHostController
        lateinit var here: NavBackStackEntry
        screen.show {
            nav = rememberNavController()
            NavHost(nav, startDestination = "start") {
                composable("start") { here = it }
                composable(Routes.VOD_PLAYER) { here = it }
                composable(Routes.PERSON) { here = it }
                composable(Routes.SEARCH) { here = it }
            }
        }
        fun go(route: String): NavBackStackEntry {
            nav.navigate(route)
            screen.settle()
            return here
        }
        for (name in names) {
            assertThat(go(Routes.person(name)).text("name")).isEqualTo(name)
            assertThat(go(Routes.search(name, voice = true)).run { text("q") to text("voice") }).isEqualTo(name to "1")
        }
        for (address in addresses) for (name in names) {
            val page = go(Routes.vodPlayer("movie:7", address, name, "VLC/3.0 (a; b) +%"))
            assertThat(listOf("key", "url", "title", "ua").map(page::text))
                .containsExactly("movie:7", address, name, "VLC/3.0 (a; b) +%").inOrder()
            assertThat(page.text("on")).isEqualTo("false")
        }
        assertThat(go(Routes.vodPlayer("ep:7", addresses.first(), "", "", goingOn = true)).text("on")).isEqualTo("true")
    }
}
