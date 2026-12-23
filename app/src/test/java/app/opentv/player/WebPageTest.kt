/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Some providers send a page where a channel should be, and others a channel under the name of a page. */
class WebPageTest {

    private fun isPage(beginning: ByteArray, type: String? = "text/html; charset=UTF-8") = PlaybackErrors.isWebPage(type, beginning)

    @Test
    fun `text is told from a channel of the same name`() {
        for (text in listOf("<html>", "\r\n\t<!DOCTYPE html>", "Too many connections", "Zu viele Verbindungen für dieses Gerät", "")) {
            assertThat(isPage(text.toByteArray())).isTrue()
            assertThat(isPage(text.toByteArray(), "video/mp2t")).isFalse()
            assertThat(isPage(text.toByteArray(), null)).isFalse()
        }
        val channel = checkNotNull(javaClass.classLoader!!.getResourceAsStream("cast/sample.ts")).use { it.readBytes() }
        // A server that has been sending for a while begins anywhere, and not with a packet.
        for (start in listOf(0, 100, 1_880 * 7, 50_000)) {
            assertThat(isPage(channel.copyOfRange(start, start + PlaybackErrors.TELLING_BYTES.toInt()))).isFalse()
        }
    }
}
