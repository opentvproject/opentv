/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmulatorDecoderWorkaroundTest {

    @Test
    fun emulatorDecodersAreRecognised() {
        assertTrue(EmulatorDecoderWorkaround.isEmulatorDecoder("c2.goldfish.h264.decoder"))
        assertTrue(EmulatorDecoderWorkaround.isEmulatorDecoder("c2.goldfish.hevc.decoder"))
        assertTrue(EmulatorDecoderWorkaround.isEmulatorDecoder("OMX.android.goldfish.h264.decoder"))
    }

    @Test
    fun realDecodersAreLeftAlone() {
        assertFalse(EmulatorDecoderWorkaround.isEmulatorDecoder("c2.android.avc.decoder"))
        assertFalse(EmulatorDecoderWorkaround.isEmulatorDecoder("OMX.amlogic.avc.decoder.awesome"))
        assertFalse(EmulatorDecoderWorkaround.isEmulatorDecoder("c2.qti.avc.decoder"))
        assertFalse(EmulatorDecoderWorkaround.isEmulatorDecoder("OMX.MTK.VIDEO.DECODER.AVC"))
    }
}
