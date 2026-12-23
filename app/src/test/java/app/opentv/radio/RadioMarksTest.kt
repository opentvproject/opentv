/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import app.opentv.data.parser.ChannelNameNormalizer
import app.opentv.data.parser.RadioMarks
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** Which channels are radio. Calling a television channel a station would take its picture away. */
class RadioMarksTest {

    @Test
    fun `an Xtream panel's own kinds of stream`() {
        for (radio in listOf("radio_streams", "radio", "Radio_Streams", " radio ")) {
            assertWithMessage(radio).that(RadioMarks.isRadioStream(radio)).isTrue()
        }
        for (other in listOf("live", "created_live", "movie", "", null)) {
            assertWithMessage("$other").that(RadioMarks.isRadioStream(other)).isFalse()
        }
    }

    @Test
    fun `the radio attribute of a playlist`() {
        for (yes in listOf("true", "TRUE", "1", "yes", " true ")) {
            assertWithMessage(yes).that(RadioMarks.isRadioAttribute(yes)).isTrue()
        }
        for (no in listOf("false", "0", "no", "", null)) {
            assertWithMessage("$no").that(RadioMarks.isRadioAttribute(no)).isFalse()
        }
    }

    @Test
    fun `categories that are plainly radio, in many languages`() {
        val names = listOf(
            "Radio", "RADIO", "Radios", "UK| RADIO", "UK | Radio HD", "[DE] Radio", "Radio - UK", "BBC Radio", "Radio Stations",
            "Web Radio", "Radio FM/AM", "DAB+ Radio", "UK/Radio", "Radio & Podcasts", "📻 Radio", "### RADIO ###",
            "ᴿᴬᴰᴵᴼ", "𝐑𝐀𝐃𝐈𝐎", "ＲＡＤＩＯ",
            "Rádio", "Rádios Portugal", "Radiosender", "Hörfunk", "Radiozenders", "Radiokanaler", "Radiot", "Raadio",
            "Stacje radiowe", "Rádiók", "Český rozhlas", "Radyo", "TR | Radyolar", "Posturi de radio", "Radio stanice",
            "Радио", "Радиостанции", "Радіо", "RU - РАДИО", "Ραδιόφωνο", "ΡΑΔΙΟΦΩΝΟ", "Ραδιοφωνικοί σταθμοί",
            "راديو", "AR| الراديو", "إذاعة", "إذاعات القرآن", "رادیو", "ریڈیو", "רדיו", "रेडियो", "রেডিও",
            "라디오", "한국라디오", "ラジオ", "广播", "中央广播电台", "電台", "วิทยุ", "રેડિયો", "რადიო", "ռադիո",
        )
        for (name in names) assertWithMessage(name).that(RadioMarks.isRadioCategory(name)).isTrue()
    }

    @Test
    fun `categories that only look like radio, or are not only radio`() {
        val names = listOf(
            "Radio Times TV", "Radio Times", "Radio TV", "TV & Radio", "TV/Radio", "Radio+TV", "Radio Italia TV", "RadioTV",
            "Radio Télévision Suisse", "Radio-Televizija Srbije", "Rádio e Televisão", "Radiotelevisione", "Radio Fernsehen",
            "Радио и телевидение", "Радио ТВ", "Ραδιοτηλεόραση", "Ραδιόφωνο & Τηλεόραση", "الراديو والتلفزيون", "إذاعة وتلفزيون",
            "广播电视", "香港電台電視", "ラジオ・テレビ", "TV라디오", "วิทยุโทรทัศน์",
            "Music & Radio", "Radio Music", "Musik und Radio", "Muziek en Radio", "Müzik Radyo", "Kids & Radio", "Radio and News",
            "Radio y Deportes", "Visual Radio", "Radio Webcams", "Radio 4K",
            "Radiology", "Radiohead", "Radioactive", "Gladiadores", "Eradio", "วิทยาศาสตร์", "Sport", "News", "4", "", "   ", null,
        )
        for (name in names) assertWithMessage("$name").that(RadioMarks.isRadioCategory(name)).isFalse()
    }

    @Test
    fun `copies of a station share a key, and television never has it`() {
        fun key(name: String) = RadioMarks.groupKey(ChannelNameNormalizer.normalize(name))
        assertThat(key("UK| Harbour FM HD")).isEqualTo(key("Harbour FM"))
        assertThat(key("Harbour One ᴴᴰ")).isEqualTo(key("Harbour 1"))
        assertThat(key("Harbour FM")).isNotEqualTo(ChannelNameNormalizer.normalize("Harbour FM").groupKey)
        assertThat(key("RU| Русское Радио")).isNotEqualTo(key("RU| Европа Плюс"))
        assertThat(key("RU| Русское Радио HD")).isEqualTo(key("Русское Радио"))
        assertThat(key("Радио 7")).isNotEqualTo(key("Авторадио 7"))
        assertThat(key("रेडियो मिर्ची")).isNotEqualTo(key("रेडियो मरची"))
        assertThat(key("***")).isEmpty()
    }
}
