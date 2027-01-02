/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.content.Context
import app.opentv.backup.BackupCodec
import app.opentv.core.AppSettings
import app.opentv.core.PlayerAction
import app.opentv.core.PlayerButton
import app.opentv.core.PlayerPress
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The full-screen player's remappable buttons: what they do untouched, and that a choice sticks. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PlayerButtonsTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun reset() {
        AppSettings.get(context).resetPlayerButtons()
    }

    @Test
    fun `untouched buttons do what they always did`() {
        assertThat(AppSettings.get(context).playerButtons.value).containsExactly(
            PlayerButton.UP, PlayerAction.PREVIOUS_CHANNEL,
            PlayerButton.DOWN, PlayerAction.NEXT_CHANNEL,
            PlayerButton.LEFT, PlayerAction.CHANNEL_LIST,
            PlayerButton.RIGHT, PlayerAction.QUALITY,
            PlayerButton.OK, PlayerAction.SHOW_CONTROLS,
            PlayerButton.MENU, PlayerAction.INFO,
        )
    }

    @Test
    fun `remapping one button leaves the others alone`() {
        val settings = AppSettings.get(context)

        settings.setPlayerButton(PlayerButton.LEFT, PlayerAction.REWIND)

        assertThat(settings.playerButtons.value[PlayerButton.LEFT]).isEqualTo(PlayerAction.REWIND)
        assertThat(settings.playerButtons.value[PlayerButton.RIGHT]).isEqualTo(PlayerAction.QUALITY)
        // Stored as text, which is what a backup carries and the next launch reads.
        assertThat(settings.rawPreferences()["player_button_left"]).isEqualTo("REWIND")
    }

    @Test
    fun `reset puts every button back and forgets the choices`() {
        val settings = AppSettings.get(context)
        PlayerButton.entries.forEach { settings.setPlayerButton(it, PlayerAction.NOTHING) }

        settings.resetPlayerButtons()

        PlayerButton.entries.forEach {
            assertThat(settings.playerButtons.value[it]).isEqualTo(it.defaultAction)
            assertThat(settings.rawPreferences()).doesNotContainKey(it.storageKey)
        }
    }

    @Test
    fun `every stored action reads back, and an unknown one falls back to the default`() {
        PlayerAction.entries.forEach {
            assertThat(PlayerButton.LEFT.actionFromStoredValue(it.name)).isEqualTo(it)
        }
        assertThat(PlayerButton.LEFT.actionFromStoredValue("FROM_THE_FUTURE")).isEqualTo(PlayerAction.CHANNEL_LIST)
        assertThat(PlayerButton.RIGHT.actionFromStoredValue(null)).isEqualTo(PlayerAction.QUALITY)
    }

    @Test
    fun `holding a button only repeats channel steps and skips`() {
        assertThat(PlayerAction.entries.filter { it.repeats }).containsExactly(
            PlayerAction.PREVIOUS_CHANNEL, PlayerAction.NEXT_CHANNEL, PlayerAction.REWIND, PlayerAction.FORWARD,
        )
    }

    @Test
    fun `holding a switch does it once, holding a step keeps going`() {
        assertThat(PlayerAction.PLAY_PAUSE.allowed(isRepeat = false, locked = false)).isTrue()
        assertThat(PlayerAction.PLAY_PAUSE.allowed(isRepeat = true, locked = false)).isFalse()
        assertThat(PlayerAction.REWIND.allowed(isRepeat = true, locked = false)).isTrue()
    }

    @Test
    fun `behind the PIN pad nothing touches playback, but you can still leave the channel`() {
        val allowed = PlayerAction.entries.filter { it.allowed(isRepeat = false, locked = true) }

        assertThat(allowed).containsNoneOf(
            PlayerAction.REWIND, PlayerAction.FORWARD, PlayerAction.PLAY_PAUSE, PlayerAction.QUALITY,
        )
        assertThat(allowed).containsAtLeast(
            PlayerAction.PREVIOUS_CHANNEL, PlayerAction.NEXT_CHANNEL, PlayerAction.CHANNEL_LIST, PlayerAction.LAST_CHANNEL,
        )
    }

    @Test
    fun `a backup carries the choices to another device`() {
        val settings = AppSettings.get(context)
        settings.setPlayerButton(PlayerButton.LEFT, PlayerAction.REWIND)

        val saved = BackupCodec.exportPreferences(settings.rawPreferences(), includeSecrets = false)

        assertThat(BackupCodec.restorePreferences(saved, emptyMap())["player_button_left"]).isEqualTo("REWIND")
    }

    @Test
    fun `up down and menu keep their job while the control bar is showing`() {
        assertThat(PlayerButton.entries.filter { it.worksWithControls })
            .containsExactly(PlayerButton.UP, PlayerButton.DOWN, PlayerButton.MENU)
    }

    @Test
    fun `an early repeat does not trigger a tap and a hold runs once even across a panel change`() {
        val press = PlayerPress(PlayerButton.OK, PlayerAction.SHOW_CONTROLS, PlayerAction.CHANNEL_LIST, 500)
        assertThat(press.resolve(100, false, false, false)).isNull()
        assertThat(press.resolve(500, false, false, false)).isEqualTo(PlayerAction.CHANNEL_LIST)
        assertThat(press.resolve(600, false, true, false)).isNull()
        assertThat(press.resolve(650, true, false, false)).isNull()
    }

    @Test
    fun `support remotes with no repeats or a long press flag and ignore cancelled keys`() {
        fun press() = PlayerPress(PlayerButton.MENU, PlayerAction.INFO, PlayerAction.NOTHING, 500)
        assertThat(press().resolve(499, true, false, false)).isEqualTo(PlayerAction.INFO)
        assertThat(press().resolve(500, true, false, false)).isEqualTo(PlayerAction.NOTHING)
        assertThat(press().resolve(400, false, true, false)).isEqualTo(PlayerAction.NOTHING)
        assertThat(press().resolve(510, true, false, true)).isNull()
    }

    @Test
    fun `hold overrides survive backup and can be removed separately or reset together`() {
        val settings = AppSettings.get(context)
        assertThat(settings.playerHolds.value).isEmpty()
        settings.setPlayerButton(PlayerButton.OK, PlayerAction.NOTHING)
        settings.setPlayerButton(PlayerButton.MENU, PlayerAction.LAST_CHANNEL)
        settings.setPlayerHold(PlayerButton.MENU, PlayerAction.NOTHING)
        settings.setPlayerHold(PlayerButton.OK, PlayerAction.CHANNEL_LIST)
        assertThat(settings.playerButtons.value[PlayerButton.OK]).isEqualTo(PlayerAction.SHOW_CONTROLS)
        val saved = BackupCodec.exportPreferences(settings.rawPreferences(), includeSecrets = false)
        assertThat(BackupCodec.restorePreferences(saved, emptyMap())["player_button_ok_hold"]).isEqualTo("CHANNEL_LIST")
        settings.setPlayerHold(PlayerButton.MENU, null)
        assertThat(settings.playerButtons.value[PlayerButton.MENU]).isEqualTo(PlayerAction.LAST_CHANNEL)
        assertThat(settings.playerHolds.value).containsExactly(PlayerButton.OK, PlayerAction.CHANNEL_LIST)
        settings.resetPlayerButtons()
        assertThat(settings.playerHolds.value).isEmpty()
        assertThat(settings.rawPreferences()).doesNotContainKey(PlayerButton.OK.holdKey)
    }
}
