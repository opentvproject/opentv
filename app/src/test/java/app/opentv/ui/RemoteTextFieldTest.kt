/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import app.opentv.core.AppSettings
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app's text box, on a phone and with a remote. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w411dp-h891dp")
class RemoteTextFieldTest {
    @get:Rule val screen = ComposeScreen()

    private val settings by lazy { AppSettings.get(screen.activity) }
    private val before by lazy { settings.appMode.value }
    private var text by mutableStateOf("")
    private var second by mutableStateOf("")
    private val first = FocusRequester()
    private var submitted = 0

    @Before fun remember() { before }
    @After fun restore() = settings.setAppMode(before)

    /** Two boxes, one above the other, the second with something that Enter does. */
    private fun show(mode: AppSettings.AppMode, change: (String) -> Unit = { text = it }) {
        settings.setAppMode(mode)
        screen.show {
            Column {
                RemoteTextField(text, change, Modifier.focusRequester(first), singleLine = true)
                RemoteTextField(second, { second = it }, singleLine = true, onSubmit = { submitted++ })
            }
        }
        first.requestFocus()
        screen.settle()
    }

    private fun key(code: Int, vararg actions: Int = intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
        actions.forEach { screen.activity.dispatchKeyEvent(KeyEvent(it, code)) }
        screen.settle()
    }

    @Test fun `what is in the box is typed on at its end`() {
        text = "The Genera"
        show(AppSettings.AppMode.PHONE)
        screen.type("l")
        assertThat(text).isEqualTo("The General")
        key(KeyEvent.KEYCODE_DEL)
        assertThat(text).isEqualTo("The Genera")
    }

    @Test fun `with a remote too, once the box is open`() {
        text = "The Genera"
        show(AppSettings.AppMode.TV)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        screen.type("l")
        assertThat(text).isEqualTo("The General")
        key(KeyEvent.KEYCODE_DEL)
        assertThat(text).isEqualTo("The Genera")
    }

    @Test fun `filled in by the page later on`() {
        show(AppSettings.AppMode.TV)
        text = "http://tv.example"
        screen.settle()
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        screen.type("/")
        assertThat(text).isEqualTo("http://tv.example/")
    }

    @Test fun `a page may refuse what is typed`() {
        show(AppSettings.AppMode.PHONE) { new -> text = new.filter(Char::isDigit) }
        screen.type("1")
        screen.type("a")
        assertThat(text).isEqualTo("1")
        screen.type("a")
        screen.type("2")
        assertThat(text).isEqualTo("12")
    }

    @Test fun `the cursor stays where it was put`() {
        text = "13"
        show(AppSettings.AppMode.PHONE)
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        screen.type("2")
        assertThat(text).isEqualTo("123")
        screen.type("x")
        assertThat(text).isEqualTo("12x3")
    }

    @Test fun `Enter counts only in the box it was pressed in`() {
        show(AppSettings.AppMode.PHONE)
        // Held in the first box while the page moves on to the second.
        key(KeyEvent.KEYCODE_TAB)
        key(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP)
        assertThat(submitted).isEqualTo(0)
        key(KeyEvent.KEYCODE_ENTER)
        assertThat(submitted).isEqualTo(1)
    }
}
