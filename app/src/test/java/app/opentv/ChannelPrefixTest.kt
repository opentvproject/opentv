/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.parser.ChannelPrefix
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Names are shaped like ones seen in a real provider guide, with the channel part replaced by neutral
 * text. When a prefix is read wrongly in the wild, the fix starts with a new test named after it.
 */
class ChannelPrefixTest {

    @Test
    fun `reads a plain pipe prefix`() {
        val p = ChannelPrefix.parse("US| ESPN HD")!!

        assertThat(p.code).isEqualTo("US")
        assertThat(p.raw).isEqualTo("US")
        assertThat(p.tier).isNull()
    }

    @Test
    fun `does not need a space after the pipe`() {
        assertThat(ChannelPrefix.codeOf("UK|SKY SPORTS ACTION HD")).isEqualTo("UK")
    }

    @Test
    fun `is case insensitive and ignores leading space`() {
        assertThat(ChannelPrefix.codeOf("  pl| Some Channel")).isEqualTo("PL")
    }

    @Test
    fun `tier suffix is kept apart and does not change the code`() {
        val vip = ChannelPrefix.parse("PL-VIP| 4 FUN DANCE RAW")!!
        val news = ChannelPrefix.parse("IN-NEWS| DD NEWS HD")!!

        assertThat(vip.code).isEqualTo("PL")
        assertThat(vip.tier).isEqualTo("VIP")
        assertThat(news.code).isEqualTo("IN")
        assertThat(news.tier).isEqualTo("NEWS")
    }

    @Test
    fun `reads tags longer than three letters`() {
        assertThat(ChannelPrefix.codeOf("HINDI| STAR GOLD FHD")).isEqualTo("HINDI")
        assertThat(ChannelPrefix.codeOf("MALAYALAM| ASIANET HD")).isEqualTo("MALAYALAM")
        assertThat(ChannelPrefix.codeOf("KANNADA| COLORS HD")).isEqualTo("KANNADA")
    }

    @Test
    fun `reads tags with a plus or a digit`() {
        assertThat(ChannelPrefix.codeOf("PLAY+| MTV NL")).isEqualTo("PLAY+")
        assertThat(ChannelPrefix.codeOf("4K| SOME UHD CHANNEL")).isEqualTo("4K")
        assertThat(ChannelPrefix.codeOf("D+| QUEST HD")).isEqualTo("D+")
    }

    @Test
    fun `folds superscript decoration before reading`() {
        assertThat(ChannelPrefix.codeOf("ᵁS| ESPN")).isEqualTo("US")
    }

    @Test
    fun `merges the spellings of one country that real guides use together`() {
        assertThat(ChannelPrefix.codeOf("USA| BET HER HD")).isEqualTo("US")
        assertThat(ChannelPrefix.codeOf("CND| MIRACLE")).isEqualTo("CA")
        assertThat(ChannelPrefix.codeOf("SWE| SVT 2")).isEqualTo("SE")
        assertThat(ChannelPrefix.codeOf("NOR| NRK 1")).isEqualTo("NO")
        assertThat(ChannelPrefix.codeOf("DNK| TV 2")).isEqualTo("DK")
        assertThat(ChannelPrefix.codeOf("FIN| MTV 3")).isEqualTo("FI")
    }

    @Test
    fun `keeps the provider's own spelling available after a merge`() {
        assertThat(ChannelPrefix.parse("USA| BET HER HD")!!.raw).isEqualTo("USA")
    }

    @Test
    fun `never merges codes that only look alike`() {
        // ISO would call AR Argentina; here it is Arabic and ARG is Argentina.
        assertThat(ChannelPrefix.codeOf("AR| DUBAI TV")).isEqualTo("AR")
        assertThat(ChannelPrefix.codeOf("ARG| TN HD")).isEqualTo("ARG")
        // One character apart, different places.
        assertThat(ChannelPrefix.codeOf("US| X")).isNotEqualTo(ChannelPrefix.codeOf("UK| X"))
        // A misspelt language stays its own tag; the user ticks both in the picker.
        assertThat(ChannelPrefix.codeOf("BANGALI| ZEE")).isEqualTo("BANGALI")
        assertThat(ChannelPrefix.codeOf("BENGALI| ZEE")).isEqualTo("BENGALI")
        // The provider's alias is not applied to a different tag that merely starts the same way.
        assertThat(ChannelPrefix.codeOf("AUS| SKY SPORT AUSTRIA")).isEqualTo("AUS")
    }

    @Test
    fun `bare brand and league names have no prefix`() {
        assertThat(ChannelPrefix.parse("NFL ABC BEARS CHICAGO IL")).isNull()
        assertThat(ChannelPrefix.parse("BEIN SPORTS1 ᵁᴴᴰ 4K")).isNull()
        assertThat(ChannelPrefix.parse("BBC ONE")).isNull()
        assertThat(ChannelPrefix.parse("F1-TV")).isNull()
    }

    @Test
    fun `colon and dash separators are not prefixes`() {
        assertThat(ChannelPrefix.parse("MLB : NETWORK HD")).isNull()
        assertThat(ChannelPrefix.parse("XXX - SOME TITLE")).isNull()
        assertThat(ChannelPrefix.parse("UK - ITV")).isNull()
    }

    @Test
    fun `a tag with a space inside is not a prefix`() {
        assertThat(ChannelPrefix.parse("TNT SPORTS | Event 2")).isNull()
    }

    @Test
    fun `pipe in the middle of a name is not a prefix`() {
        assertThat(ChannelPrefix.parse("NEWS 24/7 | LIVE")).isNull()
    }

    @Test
    fun `empty and pipe-only input is safe`() {
        assertThat(ChannelPrefix.parse("")).isNull()
        assertThat(ChannelPrefix.parse("| NO CODE")).isNull()
        assertThat(ChannelPrefix.parse("   ")).isNull()
    }

    @Test
    fun `overlong tag is rejected`() {
        assertThat(ChannelPrefix.parse("ABCDEFGHIJKLM| X")).isNull()
    }
}
