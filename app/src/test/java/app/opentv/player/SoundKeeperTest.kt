/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import app.opentv.player.SoundFocus.Change
import app.opentv.player.SoundFocus.Change.GAINED
import app.opentv.player.SoundFocus.Change.INTERRUPTED
import app.opentv.player.SoundFocus.Change.LOST
import app.opentv.player.SoundFocus.Change.QUIETER
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Who in the app has the sound, and what becomes of it when another app wants it (issue #151). */
class SoundKeeperTest {
    /** Android: what it was asked, in order, and what it answers. */
    private class Device : SoundFocus {
        override var onChange: (Change) -> Unit = {}
        val asked = mutableListOf<String>()
        var grants = true

        override fun request(): Boolean {
            asked += "ask"
            return grants
        }

        override fun release() {
            asked += "give back"
        }
    }

    private val device = Device()
    private val keeper = SoundKeeper(device)

    private inner class Player(override val pauses: Boolean) : SoundKeeper.Voice {
        var volume = 0f
        var playing = false
        val heard: Boolean get() = playing && volume > 0f

        fun play() {
            playing = true
            keeper.start(this)
        }

        fun pause() {
            playing = false
            keeper.pause(this)
        }

        override fun setLoudness(loudness: Float) {
            volume = loudness
        }

        override fun onTaken() {
            if (pauses) pause()
        }

        override fun onBack() {
            if (pauses) play()
        }
    }

    /** Full screen, with its pause button. */
    private val film = Player(pauses = true)

    /** A tile of Multiview, or the guide's preview. */
    private val tile = Player(pauses = false)
    private val otherTile = Player(pauses = false)

    private fun moveToOtherTile() {
        otherTile.play()
        tile.volume = 0f
        keeper.stop(tile)
    }

    @Test
    fun `what starts to play asks once, and gives the sound back when it stops`() {
        film.play()
        assertThat(film.heard).isTrue()
        // The next channel, in the same player.
        film.play()
        assertThat(device.asked).containsExactly("ask")
        keeper.stop(film)
        assertThat(device.asked).containsExactly("ask", "give back").inOrder()
    }

    @Test
    fun `nothing is given back for what never was heard`() {
        keeper.pause(tile)
        keeper.stop(tile)
        assertThat(device.asked).isEmpty()
    }

    @Test
    fun `a pause gives the sound back, and going on asks for it again`() {
        film.play()
        film.pause()
        film.play()
        assertThat(device.asked).containsExactly("ask", "give back", "ask").inOrder()
        assertThat(film.heard).isTrue()
    }

    @Test
    fun `from tile to tile the sound never leaves the app`() {
        tile.play()
        moveToOtherTile()
        assertThat(otherTile.heard).isTrue()
        assertThat(device.asked).containsExactly("ask")
    }

    // ---- Another app starts to play ----

    @Test
    fun `music from another app pauses the film, until the viewer lets it go on`() {
        film.play()
        device.onChange(LOST)
        assertThat(film.playing).isFalse()
        device.onChange(GAINED)
        assertThat(film.playing).isFalse()

        film.play()
        assertThat(film.heard).isTrue()
        assertThat(device.asked.last()).isEqualTo("ask")
    }

    @Test
    fun `without a pause button only the sound goes, and what is put on next has it again`() {
        tile.play()
        device.onChange(LOST)
        assertThat(tile.playing).isTrue()
        assertThat(tile.heard).isFalse()

        moveToOtherTile()
        assertThat(otherTile.heard).isTrue()
        assertThat(tile.heard).isFalse()
        assertThat(device.asked).containsExactly("ask", "ask")
    }

    // ---- Another app needs the sound for a while ----

    @Test
    fun `after a call the film goes on, without asking again`() {
        film.play()
        device.onChange(INTERRUPTED)
        assertThat(film.playing).isFalse()
        device.onChange(GAINED)
        assertThat(film.heard).isTrue()
        assertThat(device.asked).containsExactly("ask")
    }

    @Test
    fun `what the viewer had paused before the call stays paused after it`() {
        film.play()
        film.pause()
        device.onChange(INTERRUPTED)
        device.onChange(GAINED)
        assertThat(film.playing).isFalse()
    }

    @Test
    fun `music that starts during the call leaves the film paused after it`() {
        film.play()
        device.onChange(INTERRUPTED)
        device.onChange(LOST)
        device.onChange(GAINED)
        assertThat(film.playing).isFalse()
    }

    @Test
    fun `without a pause button the picture goes on in silence, on another tile too`() {
        tile.play()
        device.onChange(INTERRUPTED)
        assertThat(tile.playing).isTrue()
        assertThat(tile.heard).isFalse()

        moveToOtherTile()
        assertThat(otherTile.heard).isFalse()
        assertThat(device.asked).containsExactly("ask")
        device.onChange(GAINED)
        assertThat(otherTile.heard).isTrue()
        assertThat(tile.heard).isFalse()
    }

    /** Android refuses during a call, and still says afterwards that the sound is ours again. */
    @Test
    fun `who presses play during the call hears the film, and what they do then stands`() {
        film.play()
        device.onChange(INTERRUPTED)
        device.grants = false
        film.play()
        assertThat(film.heard).isTrue()
        film.pause()
        device.onChange(GAINED)
        assertThat(film.playing).isFalse()
        assertThat(device.asked).containsExactly("ask", "ask", "give back").inOrder()
    }

    @Test
    fun `leaving during a call gives the sound back, and nothing comes after it`() {
        film.play()
        device.onChange(INTERRUPTED)
        assertThat(device.asked).containsExactly("ask")
        keeper.stop(film)
        assertThat(device.asked).containsExactly("ask", "give back").inOrder()
        device.onChange(GAINED)
        assertThat(film.playing).isFalse()
    }

    @Test
    fun `it is turned down while something short is said, and up again`() {
        film.play()
        device.onChange(QUIETER)
        assertThat(film.playing).isTrue()
        assertThat(film.volume).isWithin(0.01f).of(0.2f)
        device.onChange(GAINED)
        assertThat(film.volume).isEqualTo(1f)
        // Nor is it still quiet when a call came straight after that.
        device.onChange(QUIETER)
        device.onChange(INTERRUPTED)
        device.onChange(GAINED)
        assertThat(film.volume).isEqualTo(1f)
    }

    // ---- Android has its own ideas ----

    @Test
    fun `a device that refuses keeps nothing from playing`() {
        device.grants = false
        film.play()
        assertThat(film.heard).isTrue()
        film.play()
        assertThat(device.asked).containsExactly("ask", "ask")
    }

    /** The app's own radio takes the sound as well, and what was on has made way by the time that is said. */
    @Test
    fun `news that comes too late changes nothing`() {
        film.play()
        keeper.stop(film)
        device.onChange(LOST)
        film.play()
        assertThat(film.heard).isTrue()
        assertThat(device.asked).containsExactly("ask", "give back", "ask").inOrder()
    }
}
