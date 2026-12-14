/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.parser.ChannelNameNormalizer
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Every case in here is a naming style seen on a real provider. When a channel groups or
 * matches wrongly in the wild, the fix starts with a new test named after it.
 */
class ChannelNameNormalizerTest {

    @Test
    fun `strips a UK pipe prefix and an FHD tag`() {
        val n = ChannelNameNormalizer.normalize("UK| BBC ONE FHD")

        assertThat(n.baseName).isEqualTo("BBC ONE")
        assertThat(n.groupKey).isEqualTo("bbc1")
        assertThat(n.qualityRank).isEqualTo(300)
        assertThat(n.qualityLabel).isEqualTo("FHD")
        assertThat(n.region).isEqualTo("UK")
    }

    @Test
    fun `quality variants of one channel share a group key`() {
        val variants = listOf(
            "UK| BBC ONE SD",
            "UK| BBC ONE HD",
            "UK| BBC ONE FHD",
            "UK - BBC One UHD",
        ).map { ChannelNameNormalizer.normalize(it) }

        assertThat(variants.map { it.groupKey }.distinct()).hasSize(1)
        // And ranks order them correctly for "best plays by default".
        assertThat(variants.map { it.qualityRank }).isEqualTo(listOf(100, 200, 300, 400))
    }

    @Test
    fun `provider name meets the guide name in the middle`() {
        val provider = ChannelNameNormalizer.normalize("UK| BBC ONE FHD").groupKey
        val guide = ChannelNameNormalizer.groupKeyOf("BBC One")

        assertThat(provider).isEqualTo(guide)
    }

    @Test
    fun `word and digit channel numbers fold together`() {
        assertThat(ChannelNameNormalizer.groupKeyOf("BBC One"))
            .isEqualTo(ChannelNameNormalizer.groupKeyOf("BBC 1"))
        assertThat(ChannelNameNormalizer.groupKeyOf("Channel Four"))
            .isEqualTo(ChannelNameNormalizer.groupKeyOf("Channel 4"))
    }

    @Test
    fun `RAW and fps markers strip into the label without ranking`() {
        val n = ChannelNameNormalizer.normalize("UK| PRIME RAW 60fps")

        assertThat(n.baseName).isEqualTo("PRIME")
        assertThat(n.qualityRank).isEqualTo(0)
        assertThat(n.qualityLabel).isEqualTo("RAW 60fps")
    }

    @Test
    fun `hash decorations are stripped`() {
        val n = ChannelNameNormalizer.normalize("####  PRIME RAW 60fps #####")

        assertThat(n.baseName).isEqualTo("PRIME")
    }

    @Test
    fun `bracketed country prefixes work too`() {
        assertThat(ChannelNameNormalizer.normalize("[UK] ITV 1 HD").region).isEqualTo("UK")
        assertThat(ChannelNameNormalizer.normalize("(US) CNN HD").region).isEqualTo("US")
        assertThat(ChannelNameNormalizer.normalize("USA - ESPN").region).isEqualTo("USA")
    }

    @Test
    fun `superscript HD decorations are understood`() {
        val n = ChannelNameNormalizer.normalize("UK| SKY ATLANTIC ᴴᴰ")

        assertThat(n.baseName).isEqualTo("SKY ATLANTIC")
        assertThat(n.qualityRank).isEqualTo(200)
    }

    @Test
    fun `broadcaster names that look like prefixes are left alone`() {
        // Four-letter and pipe-less names must not lose their first word.
        assertThat(ChannelNameNormalizer.normalize("BEIN| SPORTS 1 HD").baseName)
            .contains("SPORTS")
        val sky = ChannelNameNormalizer.normalize("Sky Sports Main Event")
        assertThat(sky.baseName).isEqualTo("Sky Sports Main Event")
        assertThat(sky.region).isNull()
    }

    @Test
    fun `hevc and h265 are stream tags not part of the name`() {
        val n = ChannelNameNormalizer.normalize("UK| GENERAL hevc")

        assertThat(n.baseName).isEqualTo("GENERAL")
        assertThat(n.qualityLabel).isEqualTo("hevc")
    }

    @Test
    fun `a name that is nothing but junk still yields a usable key`() {
        val n = ChannelNameNormalizer.normalize("HD")

        // Everything stripped: fall back to the raw name rather than an empty key that
        // would group all such channels into one giant accidental family.
        assertThat(n.groupKey).isNotEmpty()
    }

    @Test
    fun `divider rows are recognised and real names with punctuation are not`() {
        val dividers = listOf(
            "###### ROMANIA ######", "#### PRIME ᴿᴬᵂ ⁶⁰ᶠᵖˢ #####", "*** SPORTS ***",
            "==== UK ====", "###### RELAX 4K ######",
            "===== UK SPORTS =====", "------", "#### NEWS ####", "★★★ UK ★★★", "*****",
        )
        val channels = listOf(
            "UK| BBC ONE HD", "BBC One...", "ITV+", "[UK] ITV", "Sky Sports+ (HD)",
            "A&E", "RU| ЗВЕЗДА", "E4", "TV5 Monde - Europe",
            // Decoration at one end only is an eye-catcher on a real channel, not a divider.
            "*** Sky Sports Box Office", "UK| ESPN ###", "", "-",
        )

        for (d in dividers) assertThat(ChannelNameNormalizer.isSeparatorRow(d)).isTrue()
        for (c in channels) assertThat(ChannelNameNormalizer.isSeparatorRow(c)).isFalse()
    }

    @Test
    fun `an adult marker is never stripped so adult rows cannot fold into a kids channel`() {
        // Real shape: the provider tags adult rows `XXX -`, which used to read as a country code.
        val kids = ChannelNameNormalizer.normalize("Disney Channel HD")
        for (name in listOf("XXX - Disney Channel", "XXX| DISNEY CHANNEL FHD", "(XXX) Disney Channel")) {
            val adult = ChannelNameNormalizer.normalize(name)
            assertThat(adult.groupKey).isNotEqualTo(kids.groupKey)
            assertThat(adult.groupKey).startsWith("xxx")
        }
        // Real country codes are still stripped.
        assertThat(ChannelNameNormalizer.normalize("UK| Disney Channel").groupKey).isEqualTo(kids.groupKey)
    }

    @Test
    fun `adult names are recognised whole-word only`() {
        val adult = listOf("XXX - Foo", "US| ADULT Bar", "Late Night 18+", "Erotica HD", "porn tv")
        val fine = listOf("Disney Channel", "Sextet TV", "Taxxxi TV", "Adultery Weekly Podcast Radio")

        for (n in adult) assertThat(ChannelNameNormalizer.isAdultName(n)).isTrue()
        for (n in fine) assertThat(ChannelNameNormalizer.isAdultName(n)).isFalse()
        // `Adult Swim` is a real mainstream channel and the one honest false positive. A wrongly
        // "adult" row costs a missing guide; a wrongly "not adult" row costs far more, so the
        // marker errs loud. Locked in so it stays deliberate; the guide matcher carries its own
        // one-name exception so the channel keeps its guide (see EpgMatcherTest).
        assertThat(ChannelNameNormalizer.isAdultName("Adult Swim")).isTrue()
    }

    @Test
    fun `group keys ignore case punctuation and spacing`() {
        val keys = listOf("BBC One", "bbc-one", "B B C ONE", "BbcOne")
            .map { ChannelNameNormalizer.groupKeyOf(it) }

        assertThat(keys.distinct()).hasSize(1)
    }
}
