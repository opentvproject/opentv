/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import com.google.common.truth.Truth.assertThat
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import org.junit.Test

class SealedAddressesTest {
    private val addresses = SealedAddresses()
    private val address = "http://host.example:8080/live/ann/secret/1.m3u8?token=été"

    @Test
    fun `an address can be read again, and is written the same every time`() {
        for (url in listOf(address, "https://a.example/", "http://h/" + "x".repeat(4_000))) {
            val sealed = addresses.seal(url)
            assertThat(addresses.open(sealed)).isEqualTo(url)
            assertThat(addresses.seal(url)).isEqualTo(sealed)
            assertThat(sealed).matches("[A-Za-z0-9_-]+")
        }
    }

    @Test
    fun `nobody else can read it`() {
        val sealed = addresses.seal(address)
        val bytes = sealed.decodeBase64()!!
        for (part in listOf("http", "host.example", "ann", "secret")) {
            assertThat(sealed).doesNotContain(part)
            assertThat(bytes.indexOf(part.encodeUtf8())).isEqualTo(-1)
        }
        assertThat(SealedAddresses().open(sealed)).isNull()
        assertThat(SealedAddresses().seal(address)).isNotEqualTo(sealed)
    }

    @Test
    fun `what was changed or made up is refused`() {
        val sealed = addresses.seal(address)
        for (i in listOf(0, 10, 25, sealed.length - 3)) {
            val other = if (sealed[i] == 'A') 'B' else 'A'
            assertThat(addresses.open(sealed.replaceRange(i, i + 1, other.toString()))).isNull()
        }
        for (made in listOf(null, "", "%%%", "AAAA", "A".repeat(80), address.encodeUtf8().base64Url())) {
            assertThat(addresses.open(made)).isNull()
        }
    }
}
