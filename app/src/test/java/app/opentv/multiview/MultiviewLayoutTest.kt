/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.multiview

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MultiviewLayoutTest {

    @Test
    fun `every layout has as many tiles as it holds channels`() {
        MultiviewLayout.entries.forEach { assertThat(it.tiles()).hasSize(it.capacity) }
    }

    @Test
    fun `tiles stay on screen and never overlap`() {
        MultiviewLayout.entries.forEach { layout ->
            val tiles = layout.tiles()
            tiles.forEach { t ->
                assertThat(t.left).isAtLeast(0f)
                assertThat(t.top).isAtLeast(0f)
                assertThat(t.right).isAtMost(1.0001f)
                assertThat(t.bottom).isAtMost(1.0001f)
            }
            for (i in tiles.indices) for (j in tiles.indices) {
                if (i >= j) continue
                val a = tiles[i]
                val b = tiles[j]
                val overlap = a.left < b.right - 0.001f && b.left < a.right - 0.001f &&
                    a.top < b.bottom - 0.001f && b.top < a.bottom - 0.001f
                assertThat(overlap).isFalse()
            }
        }
    }

    @Test
    fun `every tile keeps the picture's shape on a 16 by 9 screen`() {
        MultiviewLayout.entries.forEach { layout ->
            layout.tiles().forEach { t -> assertThat(t.width).isWithin(0.001f).of(t.height) }
        }
    }

    @Test
    fun `the main tile is the biggest`() {
        listOf(MultiviewLayout.ONE_PLUS_TWO, MultiviewLayout.ONE_PLUS_THREE).forEach { layout ->
            val tiles = layout.tiles()
            tiles.drop(1).forEach { assertThat(tiles[0].width).isGreaterThan(it.width) }
        }
    }

    @Test
    fun `the shape follows the channel count`() {
        assertThat(MultiviewLayout.forCount(1)).isNull()
        assertThat(MultiviewLayout.forCount(2)).isEqualTo(MultiviewLayout.SIDE_BY_SIDE)
        assertThat(MultiviewLayout.forCount(3)).isEqualTo(MultiviewLayout.ONE_PLUS_TWO)
        assertThat(MultiviewLayout.forCount(4)).isEqualTo(MultiviewLayout.GRID_2X2)
        assertThat(MultiviewLayout.forCount(4, MultiviewLayout.ONE_PLUS_THREE)).isEqualTo(MultiviewLayout.ONE_PLUS_THREE)
        // A three-tile preference means nothing for four channels.
        assertThat(MultiviewLayout.forCount(4, MultiviewLayout.ONE_PLUS_TWO)).isEqualTo(MultiviewLayout.GRID_2X2)
        assertThat(MultiviewLayout.optionsFor(4)).containsExactly(MultiviewLayout.ONE_PLUS_THREE, MultiviewLayout.GRID_2X2)
    }

    @Test
    fun `d-pad moves between grid tiles and stops at the edge`() {
        val grid = MultiviewLayout.GRID_2X2
        assertThat(MultiviewLayout.neighbour(grid, 0, MoveDirection.RIGHT)).isEqualTo(1)
        assertThat(MultiviewLayout.neighbour(grid, 0, MoveDirection.DOWN)).isEqualTo(2)
        assertThat(MultiviewLayout.neighbour(grid, 3, MoveDirection.UP)).isEqualTo(1)
        assertThat(MultiviewLayout.neighbour(grid, 3, MoveDirection.LEFT)).isEqualTo(2)
        assertThat(MultiviewLayout.neighbour(grid, 0, MoveDirection.LEFT)).isEqualTo(0)
        assertThat(MultiviewLayout.neighbour(grid, 0, MoveDirection.UP)).isEqualTo(0)
    }

    @Test
    fun `right from the big tile lands beside its middle, and left comes back`() {
        val shape = MultiviewLayout.ONE_PLUS_THREE
        assertThat(MultiviewLayout.neighbour(shape, 0, MoveDirection.RIGHT)).isEqualTo(2)
        assertThat(MultiviewLayout.neighbour(shape, 3, MoveDirection.LEFT)).isEqualTo(0)
        assertThat(MultiviewLayout.neighbour(shape, 1, MoveDirection.DOWN)).isEqualTo(2)
        assertThat(MultiviewLayout.neighbour(shape, 2, MoveDirection.DOWN)).isEqualTo(3)
        assertThat(MultiviewLayout.neighbour(shape, 3, MoveDirection.DOWN)).isEqualTo(3)
    }

    @Test
    fun `small tiles ask for small pictures`() {
        val quarter = MultiviewLayout.GRID_2X2.tiles()[0]
        assertThat(MultiviewLayout.videoCapFor(quarter, 1920, 1080)).isEqualTo(VideoCap(1280, 720))
        val small = MultiviewLayout.ONE_PLUS_THREE.tiles()[1]
        assertThat(MultiviewLayout.videoCapFor(small, 1920, 1080)).isEqualTo(VideoCap(640, 360))
        assertThat(MultiviewLayout.videoCapFor(quarter, 1280, 720)).isEqualTo(VideoCap(640, 360))
        // Never asks for more than full HD, whatever the screen.
        assertThat(MultiviewLayout.videoCapFor(TileRect(0f, 0f, 1f, 1f), 3840, 2160)).isEqualTo(VideoCap(1920, 1080))
    }

    @Test
    fun `split ratios leave both pictures centred and stacked uses vertical navigation`() {
        val shapes = listOf(
            MultiviewLayout.LEFT_60 to 0.6f, MultiviewLayout.RIGHT_60 to 0.4f,
            MultiviewLayout.LEFT_70 to 0.7f, MultiviewLayout.RIGHT_70 to 0.3f,
        )
        for ((shape, width) in shapes) {
            val (left, right) = shape.tiles()
            assertThat(left.width).isEqualTo(width)
            assertThat(left.right).isEqualTo(right.left)
            assertThat(right.right).isWithin(0.001f).of(1f)
            assertThat(left.centerY).isWithin(0.001f).of(right.centerY)
            assertThat(MultiviewLayout.neighbour(shape, 0, MoveDirection.RIGHT)).isEqualTo(1)
        }
        assertThat(MultiviewLayout.neighbour(MultiviewLayout.STACKED, 0, MoveDirection.DOWN)).isEqualTo(1)
        assertThat(MultiviewLayout.neighbour(MultiviewLayout.STACKED, 1, MoveDirection.UP)).isEqualTo(0)
    }
}

class MultiviewStateTest {

    @Test
    fun `adding grows the layout and moves the sound to the new tile`() {
        var state = MultiviewState.EMPTY
        state = state.add(10, maxTiles = 4)
        assertThat(state.layout).isNull()
        state = state.add(20, 4)
        assertThat(state.layout).isEqualTo(MultiviewLayout.SIDE_BY_SIDE)
        state = state.add(30, 4)
        assertThat(state.layout).isEqualTo(MultiviewLayout.ONE_PLUS_TWO)
        assertThat(state.focused).isEqualTo(2)
        assertThat(state.channelIds).containsExactly(10L, 20L, 30L).inOrder()
    }

    @Test
    fun `adding stops at the device's cap and ignores a repeat`() {
        val two = MultiviewState.EMPTY.add(1, 2).add(2, 2)
        assertThat(two.add(3, 2)).isEqualTo(two)
        assertThat(two.add(1, 4)).isEqualTo(two)
        assertThat(two.canAdd(2)).isFalse()
        // Never more than four, whatever the device claims.
        val four = MultiviewState(listOf(1, 2, 3, 4), MultiviewLayout.GRID_2X2)
        assertThat(four.canAdd(8)).isFalse()
    }

    @Test
    fun `removing shrinks the layout and keeps the sound on a sensible tile`() {
        val state = MultiviewState(listOf(1, 2, 3, 4), MultiviewLayout.ONE_PLUS_THREE, focused = 3)
        val removed = state.remove(1)
        assertThat(removed.channelIds).containsExactly(1L, 3L, 4L).inOrder()
        assertThat(removed.layout).isEqualTo(MultiviewLayout.ONE_PLUS_TWO)
        assertThat(removed.focused).isEqualTo(2)
        val last = removed.remove(2)
        assertThat(last.focused).isEqualTo(1)
        assertThat(last.remove(0).remove(0).layout).isNull()
    }

    @Test
    fun `swapping moves channels, and the sound goes with the focused one`() {
        val state = MultiviewState(listOf(1, 2, 3), MultiviewLayout.ONE_PLUS_TWO, focused = 2)
        val swapped = state.swap(0, 2)
        assertThat(swapped.channelIds).containsExactly(3L, 2L, 1L).inOrder()
        assertThat(swapped.focused).isEqualTo(0)
        assertThat(state.swap(1, 1)).isEqualTo(state)
        assertThat(state.swap(0, 9)).isEqualTo(state)
    }

    @Test
    fun `replacing with a channel already on screen swaps instead of duplicating`() {
        val state = MultiviewState(listOf(1, 2, 3), MultiviewLayout.ONE_PLUS_TWO, focused = 0)
        assertThat(state.replace(0, 9).channelIds).containsExactly(9L, 2L, 3L).inOrder()
        assertThat(state.replace(0, 3).channelIds).containsExactly(3L, 2L, 1L).inOrder()
    }

    @Test
    fun `a layout saved on a TV fits a phone`() {
        val saved = MultiviewState(listOf(1, 2, 3, 4), MultiviewLayout.ONE_PLUS_THREE, focused = 3)
        val phone = saved.fittedTo(2)
        assertThat(phone.channelIds).containsExactly(1L, 2L).inOrder()
        assertThat(phone.layout).isEqualTo(MultiviewLayout.SIDE_BY_SIDE)
        assertThat(phone.focused).isEqualTo(1)
        assertThat(saved.fittedTo(4).layout).isEqualTo(MultiviewLayout.ONE_PLUS_THREE)
    }

    @Test
    fun `changing shape only takes a shape that holds the channels`() {
        val state = MultiviewState(listOf(1, 2, 3, 4), MultiviewLayout.GRID_2X2)
        assertThat(state.withLayout(MultiviewLayout.ONE_PLUS_THREE).layout).isEqualTo(MultiviewLayout.ONE_PLUS_THREE)
        assertThat(state.withLayout(MultiviewLayout.SIDE_BY_SIDE)).isEqualTo(state)
    }

    @Test
    fun `stored state survives a round trip`() {
        val state = MultiviewState(listOf(5, 6, 7), MultiviewLayout.ONE_PLUS_TWO, focused = 1)
        assertThat(MultiviewSnapshot.of(state).toState()).isEqualTo(state)
        assertThat(MultiviewSnapshot(layout = "NO_SUCH_SHAPE", channelIds = listOf(1, 2)).toState().fittedTo(4).layout)
            .isEqualTo(MultiviewLayout.SIDE_BY_SIDE)
    }

    @Test
    fun `two channel shapes survive saving without changing the focused channel`() {
        val pair = MultiviewState(listOf(1L, 2L), MultiviewLayout.SIDE_BY_SIDE, focused = 1)
        for (shape in MultiviewLayout.optionsFor(2)) {
            val chosen = pair.withLayout(shape)
            assertThat(MultiviewSnapshot.of(chosen).toState().fittedTo(2)).isEqualTo(chosen)
            assertThat(chosen.channelIds[chosen.focused]).isEqualTo(2L)
        }
    }

    @Test
    fun `channel keys replace just the focused tile and skip channels already on screen`() {
        val pair = MultiviewState(listOf(3L, 2L), MultiviewLayout.LEFT_60, focused = 1)
        val queue = listOf(1L, 2L, 3L, 4L)
        val next = pair.stepChannel(queue, forward = true)
        assertThat(next).isEqualTo(pair.copy(channelIds = listOf(3L, 4L)))
        assertThat(next.stepChannel(queue, forward = false)).isEqualTo(pair)
        assertThat(next.stepChannel(queue, forward = true).channelIds).containsExactly(3L, 1L).inOrder()
        assertThat(pair.stepChannel(listOf(2L, 3L), forward = false)).isEqualTo(pair)
        assertThat(pair.stepChannel(emptyList(), forward = true)).isEqualTo(pair)
        assertThat(pair.stepChannel(listOf(5L, 6L), forward = false).channelIds).containsExactly(3L, 6L).inOrder()
    }
}

class MultiviewCapabilityTest {

    private fun device(
        tv: Boolean = true,
        phone: Boolean = false,
        lowRam: Boolean = false,
        ramMb: Long = 4_000,
        decoders: Int? = null,
    ) = MultiviewCapability.Device(tv, phone, lowRam, ramMb, decoders)

    @Test
    fun `a capable TV gets four`() {
        assertThat(MultiviewCapability.maxTiles(device())).isEqualTo(4)
    }

    @Test
    fun `a capable phone gets four`() {
        assertThat(MultiviewCapability.maxTiles(device(tv = false, phone = true, ramMb = 12_000))).isEqualTo(4)
    }

    @Test
    fun `a phone is still held to its memory and decoders`() {
        assertThat(MultiviewCapability.maxTiles(device(tv = false, phone = true, ramMb = 2_048))).isEqualTo(3)
        assertThat(MultiviewCapability.maxTiles(device(tv = false, phone = true, decoders = 2))).isEqualTo(2)
    }

    @Test
    fun `low memory caps the tiles`() {
        assertThat(MultiviewCapability.maxTiles(device(lowRam = true))).isEqualTo(2)
        assertThat(MultiviewCapability.maxTiles(device(ramMb = 1_024))).isEqualTo(2)
        assertThat(MultiviewCapability.maxTiles(device(ramMb = 2_048))).isEqualTo(3)
        // Unknown memory is not treated as low.
        assertThat(MultiviewCapability.maxTiles(device(ramMb = 0))).isEqualTo(4)
    }

    @Test
    fun `a decoder that opens few instances caps the tiles`() {
        assertThat(MultiviewCapability.maxTiles(device(decoders = 2))).isEqualTo(2)
        assertThat(MultiviewCapability.maxTiles(device(decoders = 1))).isEqualTo(1)
        assertThat(MultiviewCapability.maxTiles(device(decoders = 16))).isEqualTo(4)
    }

    @Test
    fun `a refusal while other tiles play from the provider reads as its connection limit`() {
        assertThat(MultiviewErrors.likelyConnectionLimit(403, otherTilesPlayingFromSameSource = 1)).isTrue()
        assertThat(MultiviewErrors.likelyConnectionLimit(null, 2)).isTrue()
        assertThat(MultiviewErrors.likelyConnectionLimit(404, 1)).isFalse()
        // Alone, a 403 is just a refusal, not a limit being hit.
        assertThat(MultiviewErrors.likelyConnectionLimit(403, 0)).isFalse()
    }
}
