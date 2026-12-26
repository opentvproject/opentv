/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import androidx.compose.ui.input.key.Key
import app.opentv.data.model.ChannelNumber
import app.opentv.player.PlaybackQueue
import app.opentv.ui.player.ZapPolicy
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ZapPolicyTest {

    @Test
    fun `a numbered line-up is taken at its word`() {
        assertThat(ZapPolicy.indexForNumber(numbered("101", "102", "105"), 105)).isEqualTo(2)
        // 3 is not a channel number here, even though there is a third channel.
        assertThat(ZapPolicy.indexForNumber(numbered("101", "102", "105"), 3)).isNull()
    }

    @Test
    fun `an unnumbered line-up is numbered by position`() {
        val numbers = numbered(null, null, null)
        assertThat(ZapPolicy.indexForNumber(numbers, 1)).isEqualTo(0)
        assertThat(ZapPolicy.indexForNumber(numbers, 3)).isEqualTo(2)
        assertThat(ZapPolicy.indexForNumber(numbers, 4)).isNull()
        assertThat(ZapPolicy.indexForNumber(numbers, 0)).isNull()
    }

    @Test
    fun `a partly numbered line-up only matches real numbers`() {
        assertThat(ZapPolicy.indexForNumber(numbered(null, "7", null), 2)).isNull()
        assertThat(ZapPolicy.indexForNumber(numbered(null, "7", null), 7)).isEqualTo(1)
    }

    @Test
    fun `numbers with a point can be typed without one`() {
        val aerial = numbered("5.1", "5.2", "11.3", "13", "13.1", "51.1")
        fun typed(number: Int) = ZapPolicy.indexForNumber(aerial, number)?.let { aerial[it].toString() }
        assertThat(typed(5)).isEqualTo("5.1")
        assertThat(typed(52)).isEqualTo("5.2")
        assertThat(typed(113)).isEqualTo("11.3")
        // A channel that has just this number comes before one that merely starts with it.
        assertThat(typed(13)).isEqualTo("13")
        assertThat(typed(131)).isEqualTo("13.1")
        // And 51 is its own channel here.
        assertThat(typed(51)).isEqualTo("51.1")
        assertThat(typed(6)).isNull()
    }

    /** Issue #175: whatever number a list has in front of a channel, typing it leads there. */
    @Test
    fun `the number to be seen is the one to be typed`() {
        fun seen(vararg numbers: String?): List<String?> {
            val list = numbered(*numbers)
            val countsPlaces = ZapPolicy.countsPlaces(list) { it }
            return list.mapIndexed { index, own ->
                ZapPolicy.label(own, index, countsPlaces)?.also {
                    assertThat(ZapPolicy.indexForNumber(list, it.replace(".", "").toInt())).isEqualTo(index)
                }
            }
        }
        assertThat(seen("101", "102", "105")).containsExactly("101", "102", "105").inOrder()
        assertThat(seen("5.1", "5.2")).containsExactly("5.1", "5.2").inOrder()
        assertThat(seen(null, null, null)).containsExactly("1", "2", "3").inOrder()
        // 1 would lead nowhere here, so it isn't in front of the first channel.
        assertThat(seen(null, "7", null)).containsExactly(null, "7", null).inOrder()
        assertThat(seen()).isEmpty()
    }

    private fun numbered(vararg numbers: String?) = numbers.map(ChannelNumber::parse)

    @Test
    fun `the queue form reads the item numbers`() {
        val queue = listOf(PlaybackQueue.Item(10, "A", null, ChannelNumber(1)), PlaybackQueue.Item(11, "B", null, ChannelNumber(2)))
        assertThat(ZapPolicy.indexInQueue(queue, 2)).isEqualTo(1)
    }

    @Test
    fun `last channel goes back, and not to the channel already on`() {
        assertThat(ZapPolicy.lastChannelTarget(previousId = 5, currentId = 9)).isEqualTo(5)
        assertThat(ZapPolicy.lastChannelTarget(previousId = 9, currentId = 9)).isNull()
        assertThat(ZapPolicy.lastChannelTarget(previousId = null, currentId = 9)).isNull()
    }

    @Test
    fun `only the remote's last key means last channel`() {
        assertThat(ZapPolicy.isLastChannelKey(Key.LastChannel)).isTrue()
        assertThat(ZapPolicy.isLastChannelKey(Key.Back)).isFalse()
    }
}
