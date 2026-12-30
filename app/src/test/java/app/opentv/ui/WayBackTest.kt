/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** After Back, a remote's highlight is on what was opened, and not in the menu. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w411dp-h891dp")
class WayBackTest {

    @get:Rule
    val screen = ComposeScreen()

    private var isAway by mutableStateOf(false)
    private var highlighted: String? = null
    private val leaving = mutableMapOf<String, () -> Unit>()

    @Composable
    private fun Card(name: String) {
        val back = rememberWayBack()
        leaving[name] = back.leave
        Text(name, Modifier.height(48.dp).focusRequester(back.focus).onFocusChanged { if (it.isFocused) highlighted = name }.focusable())
    }

    /** How many cards have been loaded. */
    private var loaded by mutableStateOf(40)
    private var patience = 60_000L

    @Composable
    private fun Page() = ComesBack(patience) {
        val list = rememberLazyListState()
        Column {
            Card("Search")
            LazyColumn(state = list) {
                items(loaded, key = { "card$it" }) { Card("Card $it") }
            }
        }
    }

    /** The pages as the app's navigation keeps them. */
    private fun start() = screen.show {
        val pages = rememberSaveableStateHolder()
        if (isAway) Text("Elsewhere") else pages.SaveableStateProvider("page") { Page() }
    }

    private fun leaveBy(name: String, opened: Boolean = false) {
        if (!opened) leaving.getValue(name)()
        isAway = true
        screen.settle()
        assertThat(screen.texts()).containsExactly("Elsewhere")
        highlighted = null
        isAway = false
        screen.settle()
    }

    @Test
    fun `the card that was opened has it again`() {
        start()
        assertThat(highlighted).isNull()
        leaveBy("Card 7")
        assertThat(highlighted).isEqualTo("Card 7")
        leaveBy("Card 3")
        assertThat(highlighted).isEqualTo("Card 3")
        leaveBy("Search")
        assertThat(highlighted).isEqualTo("Search")
    }

    @Test
    fun `nothing takes it when the page is opened afresh`() {
        start()
        isAway = true
        screen.settle()
        isAway = false
        screen.settle()
        assertThat(highlighted).isNull()
    }

    @Test
    fun `a card that takes a moment to load gets it`() {
        start()
        loaded = 0
        leaveBy("Card 5")
        assertThat(highlighted).isNull()
        loaded = 40
        screen.settle()
        assertThat(highlighted).isEqualTo("Card 5")
    }

    /** The page is still fading away when it stops waiting for the card of the time before. */
    @Test
    fun `a card opened as soon as the page was there has it again as well`() {
        patience = 1_000
        start()
        leaving.getValue("Card 7")()
        Thread.sleep(1_100)
        screen.settle()
        patience = 60_000
        leaveBy("Card 7", opened = true)
        assertThat(highlighted).isEqualTo("Card 7")
    }

    /** Back, pressed twice in a row: what the page in between was waiting for comes when the one below is back. */
    @Test
    fun `a page on its way out leaves the highlight alone`() {
        val page = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        page.lifecycle.currentState = Lifecycle.State.CREATED
        screen.show {
            CompositionLocalProvider(LocalLifecycleOwner provides page) {
                val button = remember { FocusRequester() }
                Text("Watch now", Modifier.focusRequester(button).onFocusChanged { if (it.isFocused) highlighted = "Watch now" }.focusable())
                TakesHighlight(Unit) { button.requestFocus() }
            }
        }
        Thread.sleep(200)
        screen.settle()
        assertThat(highlighted).isNull()

        // Nor does it miss its turn if the app wasn't in front just then.
        page.lifecycle.currentState = Lifecycle.State.STARTED
        screen.settle()
        assertThat(highlighted).isEqualTo("Watch now")
    }

    /** By then it is somewhere else on the page, where the viewer has moved it. */
    @Test
    fun `a card that comes much later doesn't take it`() {
        patience = 1
        start()
        loaded = 0
        leaveBy("Card 5")
        Thread.sleep(100)
        screen.settle()
        loaded = 40
        screen.settle()
        assertThat(screen.texts()).contains("Card 5")
        assertThat(highlighted).isNull()
    }
}
