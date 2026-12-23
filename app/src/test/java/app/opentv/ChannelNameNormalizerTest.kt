/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.parser.ChannelNameNormalizer
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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

    private fun key(name: String) = ChannelNameNormalizer.normalize(name).groupKey

    @Test
    fun `names in other alphabets have keys of their own`() {
        // Up to 0.15.8 a key was made of the letters a to z and digits, so of each line here all were one
        // channel: `RU| НТВ` and `RU| ТНТ` both just "ru", `Россия 1` and `Матч! Футбол 1` both "1".
        val lists = listOf(
            listOf("RU| НТВ", "RU| ТНТ", "RU| ЗВЕЗДА", "RU| Первый канал"),
            listOf("НТВ HD", "ТНТ HD", "Матч ТВ HD", "Матч! Арена HD"),
            listOf("Россия 1", "Матч! Футбол 1", "Матч! Боец 1", "Канал +1"),
            listOf("GR| ΕΡΤ1", "GR| ΑΝΤ1", "GR| Βουλή 1"),
            listOf("AR| الجزيرة", "AR| العربية", "AR| روتانا سينما", "AR| روتانا خليجية"),
            listOf("ערוץ 12", "קשת 12", "חדשות 12"),
            listOf("IN| आज तक", "IN| ज़ी न्यूज़", "IN| दूरदर्शन"),
            listOf("湖南卫视 HD", "东方卫视 HD", "浙江卫视 HD"),
            listOf("テレビ東京 HD", "フジテレビ HD", "KBS1 한국 HD", "KBS1 부산 HD"),
            // Part of the name in Latin letters.
            listOf("MBC HD", "MBC مصر HD", "MBC دراما HD"),
            listOf("TV1000", "TV1000 Русское кино"),
        )
        for (names in lists) {
            assertWithMessage("$names").that(names.map(::key).distinct()).hasSize(names.size)
            for (name in names) assertWithMessage(name).that(ChannelNameNormalizer.normalize(name).keyFromName).isTrue()
        }
        // й counts as и with an accent.
        assertThat(key("RU| Первый канал HD")).isEqualTo("первыиканал")
        assertThat(ChannelNameNormalizer.wordEndsOf("Матч! Футбол 1")).containsExactly(4, 10, 11)
    }

    @Test
    fun `copies meet in every alphabet, however they are spelled`() {
        val copies = listOf(
            listOf("RU| ЗВЁЗДЫ HD", "Звезды FHD", "звёзды", "Звёзды 4K"),
            // The same letters, with й as one character and as two.
            listOf("Первый канал", "RU: Первый канал HD"),
            listOf("GR| ΣΚΑΪ HD", "Σκάι", "ΣΚΑΙ"),
            listOf("العربية", "العَرَبِيَّة HD", "الـعـربـيـة", "AR| العربية ᴴᴰ"),
            listOf("أخبار", "اخبار"),
            listOf("قناة 2", "قناة ٢"),
            listOf("शबनम", "IN| शबनम HD"),
        )
        for (names in copies) assertWithMessage("$names").that(names.map(::key).distinct()).hasSize(1)
        // A vowel sign isn't an accent: these are different words.
        assertThat(key("रेडियो मिर्ची")).isNotEqualTo(key("रेडियो मरची"))
        assertThat(key("ช่อง 3")).isNotEqualTo(key("ชอง 3"))
    }

    @Test
    fun `vowel signs stay in the name on screen`() {
        fun shown(name: String) = ChannelNameNormalizer.normalize(name).baseName
        assertThat(shown("IN| हिन्दी समाचार HD")).isEqualTo("हिन्दी समाचार")
        assertThat(shown("TH| ช่องวัน 31 ᴴᴰ")).isEqualTo("ช่องวัน 31")
        assertThat(shown("তারা মিউজিক")).isEqualTo("তারা মিউজিক")
        assertThat(shown("AR| قُرآن")).isEqualTo("قُرآن")
        assertThat(shown("RU| Первый")).isEqualTo("Первый")
        // What only decorates still goes, also what comes with an emoji.
        assertThat(shown("❤️ Love TV")).isEqualTo("Love TV")
        assertThat(shown("1️⃣ Harbour One")).isEqualTo("1 Harbour One")
        assertThat(shown("Х҉И҉Т")).isEqualTo("Х И Т")
        // Two Arabic vowel points with no letter to sit on, as seen in a real list.
        assertThat(shown("AR| \u0650\u0650Harbour One")).isEqualTo("Harbour One")
    }

    @Test
    fun `the former key is what 0_15_8 made of a name`() {
        val former = mapOf(
            "RU| ЗВЕЗДА" to "ru", "Первый канал HD" to "hd", "RU| Россия 24 FHD" to "24", "НОВОСТИ" to "",
            "Взрослые 18+" to "18", "MBC مصر" to "mbc", "CCTV-5+ 体育赛事" to "cctv5", "Канал One" to "1",
            // The same as the key itself in the Latin alphabet, accents and all.
            "UK| BBC ONE FHD" to "bbc1", "FR| Planète+ HD" to "plante", "TR| Show Türk" to "showtrk",
        )
        for ((name, key) in former) {
            assertWithMessage(name).that(ChannelNameNormalizer.normalize(name).formerKey).isEqualTo(key)
        }
        assertThat(key("FR| Planète+ HD")).isEqualTo("plante")
        assertThat(key("TR| Show Türk")).isEqualTo("showtrk")
    }

    @Test
    fun `the Latin part of a name`() {
        assertThat(ChannelNameNormalizer.latinPartOf("CCTV-1 综合")).isEqualTo("CCTV-1")
        assertThat(ChannelNameNormalizer.latinPartOf("Канал Disney HD")).isEqualTo("Disney HD")
        assertThat(ChannelNameNormalizer.latinPartOf("ЗВЕЗДА")).isEmpty()
        assertThat(ChannelNameNormalizer.latinPartOf("Planète+")).isEqualTo("Planète+")
    }

    @Test
    fun `group keys ignore case punctuation and spacing`() {
        val keys = listOf("BBC One", "bbc-one", "B B C ONE", "BbcOne")
            .map { ChannelNameNormalizer.groupKeyOf(it) }

        assertThat(keys.distinct()).hasSize(1)
    }
}
