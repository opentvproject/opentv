/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.parser

import app.opentv.core.SearchFold
import java.text.Normalizer

/**
 * Tells radio stations apart from television channels.
 *
 * Providers send both in the same list. Some say which is which; for the rest the only clue is a
 * category called "Radio". The two mistakes are not equal: a station taken for television plays
 * behind a black picture, as it always has, but a television channel taken for radio has no picture
 * at all. So a category only counts when its name leaves no doubt.
 */
object RadioMarks {

    /** Xtream's `stream_type`: `radio_streams` for a station, `live` or `created_live` for television. */
    fun isRadioStream(streamType: String?): Boolean =
        streamType?.trim()?.startsWith("radio", ignoreCase = true) == true

    /** The `radio="true"` a playlist can put on an entry. */
    fun isRadioAttribute(value: String?): Boolean = value?.trim()?.lowercase() in YES

    /** Whether [name] says that everything filed under it is radio. */
    fun isRadioCategory(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        // Folds decoration as well as accents: providers write ᴿᴬᴰᴵᴼ and 𝐑𝐀𝐃𝐈𝐎 to stand out.
        val folded = SearchFold.fold(Normalizer.normalize(name, Normalizer.Form.NFKD))
        if (wordsOf(folded).any { word -> word in PICTURE || PICTURE_STEMS.any { it in word } }) return false
        if (RADIO_UNSPACED.any { it in name }) return "tv" !in folded && PICTURE_UNSPACED.none { it in name }
        // "Kids & Radio" is two things, and only one of them is radio.
        val parts = folded.split(JOINED).map(::wordsOf).filter { it.isNotEmpty() }
        return parts.any(::namesRadio) &&
            parts.all { part -> namesRadio(part) || part.all { it.length <= TAG_LENGTH || it in SOUND } }
    }

    /**
     * The key that folds the copies of one station into a row, or "" when the name gives none.
     *
     * Kept apart from television's: a station called like a channel would otherwise count as one of its
     * qualities, and switching quality would lose the picture.
     */
    fun groupKey(name: ChannelNameNormalizer.Normalized): String =
        if (name.keyFromName) "radio:${name.groupKey}" else ""

    private fun namesRadio(words: List<String>): Boolean = words.any { it in RADIO }

    private fun wordsOf(text: String): List<String> = text.split(BETWEEN_WORDS).filter { it.isNotEmpty() }

    private val YES = setOf("true", "1", "yes")

    /** `UK`, `FM`, `DAB`: too short to be a topic of its own. */
    private const val TAG_LENGTH = 3

    /** Vowel signs count as part of a word: Hindi and its neighbours write them as marks, not letters. */
    private val BETWEEN_WORDS = Regex("""[^\p{L}\p{M}\p{N}]+""")

    private val JOINED = Regex("""[&+/,;]| (?:and|und|et|y|e|i|och|og|ve|и|і|та|και) """)

    private fun folded(words: String): Set<String> =
        words.split(Regex("""\s+""")).filter { it.isNotEmpty() }.mapTo(HashSet()) { SearchFold.fold(it) }

    private val RADIO = folded(
        """
        radio radios webradio webradios internetradio radiostation radiostations radiosender radiostationen
        radiokanäle hörfunk radiozender radiozenders radiokanaler radiostationer radioer radiot radiokanavat
        radioasemat raadio raadiod útvarp raidió radyo radyolar radyoları rádio rádios rádia rádió rádiók
        rádióadók rozhlas rozhlasy radia radiowe radiostacje radijas radijo radija radijske radiostanice
        radiouri radiolar redio
        радио радиостанции радиостанция радиостанций радиоканалы радија радіо радіостанції радыё
        ράδιο ραδιόφωνο ραδιόφωνα ραδιοφωνία ραδιοφωνικά ραδιοφωνικοί ραδιοσταθμοί
        راديو الراديو راديوهات إذاعة الإذاعة إذاعات الإذاعات اذاعه رادیو رادیوها ریڈیو רדיו הרדיו
        रेडियो रेडिओ রেডিও ਰੇਡੀਓ રેડિયો ரேடியோ வானொலி రేడియో რადიო ռադիո
        电台 電台
        """,
    )

    /** Beside "radio" in a joined name these are still about sound. */
    private val SOUND = folded("podcast podcasts audio sound sounds online internet live")

    /** Words that promise a picture, or that music channels with one are just as likely filed under. */
    private val PICTURE = folded(
        """
        tv tvs hdtv times video videos videoclip videoclips clip clips vision visual visione visión cam cams webcam
        webcams kamera kameras film films movie movies 4k 8k uhd fhd 2160p 1080p hevc тв видео טלוויזיה טלויזיה
        music musik musique musica música músicas muziek muzyka muzika müzik musikk musiikki muzică hudba zene
        музыка музика μουσική موسيقى الموسيقى מוזיקה
        """,
    )

    /** Television in many languages, whatever comes before or after. */
    private val PICTURE_STEMS = folded("tele fernseh теле τηλε تلفز تلفاز تليفز تلویزیون")

    // Written without spaces, so there are no whole words to compare; and never folded, because
    // without its vowel signs the Thai word for radio is also the start of the one for science.
    private val RADIO_UNSPACED = listOf("广播", "廣播", "收音机", "收音機", "ラジオ", "라디오", "วิทยุ")
    private val PICTURE_UNSPACED = listOf("电视", "電視", "影视", "影視", "テレビ", "텔레비전", "티비", "โทรทัศน์", "ทีวี")
}
