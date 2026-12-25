/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.parser.ChannelNameNormalizer
import app.opentv.data.repo.EpgMatcher
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * The matcher's contract: prefer no match to a wrong match. A missing guide entry is an
 * annoyance with a manual override; a wrong one convinces the user the whole guide lies.
 */
class EpgMatcherTest {

    /** Shorthand: build an index from (epgId, displayName) pairs. */
    private fun index(vararg aliases: Pair<String, String>) =
        EpgMatcher.buildIndex(aliases.toList())

    /** Matches a provider channel name the way the app does: through its group key. */
    private fun EpgMatcher.Index.find(providerName: String): String? = matchName(providerName)

    @Test
    fun `a prefix that ends mid-word is not a match`() {
        // Real wrong matches: the provider key is a prefix of the guide key only because keys
        // have no spaces.
        val cases = listOf(
            "Bridge" to "Bridgeport Islanders",
            "Dave" to "Davenport",
            "TNA" to "TN.ar",
            "La" to "Laredo",
        )
        for ((provider, guide) in cases) {
            assertThat(index("x.id" to guide).find(provider)).isNull()
        }
    }

    @Test
    fun `a provider name with extra words that are not tags never claims a shorter guide name`() {
        // The extra words are the difference between channels: a local NBC affiliate is not the
        // guide's plain NBC, and ABC Kids is not ABC Boston.
        val idx = index("nbc.id" to "NBC", "abc.id" to "ABC Boston", "disc.id" to "Discovery")
        assertThat(idx.find("US| NBC 10 KNOXVILLE TN (WBIR)")).isNull()
        assertThat(idx.find("US| NBC 10 KNOXVILLE")).isNull()
        assertThat(idx.find("AU| ABC KIDS NATIONAL")).isNull()
        assertThat(idx.find("Discovery Science")).isNull()
    }

    @Test
    fun `a provider suffix that is a rarely used country code is not a feed tag`() {
        // Real: a guide alias that cleans to bare `NBC` sits on CNBC Canada, and `US| NBC SN HD` is
        // NBC Sports Network. `sn` is Senegal's code, not a feed suffix anyone appends.
        assertThat(index("ca.CNBC Canada" to "NBC").find("US| NBC SN HD")).isNull()
        // The suffixes providers do use still count.
        assertThat(index("x.id" to "NBC").find("US| NBC US")).isEqualTo("x.id")
    }

    @Test
    fun `a provider name may extend the guide name by tag words only`() {
        // Feed, region and `Channel` words on the provider side don't make it another channel.
        val cases = listOf(
            "Discovery Channel" to "Discovery",
            "History Channel" to "History",
            "Fox News Channel" to "Fox News",
            "US| CNN USA" to "CNN",
            "Disney Channel UK" to "Disney Channel",
            "Disney Channel UK" to "Disney",
            "US| HBO EAST" to "HBO",
            "UK| BBC ONE LONDON HD" to "BBC One",
        )
        for ((provider, guide) in cases) {
            assertThat(index("x.id" to guide).find(provider)).isEqualTo("x.id")
        }
    }

    @Test
    fun `a provider extension prefers the longest guide name and refuses a split`() {
        val idx = index("hbo.id" to "HBO", "hboeast.id" to "HBO East")
        assertThat(idx.find("US| HBO EAST USA")).isEqualTo("hboeast.id")
        // Both directions fit (`Disney` + channel, `Disney Channel` + uk) on different ids.
        val split = index("disney.id" to "Disney", "disneyuk.id" to "Disney Channel UK")
        assertThat(split.find("Disney Channel")).isNull()
    }

    @Test
    fun `names made only of tag words still match exactly`() {
        // Guide and provider agree exactly, so there is nothing to guess.
        val cases = listOf(
            "AR| TN" to "TN",
            "US| USA HD" to "USA",
            "USA" to "US| USA HD",
            "DE: BR HD" to "BR",
            "DE: HR HD" to "HR",
            "RU TV" to "RU TV",
            "Be TV" to "BeTV",
            "BeTV" to "Be TV",
            "My TV" to "My TV",
            "TV West" to "TV West",
            "Central TV" to "Central TV",
            "beIN" to "beIN",
        )
        for ((provider, guide) in cases) {
            assertThat(index("x.id" to guide).find(provider)).isEqualTo("x.id")
        }
    }

    @Test
    fun `a name made only of tag words never matches by prefix in either direction`() {
        // `USA East` is not `USA` with a feed tag: `USA` alone is too generic to extend.
        assertThat(index("usa.id" to "USA").find("US| USA EAST")).isNull()
        assertThat(index("usa.id" to "USA East").find("US| USA")).isNull()
        // `beIN` splits into the country codes `be` + `in`; a guide channel called `BE` is not it.
        assertThat(index("be.id" to "BE").find("beIN")).isNull()
        assertThat(index("rutv.id" to "RU TV").find("RU| RU")).isNull()
    }

    @Test
    fun `adult swim keeps its guide but adult-marked names around it do not`() {
        val idx = index("adultswim.us" to "Adult Swim", "cn.us" to "Cartoon Network")
        assertThat(idx.find("Adult Swim")).isEqualTo("adultswim.us")
        assertThat(idx.find("US| ADULT SWIM HD")).isEqualTo("adultswim.us")
        assertThat(idx.find("XXX Adult Swim")).isNull()
        assertThat(idx.find("Adult Swim 18+")).isNull()
        assertThat(idx.find("US| ADULT Cartoon Network HD")).isNull()
    }

    @Test
    fun `a guide name that extends the provider name on a word boundary still matches`() {
        // The number-word fold shifts offsets (one -> 1); the boundary must follow the key.
        assertThat(index("a.id" to "BBC1 London").find("UK| BBC ONE")).isEqualTo("a.id")
        assertThat(index("a.id" to "BBC One London").find("BbcOne")).isEqualTo("a.id")
    }

    @Test
    fun `extra guide words that name another channel are refused`() {
        // Each pair is a real guide where the longer name is a different channel.
        val cases = listOf(
            "ZDF" to "ZDF Info",
            "TVI" to "TVI Reality",
            "M6" to "M6 Music",
            "Sony Max" to "Sony Max 2",
            "NPO 1" to "NPO 1 Extra",
            "CBS West" to "CBS West Palm Beach",
            "Sky Cinema Due" to "Sky Cinema Due +24",
            "Zee Bangla" to "Zee Bangla Cinema",
            "Nat Geographic" to "Nat Geo Wild",
        )
        for ((provider, guide) in cases) {
            assertThat(index("x.id" to guide).find(provider)).isNull()
        }
        // The id form (`SkyCinemaDuePlus24.it`) must not smuggle the same thing in.
        assertThat(index("SkyCinemaDuePlus24.it" to "Sky Cinema Due +24").find("IT| SKY CINEMA DUE"))
            .isNull()
    }

    @Test
    fun `extra guide words that are only a region or feed tag are accepted`() {
        assertThat(index("a.id" to "US| BRAVO WEST").find("US| BRAVO HD")).isEqualTo("a.id")
        assertThat(index("a.id" to "AR| LBC (LB)").find("AR| LBC")).isEqualTo("a.id")
        assertThat(index("a.id" to "KIDS| DISNEY CHANNEL (CA)").find("KIDS| DISNEY")).isEqualTo("a.id")
        assertThat(index("bbc1.uk" to "BBC1.uk").find("BBC One")).isEqualTo("bbc1.uk")
    }

    @Test
    fun `a non-tag longer guide name vetoes a tag-only candidate`() {
        // If a plain `BBC One Plus 1` exists, `BBC One London` is not the only reading.
        val idx = index("lon.id" to "BBC One London", "plus.id" to "BBC One Plus Extra")
        assertThat(idx.find("BBC One")).isNull()
    }

    @Test
    fun `a name in another alphabet never matches on its country code`() {
        // Up to 0.15.8 the key of `RU| ЗВЕЗДА` was `ru`. That must not claim `RU TV` (tag word `tv`)
        // or any other `RU| …` guide entry.
        val idx = index(
            "rutv.ru" to "RU| RU TV",
            "ru.ru" to "RU",
            "zvezda.ru" to "RU| ZVEZDA",
        )
        assertThat(idx.matchName("RU| ЗВЕЗДА")).isNull()
        assertThat(idx.matchName("RU| НАШЕ НОВОЕ КИНО HD")).isNull()
        assertThat(idx.matchName("RU| ЧЕ!")).isNull()
        // Latin names are unaffected.
        assertThat(idx.matchName("RU| ZVEZDA HD")).isEqualTo("zvezda.ru")
    }

    @Test
    fun `a name with nothing of its own never matches on its tags`() {
        val idx = index("rutv.id" to "RU HD", "hd.id" to "HD")
        assertThat(idx.matchName("RU| HD")).isNull()
        assertThat(idx.matchName("HD")).isNull()
    }

    @Test
    fun `names in other alphabets find their guide`() {
        val idx = index(
            "a.id" to "Первый канал", "b.id" to "НТВ", "c.id" to "Матч ТВ HD", "d.id" to "Россия 1", "e.id" to "Россия 24",
            "f.id" to "Σκάι", "g.id" to "العربية", "h.id" to "आज तक",
        )
        assertThat(idx.find("RU| ПЕРВЫЙ КАНАЛ FHD")).isEqualTo("a.id")
        assertThat(idx.find("НТВ HD")).isEqualTo("b.id")
        assertThat(idx.find("Матч! ТВ")).isEqualTo("c.id")
        assertThat(idx.find("РОССИЯ-24 HD")).isEqualTo("e.id")
        assertThat(idx.find("GR| ΣΚΑΪ")).isEqualTo("f.id")
        assertThat(idx.find("AR| العَرَبِيَّة HD")).isEqualTo("g.id")
        assertThat(idx.find("IN| आज तक HD")).isEqualTo("h.id")
        // The rules are those for every name: another number or another word is another channel.
        for (other in listOf("ТНТ", "Россия 2", "Россия", "Первый", "Матч! Футбол 1", "24", "1", "العربية الحدث")) {
            assertWithMessage(other).that(idx.find(other)).isNull()
        }
    }

    @Test
    fun `words in a second alphabet may be left out by one side`() {
        // By the guide, or by the provider.
        assertThat(index("a.id" to "CCTV1").find("CN| CCTV-1 综合 HD")).isEqualTo("a.id")
        assertThat(index("a.id" to "CCTV-1 综合").find("CCTV1")).isEqualTo("a.id")
        assertThat(index("a.id" to "Discovery Channel").find("Discovery Россия HD")).isEqualTo("a.id")
        // The whole name goes first, in whichever guide it is.
        val plain = index("a.id" to "MBC")
        val both = index("b.id" to "MBC", "c.id" to "MBC مصر")
        assertThat(both.find("AR| MBC مصر HD")).isEqualTo("c.id")
        assertThat(both.find("AR| MBC HD")).isEqualTo("b.id")
        assertThat(EpgMatcher.matchName("AR| MBC مصر HD", listOf(plain, both))).isEqualTo("c.id")
        // Where the list has an MBC as well, the other one isn't it.
        assertThat(EpgMatcher.matchName("AR| MBC مصر HD", listOf(plain))).isEqualTo("a.id")
        assertThat(EpgMatcher.matchName("AR| MBC مصر HD", listOf(plain), listed = setOf("mbc"))).isNull()
        assertThat(EpgMatcher.matchName("AR| MBC HD", listOf(plain), listed = setOf("mbc"))).isEqualTo("a.id")
        // Two that both have such words are only the same if the words are.
        assertThat(index("a.id" to "MBC دراما").find("MBC مصر")).isNull()
        // Which of the two it is, the Latin part doesn't say.
        assertThat(index("a.id" to "CCTV-5 体育", "b.id" to "CCTV-5+ 体育赛事").find("CCTV5")).isNull()
        // A number or a country alone is no name.
        assertThat(index("a.id" to "24").find("Россия 24")).isNull()
        assertThat(index("a.id" to "RU").find("Матч ТВ (RU)")).isNull()
        assertThat(index("a.id" to "Матч ТВ (RU)").find("RU")).isNull()
    }

    @Test
    fun `a guide name in another alphabet is not indexed under its country code`() {
        // Guide side of the same bug: `RU| КИНО ТВ` must not become the key `ru` and then be
        // found by an unrelated provider channel called just `RU`.
        val idx = index("kino.ru" to "RU| КИНО ТВ")
        assertThat(idx.matchName("RU")).isNull()
        assertThat(idx.matchName("RU| RU")).isNull()
    }

    @Test
    fun `word ends follow the folded key`() {
        assertThat(ChannelNameNormalizer.wordEndsOf("BBC One London")).containsExactly(3, 4, 10)
        assertThat(ChannelNameNormalizer.wordEndsOf("BridgeTV")).containsExactly(6, 8)
    }

    @Test
    fun `provider channel matches guide channel by normalised name`() {
        val idx = index("bbc1.uk" to "BBC One", "itv1.uk" to "ITV1")

        assertThat(idx.find("UK| BBC ONE FHD")).isEqualTo("bbc1.uk")
        assertThat(idx.find("UK - ITV 1 HD")).isEqualTo("itv1.uk")
    }

    @Test
    fun `the raw guide id is matchable too`() {
        // Providers that do fill in epg_channel_id often use the id form directly.
        val idx = index("bbc1.uk" to "BBC One")

        assertThat(idx.find("bbc1.uk")).isEqualTo("bbc1.uk")
    }

    @Test
    fun `unique prefix matches are accepted`() {
        val idx = index("bbc1london.uk" to "BBC One London")

        // Provider says just "BBC One"; the only candidate is the London region — take it.
        assertThat(idx.find("UK| BBC ONE")).isEqualTo("bbc1london.uk")
    }

    @Test
    fun `ambiguous prefix matches are refused`() {
        val idx = index(
            "bbc1london.uk" to "BBC One London",
            "bbc1wales.uk" to "BBC One Wales",
        )

        // Two regions fit and nothing exact does. Guessing here shows the wrong regional
        // news against the channel — refuse, and let the manual override decide.
        assertThat(idx.find("UK| BBC ONE")).isNull()
    }

    @Test
    fun `colliding display names disable exact matching for that key`() {
        val idx = index(
            "cnn.us" to "CNN",
            "cnn.int" to "CNN",
        )

        assertThat(idx.find("CNN")).isNull()
    }

    @Test
    fun `a channel that the guide has in two qualities is one channel`() {
        val idx = index("bbc1.uk" to "BBC One", "bbc1hd.uk" to "BBC One HD")
        assertThat(idx.find("UK| BBC ONE")).isEqualTo("bbc1.uk")
        assertThat(idx.find("UK| BBC ONE HD")).isEqualTo("bbc1hd.uk")
        // The nearest, where the guide doesn't have that quality.
        assertThat(idx.find("UK| BBC ONE SD")).isEqualTo("bbc1.uk")
        assertThat(idx.find("UK| BBC ONE FHD")).isEqualTo("bbc1hd.uk")
        assertThat(idx.find("BBC 1 4K")).isEqualTo("bbc1hd.uk")
        assertThat(idx.find("UK| BBC ONE HEVC 50fps")).isEqualTo("bbc1.uk")
        // Whoever knows better than the name says so.
        assertThat(EpgMatcher.matchName("UK| BBC ONE", listOf(idx), quality = 300)).isEqualTo("bbc1hd.uk")
    }

    @Test
    fun `nor is it two channels where the names differ in a tag word as well`() {
        val shorter = index("disc.id" to "Discovery", "dischd.id" to "Discovery HD")
        assertThat(shorter.find("Discovery Channel")).isEqualTo("disc.id")
        assertThat(shorter.find("Discovery Channel HD")).isEqualTo("dischd.id")
        // Here the ids are names that fit, too.
        val longer = index("BBC.One.London.uk" to "BBC One London", "BBC.One.London.HD.uk" to "BBC One London HD")
        assertThat(longer.find("UK| BBC ONE")).isEqualTo("BBC.One.London.uk")
        assertThat(longer.find("UK| BBC ONE HD")).isEqualTo("BBC.One.London.HD.uk")
        // Two regions are still two channels.
        val regions = index("lon.uk" to "BBC One London", "lonhd.uk" to "BBC One London HD", "wal.uk" to "BBC One Wales HD")
        assertThat(regions.find("UK| BBC ONE HD")).isNull()
        assertThat(regions.find("UK| BBC ONE LONDON HD")).isEqualTo("lonhd.uk")
    }

    @Test
    fun `of a channel's qualities one that has programmes is taken`() {
        val names = listOf("bbc1.uk" to "BBC One", "bbc1hd.uk" to "BBC One HD", "cnn.us" to "CNN", "cnn.int" to "CNN", "e4.uk" to "E4")
        fun found(channel: String, vararg filled: String) = EpgMatcher.buildIndex(names, filled.toSet()).find(channel)
        assertThat(found("UK| BBC ONE HD", "bbc1.uk")).isEqualTo("bbc1.uk")
        assertThat(found("UK| BBC ONE", "bbc1hd.uk")).isEqualTo("bbc1hd.uk")
        // Two of the same name are two channels, whichever has programmes.
        assertThat(found("CNN", "cnn.us", "cnn.int")).isNull()
        assertThat(found("CNN", "cnn.int")).isNull()
        assertThat(found("CNN")).isNull()
        assertThat(found("UK| BBC ONE HD")).isEqualTo("bbc1hd.uk")
        // The only one there is stays, so that its programmes show as soon as there are any.
        assertThat(found("UK| E4 HD", "bbc1.uk")).isEqualTo("e4.uk")
        // The Latin part of a name finds the one with programmes, too.
        val chinese = listOf("a.cn" to "CCTV-1 综合", "b.cn" to "CCTV-1 综合 HD", "c.cn" to "CCTV-2 财经")
        assertThat(EpgMatcher.buildIndex(chinese, setOf("a.cn")).find("CCTV1 HD")).isEqualTo("a.cn")
        assertThat(EpgMatcher.buildIndex(chinese, setOf("c.cn")).find("CCTV1 HD")).isEqualTo("b.cn")
    }

    /** Tvheadend's own guide has all channels under their names, also when it doesn't know what is on. */
    @Test
    fun `a guide that only lists the channels leaves them to the one that has programmes`() {
        val server = listOf("0a1" to "Das Erste HD", "0a2" to "ZDF HD", "0a3" to "Discovery Channel HD", "0a4" to "SPORT1 HD", "0a5" to "CNN HD")
        val filled = listOf("ard.de" to "Das Erste", "zdf.de" to "ZDF", "zdfhd.de" to "ZDF HD", "disc.de" to "Discovery")
        fun found(channel: String, vararg more: Pair<String, String>) =
            EpgMatcher.buildIndex(listOf(server, filled + more), (filled + more).map { it.first }.toSet()).find(channel)
        assertThat(found("Das Erste HD")).isEqualTo("ard.de")
        assertThat(found("ZDF HD")).isEqualTo("zdfhd.de")
        assertThat(found("ZDF")).isEqualTo("zdf.de")
        assertThat(found("Discovery Channel HD")).isEqualTo("disc.de")
        // What the other guide has may still be another channel.
        assertThat(found("SPORT1 HD", "sport1plus.de" to "SPORT1+")).isEqualTo("0a4")
        assertThat(found("SPORT1+ HD", "sport1plus.de" to "SPORT1+")).isEqualTo("sport1plus.de")
        assertThat(found("US| CNN HD", "cnn.uk" to "CNN")).isEqualTo("0a5")
        assertThat(found("CNN HD", "cnn.uk" to "CNN")).isEqualTo("cnn.uk")
    }

    @Test
    fun `a guide that has both a channel and its sister doesn't mix them up`() {
        val guide = listOf("sn.ca2" to "Sportsnet 4K", "snwest.ca2" to "Sportsnet West HD")
        // Nothing is on in the west, as far as this guide knows, and the provider's own knows nothing at all.
        for (guides in listOf(listOf(guide), listOf(listOf("0a1" to "Sportsnet West"), guide))) {
            val idx = EpgMatcher.buildIndex(guides, setOf("sn.ca2"))
            assertThat(idx.find("CA| SPORTSNET WEST HD")).isEqualTo("snwest.ca2")
            assertThat(idx.find("CA| SPORTSNET HD")).isEqualTo("sn.ca2")
        }
    }

    @Test
    fun `of two guides that both have a channel the first is taken, if it is surely the same`() {
        fun found(channel: String, one: Pair<String, String>, two: Pair<String, String>) =
            EpgMatcher.buildIndex(listOf(listOf(one), listOf(two)), setOf(one.first, two.first)).find(channel)
        assertThat(found("BBC TWO HD", "bbc2.uk" to "BBC Two", "BBC.Two.uk" to "BBC Two")).isEqualTo("bbc2.uk")
        assertThat(found("UK| BBC TWO HD", "bbc2.uk" to "BBC Two", "BBC.Two.HD.uk" to "BBC Two HD")).isEqualTo("BBC.Two.HD.uk")
        assertThat(found("CNN HD", "cnn.us" to "CNN", "cnn.uk" to "CNN")).isNull()
        assertThat(found("UK| CNN HD", "cnn.us" to "CNN", "cnn.uk" to "CNN")).isEqualTo("cnn.uk")
        assertThat(found("CNN HD", "1001" to "CNN", "cnn" to "CNN")).isNull()
    }

    @Test
    fun `channels whose names differ in what the key leaves out are told apart by the whole name`() {
        val plus = index("sport1.de" to "SPORT1", "sport1plus.de" to "SPORT1+")
        assertThat(plus.find("DE| SPORT1 HD")).isEqualTo("sport1.de")
        assertThat(plus.find("DE| SPORT1+ HD")).isEqualTo("sport1plus.de")
        assertThat(plus.find("Sport 1 Plus")).isEqualTo("sport1plus.de")
        val accent = index("tva.ca" to "TVA", "teva.fr" to "Téva", "tevahd.fr" to "Téva HD")
        assertThat(accent.find("CA| TVA FHD")).isEqualTo("tva.ca")
        assertThat(accent.find("FR| TÉVA FHD")).isEqualTo("tevahd.fr")
    }

    @Test
    fun `two countries' channels stay two, whatever the quality`() {
        // The country stands in the name or, more often, in the id.
        for (idx in listOf(
            index("1" to "US| CNN", "2" to "UK| CNN HD"),
            index("1" to "USA: CNN", "2" to "GB: CNN HD"),
        )) {
            assertThat(idx.find("US| CNN HD")).isEqualTo("1")
            assertThat(idx.find("UK| CNN")).isEqualTo("2")
            assertThat(idx.find("CNN HD")).isNull()
            assertThat(idx.find("DE| CNN HD")).isNull()
        }
        val ids = index("Comedy.Central.us2" to "Comedy Central", "Comedy.Central.HD.uk" to "Comedy Central HD")
        assertThat(ids.find("US| COMEDY CENTRAL HD")).isEqualTo("Comedy.Central.us2")
        assertThat(ids.find("USA| COMEDY CENTRAL HD")).isEqualTo("Comedy.Central.us2")
        assertThat(ids.find("UK| COMEDY CENTRAL")).isEqualTo("Comedy.Central.HD.uk")
        assertThat(ids.find("COMEDY CENTRAL HD")).isNull()
        assertThat(ids.find("DE| COMEDY CENTRAL HD")).isNull()
        // The same in the tier for names that differ in a tag word.
        val shorter = index("disc.us" to "Discovery", "dischd.uk" to "Discovery HD")
        assertThat(shorter.find("US| DISCOVERY CHANNEL HD")).isEqualTo("disc.us")
        assertThat(shorter.find("DISCOVERY CHANNEL HD")).isNull()
        // A guide that doesn't say may mean any country.
        val unsaid = index("cc.us" to "Comedy Central", "cc" to "Comedy Central")
        assertThat(unsaid.find("US| COMEDY CENTRAL")).isEqualTo("cc.us")
        assertThat(unsaid.find("DE| COMEDY CENTRAL")).isEqualTo("cc")
        assertThat(unsaid.find("COMEDY CENTRAL")).isNull()
        // `VIP|` is no country, and `AR|` is Arabic at least as often as Argentina.
        val sports = index("bein1.qa" to "beIN Sports 1", "bein1.fr" to "FR| beIN SPORTS 1 HD")
        assertThat(sports.find("VIP| BEIN SPORTS 1 HD")).isNull()
        assertThat(sports.find("AR| BEIN SPORTS 1 HD")).isNull()
        // Only one country's to be had: that has always been taken.
        assertThat(index("cnn.uk" to "CNN").find("US| CNN HD")).isEqualTo("cnn.uk")
    }

    @Test
    fun `two qualities are one channel in other alphabets as well`() {
        val idx = index("a.id" to "Первый канал", "b.id" to "ПЕРВЫЙ КАНАЛ HD", "c.id" to "CCTV-1 综合", "d.id" to "CCTV-1 综合 HD")
        assertThat(idx.find("RU| Первый канал")).isEqualTo("a.id")
        assertThat(idx.find("RU| Первый канал FHD")).isEqualTo("b.id")
        assertThat(idx.find("CN| CCTV1")).isEqualTo("c.id")
        assertThat(idx.find("CN| CCTV1 HD")).isEqualTo("d.id")
        // Other words after the same Latin ones are another channel, whatever the quality.
        assertThat(index("a.id" to "CCTV-5 体育", "b.id" to "CCTV-5 足球 HD").find("CCTV5 HD")).isNull()
    }

    @Test
    fun `another name of a channel is matched exactly or not at all`() {
        val idx = EpgMatcher.buildIndex(listOf(listOf("sho.id" to "SHOW", "espn.id" to "ESPN HD", "ard.de" to "ARD")), otherNames = true)
        assertThat(idx.find("US| SHOW HD")).isEqualTo("sho.id")
        assertThat(idx.find("US| ESPN FHD")).isEqualTo("espn.id")
        assertThat(idx.find("DE| ARD HD")).isEqualTo("ard.de")
        assertThat(idx.find("TR| SHOW TV")).isNull()
        assertThat(idx.find("sho.id")).isNull()
    }

    @Test
    fun `unknown channels match nothing`() {
        val idx = index("bbc1.uk" to "BBC One")

        assertThat(idx.find("UK| SOME SHOP CHANNEL")).isNull()
    }

    @Test
    fun `keys too short to mean anything never match`() {
        val idx = index("e.uk" to "E")

        assertThat(idx.find("E")).isNull()
        // But two characters is a real channel name in Britain.
        val e4 = index("e4.uk" to "E4")
        assertThat(e4.find("UK| E4 HD")).isEqualTo("e4.uk")
    }

    @Test
    fun `a guide name that is only a tag word never becomes a match target`() {
        // Real: the guide's `BYU-TV` reads `BYU-` as a country prefix, leaving the key `tv`, and a
        // provider's `XXX - RAW TV` strips to the same key. They are unrelated channels.
        val idx = index("BYU-TV.us2" to "BYU-TV")

        assertThat(idx.find("XXX - RAW TV")).isNull()
        assertThat(idx.find("US| TV HD")).isNull()
    }

    @Test
    fun `a provider name that is only tag words gets no match`() {
        val idx = index("tv.uk" to "TV Channel", "tvwest.uk" to "TV West")

        assertThat(idx.find("XXX - RAW TV")).isNull()
        assertThat(idx.find("UK| HD")).isNull()
    }

    @Test
    fun `divider rows never match the real channel they are named after`() {
        // Real: category dividers that are playable rows in the provider list.
        val idx = index(
            "relaxtv.cz" to "CZ| RELAX TV",
            "romaniatv.ro" to "RO| ROMANIA TV",
            "prime.hu" to "HU| PRIME",
        )

        assertThat(idx.find("###### RELAX 4K ######")).isNull()
        assertThat(idx.find("###### ROMANIA ######")).isNull()
        assertThat(idx.find("#### PRIME ᴿᴬᵂ ⁶⁰ᶠᵖˢ #####")).isNull()
        // The real channel of the same name still matches.
        assertThat(idx.find("HU| PRIME")).isEqualTo("prime.hu")
    }

    @Test
    fun `adult channels never borrow a mainstream guide and never lend theirs`() {
        val idx = index(
            "disney.us" to "Disney Channel",
            "cartoonnetwork.us" to "Cartoon Network",
            "adultswim.us" to "Adult Swim",
            "xxxsomething.us" to "XXX Something",
        )

        assertThat(idx.find("XXX - Disney Channel")).isNull()
        assertThat(idx.find("XXX| Cartoon Network")).isNull()
        assertThat(idx.find("US| ADULT Cartoon Network HD")).isNull()
        assertThat(idx.find("18+ Disney Channel")).isNull()
        assertThat(idx.find("XXX Something")).isNull()
        // The mainstream channels still match, and so does a real name that merely contains the word.
        assertThat(idx.find("US| DISNEY CHANNEL HD")).isEqualTo("disney.us")
        assertThat(idx.find("Cartoon Network")).isEqualTo("cartoonnetwork.us")
    }

    @Test
    fun `end to end - the exact names from the reporting provider`() {
        // The names that started all this, verbatim from the screen.
        val idx = index(
            "bbc1.uk" to "BBC One",
            "bbc2.uk" to "BBC Two",
            "channel4.uk" to "Channel 4",
            "skyatlantic.uk" to "Sky Atlantic",
        )

        assertThat(idx.find("UK| BBC ONE HD/RAW")).isEqualTo("bbc1.uk")
        assertThat(idx.find("UK| BBC TWO FHD")).isEqualTo("bbc2.uk")
        assertThat(idx.find("UK| CHANNEL 4 hevc")).isEqualTo("channel4.uk")
        assertThat(idx.find("UK| SKY ATLANTIC ᴴᴰ")).isEqualTo("skyatlantic.uk")
    }

    @Test
    fun `central, vip, international and europe are part of a name, not a feed tag`() {
        val pairs = listOf(
            "Comedy Central" to "Comedy",
            "Sky Cinema VIP" to "Sky Cinema",
            "CNN International" to "CNN",
            "Eurosport Europe" to "Eurosport",
        )
        for ((a, b) in pairs) {
            // Either side may be the longer one.
            assertThat(index("x.id" to b).find(a)).isNull()
            assertThat(index("x.id" to a).find(b)).isNull()
        }
    }

    @Test
    fun `feed and region tags still extend a name`() {
        val cases = listOf(
            "Discovery Channel" to "Discovery",
            "UK| BBC ONE LONDON HD" to "BBC One",
            "US| CNN USA" to "CNN",
            "US| HBO EAST" to "HBO",
        )
        for ((provider, guide) in cases) {
            assertThat(index("x.id" to guide).find(provider)).isEqualTo("x.id")
        }
    }

    @Test
    fun `a banner on one side only keeps the guide, a divider gets none`() {
        val idx = index("sbo.uk" to "Sky Sports Box Office", "news.uk" to "News", "uks.uk" to "UK Sports")
        assertThat(idx.find("*** Sky Sports Box Office")).isEqualTo("sbo.uk")
        assertThat(idx.find("===== UK SPORTS =====")).isNull()
        assertThat(idx.find("#### NEWS ####")).isNull()
    }

    @Test
    fun `adult swim feeds keep their guide`() {
        assertThat(index("as.uk" to "Adult Swim").find("Adult Swim UK")).isEqualTo("as.uk")
        assertThat(index("as.ca" to "Adult Swim Canada").find("Adult Swim Canada HD")).isEqualTo("as.ca")
        assertThat(index("as.ca" to "Adult Swim Canada").find("XXX Adult Swim")).isNull()
        assertThat(index("as.us" to "Adult Swim").find("XXX Adult Swim")).isNull()
        assertThat(index("as.us" to "Adult Swim").find("Adult Swim XXX")).isNull()
    }
}
