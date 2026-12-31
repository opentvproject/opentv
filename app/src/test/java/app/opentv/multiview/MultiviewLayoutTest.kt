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
    fun `tiles stay on screen and only picture in picture overlaps`() {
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
                assertThat(overlap).isEqualTo(layout.insetSize != null)
            }
        }
    }

    @Test
    fun `insets cover one quarter or one third of each dimension without shrinking the main channel`() {
        assertThat(MultiviewLayout.optionsFor(2)).containsExactly(
            MultiviewLayout.SIDE_BY_SIDE, MultiviewLayout.PIP_SMALL, MultiviewLayout.PIP_LARGE,
            MultiviewLayout.LEFT_60, MultiviewLayout.RIGHT_60, MultiviewLayout.LEFT_70, MultiviewLayout.RIGHT_70,
            MultiviewLayout.STACKED,
        ).inOrder()
        for ((layout, width) in listOf(MultiviewLayout.PIP_SMALL to 480, MultiviewLayout.PIP_LARGE to 640)) {
            for (corner in InsetCorner.entries) {
                val (main, inset) = layout.tiles(corner)
                assertThat(main).isEqualTo(TileRect(0f, 0f, 1f, 1f))
                assertThat(inset.width * 1920).isWithin(0.01f).of(width.toFloat())
                assertThat(inset.height).isEqualTo(inset.width)
                assertThat(inset.left).isGreaterThan(0f)
                assertThat(inset.top).isGreaterThan(0f)
                assertThat(inset.right).isLessThan(1f)
                assertThat(inset.bottom).isLessThan(1f)
                assertThat(inset.centerX > 0.5f).isEqualTo(corner.right)
                assertThat(inset.centerY < 0.5f).isEqualTo(corner.top)
                assertThat(MultiviewLayout.videoCapFor(inset, 1920, 1080)).isEqualTo(VideoCap(640, 360))
            }
        }
    }

    @Test
    fun `pointing at the inset selects it and pointing away returns to the full picture`() {
        val pair = MultiviewState(listOf(7, 8), MultiviewLayout.PIP_SMALL)
        var corner = InsetCorner.TOP_RIGHT
        val seen = mutableSetOf<InsetCorner>()
        repeat(4) {
            seen += corner
            val state = pair.copy(corner = corner)
            val horizontal = if (corner.right) MoveDirection.RIGHT else MoveDirection.LEFT
            val vertical = if (corner.top) MoveDirection.UP else MoveDirection.DOWN
            for (direction in MoveDirection.entries) {
                val target = if (direction == horizontal || direction == vertical) 1 else 0
                assertThat(state.move(direction).focused).isEqualTo(target)
                assertThat(state.copy(focused = 1).move(direction).focused).isEqualTo(target)
            }
            corner = corner.next()
        }
        assertThat(corner).isEqualTo(InsetCorner.TOP_RIGHT)
        assertThat(seen).hasSize(4)
    }

    @Test
    fun `resizing, swapping, saving and reopening keep the corner and the channel with sound`() {
        val pair = MultiviewState(listOf(7, 8), MultiviewLayout.PIP_SMALL, 1, InsetCorner.BOTTOM_LEFT)
        val large = pair.withLayout(MultiviewLayout.PIP_LARGE)
        assertThat(large).isEqualTo(pair.copy(layout = MultiviewLayout.PIP_LARGE, pair = MultiviewLayout.PIP_LARGE))
        val swapped = large.swap(0, 1)
        assertThat(swapped.channelIds).containsExactly(8L, 7L).inOrder()
        assertThat(swapped.focused).isEqualTo(0)
        for (state in listOf(pair, swapped)) {
            val saved = MultiviewSnapshot.of(state)
            assertThat(saved.toState().fittedTo(4)).isEqualTo(state)
            assertThat(saved.copy(corner = "UNKNOWN").toState().corner).isEqualTo(InsetCorner.TOP_RIGHT)
            assertThat(state.add(9, 4).layout).isEqualTo(MultiviewLayout.ONE_PLUS_TWO)
            assertThat(state.remove(1).layout).isNull()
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
        assertThat(MultiviewLayout.forCount(2, pair = MultiviewLayout.PIP_LARGE)).isEqualTo(MultiviewLayout.PIP_LARGE)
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
    fun `a first pair stands side by side, and a small picture starts at the top right with a margin`() {
        val fresh = MultiviewState.EMPTY.add(1, 4).add(2, 4)
        assertThat(fresh.layout).isEqualTo(MultiviewLayout.SIDE_BY_SIDE)
        assertThat(fresh.withLayout(MultiviewLayout.PIP_SMALL).rectangles()[1]).isEqualTo(InsetCorner.TOP_RIGHT.rect(0.25f))
        val split = fresh.withLayout(MultiviewLayout.LEFT_60)
        assertThat(MultiviewSnapshot.of(split).toState().fittedTo(2)).isEqualTo(split)
    }

    @Test
    fun `two channels have the shape two had last, however many there were in between`() {
        fun kept(state: MultiviewState) = MultiviewSnapshot.of(state).toState().fittedTo(4).also { assertThat(it).isEqualTo(state) }
        val chosen = kept(MultiviewState.EMPTY.add(1, 4).add(2, 4).withLayout(MultiviewLayout.PIP_LARGE))
        val three = kept(chosen.add(3, 4))
        assertThat(three.layout).isEqualTo(MultiviewLayout.ONE_PLUS_TWO)
        assertThat(kept(three.withLayout(MultiviewLayout.THREE_EQUAL)).remove(2).layout).isEqualTo(MultiviewLayout.PIP_LARGE)

        val none = kept(kept(chosen.remove(1)).remove(0))
        assertThat(none.add(8, 4).add(9, 4).layout).isEqualTo(MultiviewLayout.PIP_LARGE)
    }

    @Test
    fun `a finger moves the small picture as far as it goes itself, and never off the screen`() {
        val pair = MultiviewState(listOf(1, 2), MultiviewLayout.PIP_SMALL, focused = 1)
        val moved = pair.drag(-0.2f, 0.1f)
        assertThat(moved.rectangles()[1].left).isWithin(0.001f).of(pair.rectangles()[1].left - 0.2f)
        assertThat(moved.rectangles()[1].top).isWithin(0.001f).of(pair.rectangles()[1].top + 0.1f)
        assertThat(moved.corner).isEqualTo(InsetCorner.TOP_RIGHT)

        val away = moved.drag(-3f, 3f)
        assertThat(away.rectangles()[1].left).isEqualTo(0f)
        assertThat(away.rectangles()[1].bottom).isWithin(0.001f).of(1f)
        assertThat(away.corner).isEqualTo(InsetCorner.BOTTOM_LEFT)

        val halves = pair.withLayout(MultiviewLayout.SIDE_BY_SIDE)
        assertThat(halves.drag(0.5f, 0.5f)).isEqualTo(halves)
    }

    @Test
    fun `one pixel adjustment and all four edges survive saving and changing size`() {
        val start = MultiviewState(listOf(1, 2), MultiviewLayout.PIP_SMALL, focused = 1)
        val step = start.nudge(MoveDirection.LEFT, 1920, 1080, 1)
        assertThat(kotlin.math.round(step.rectangles()[1].left * 1920)).isEqualTo(1381f)
        for (corner in InsetCorner.entries) {
            val moved = start.nudge(if (corner.right) MoveDirection.RIGHT else MoveDirection.LEFT, 1920, 1080, 3000)
                .nudge(if (corner.top) MoveDirection.UP else MoveDirection.DOWN, 1920, 1080, 3000)
            val saved = MultiviewSnapshot.of(moved).toState()
            assertThat(saved).isEqualTo(moved)
            assertThat(saved.corner).isEqualTo(corner)
            for (pair in listOf(saved, saved.resizePip())) {
                val box = pair.rectangles()[1]
                assertThat(if (corner.right) box.right else box.left).isEqualTo(if (corner.right) 1f else 0f)
                assertThat(if (corner.top) box.top else box.bottom).isEqualTo(if (corner.top) 0f else 1f)
                assertThat(pair.soundChannel(null)).isEqualTo(2L)
            }
        }
    }

    @Test
    fun `holding OK promotes the focused channel or restores equal tiles without switching sound`() {
        for (layout in MultiviewLayout.entries) {
            for (index in 0 until layout.capacity) {
                val pair = MultiviewState((1L..layout.capacity.toLong()).toList(), layout, index)
                val next = pair.toggleMain()
                assertThat(next.soundChannel(null)).isEqualTo(pair.soundChannel(null))
                assertThat(next.soundChannel(1L)).isEqualTo(1L)
                if (index == pair.mainSlot) {
                    assertThat(next.mainSlot).isNull()
                } else {
                    assertThat(next.mainSlot).isEqualTo(next.focused)
                    assertThat(next.toggleMain().mainSlot).isNull()
                }
            }
        }
    }

    @Test
    fun `the selected side receives the preferred ratio and PiP swaps keep size and position`() {
        val pair = MultiviewState(listOf(1, 2), MultiviewLayout.STACKED, focused = 1)
        assertThat(pair.toggleMain().layout).isEqualTo(MultiviewLayout.RIGHT_60)
        assertThat(pair.toggleMain(true).layout).isEqualTo(MultiviewLayout.RIGHT_70)
        val pip = pair.withLayout(MultiviewLayout.PIP_LARGE).nudge(MoveDirection.LEFT, 1920, 1080, 32)
        assertThat(pip.toggleMain()).isEqualTo(pip.copy(channelIds = listOf(2L, 1L), focused = 0))
        assertThat(pip.toggleMain().toggleMain().layout).isEqualTo(MultiviewLayout.SIDE_BY_SIDE)
    }

    @Test
    fun `sound can stay with a channel while focus and pictures move`() {
        val pair = MultiviewState(listOf(7, 8), MultiviewLayout.SIDE_BY_SIDE)
        val moved = pair.move(MoveDirection.RIGHT)
        assertThat(moved.soundChannel(null)).isEqualTo(8L)
        assertThat(moved.soundChannel(7)).isEqualTo(7L)
        assertThat(moved.swap(0, 1).soundChannel(7)).isEqualTo(7L)
        assertThat(moved.add(9, 4).soundChannel(7)).isEqualTo(7L)
        assertThat(moved.remove(0).soundChannel(7)).isEqualTo(8L)
        assertThat(moved.replace(0, 9).soundChannel(7)).isEqualTo(9L)
        assertThat(MultiviewState.EMPTY.soundChannel(7)).isNull()
    }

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
        assertThat(MultiviewErrors.likelyConnectionLimit(429, 2)).isTrue()
        assertThat(MultiviewErrors.likelyConnectionLimit(null, 2)).isFalse()
        assertThat(MultiviewErrors.likelyConnectionLimit(500, 2)).isFalse()
        assertThat(MultiviewErrors.likelyConnectionLimit(404, 1)).isFalse()
        // Alone, a 403 is just a refusal, not a limit being hit.
        assertThat(MultiviewErrors.likelyConnectionLimit(403, 0)).isFalse()
    }
}
