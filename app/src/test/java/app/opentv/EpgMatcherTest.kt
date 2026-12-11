/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.parser.ChannelNameNormalizer
import app.opentv.data.repo.EpgMatcher
import com.google.common.truth.Truth.assertThat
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
    fun `a provider name with extra words never claims a shorter guide name`() {
        // The extra words are the difference between channels: a local NBC affiliate is not the
        // guide's plain NBC, and ABC Kids is not ABC Boston.
        val idx = index("nbc.id" to "NBC", "abc.id" to "ABC Boston", "bbc.id" to "BBC One")
        assertThat(idx.find("US| NBC 10 KNOXVILLE TN (WBIR)")).isNull()
        assertThat(idx.find("AU| ABC KIDS NATIONAL")).isNull()
        assertThat(idx.find("UK| BBC ONE LONDON HD")).isNull()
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
        assertThat(index("a.id" to "AR| LBC INTERNATIONAL").find("AR| LBC")).isEqualTo("a.id")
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
    fun `a name with no letters of its own never matches on its country code`() {
        // `RU| ЗВЕЗДА` has nothing the key can be built from, so the normaliser falls back to
        // the raw string and the key becomes `ru`. That must not claim `RU TV` (tag word `tv`)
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
    fun `a guide name with no letters of its own is not indexed under its country code`() {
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

        assertThat(idx.match(ChannelNameNormalizer.groupKeyOf("bbc1.uk"))).isEqualTo("bbc1.uk")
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
    fun `unknown channels match nothing`() {
        val idx = index("bbc1.uk" to "BBC One")

        assertThat(idx.find("UK| SOME SHOP CHANNEL")).isNull()
    }

    @Test
    fun `keys too short to mean anything never match`() {
        val idx = index("e.uk" to "E")

        assertThat(idx.match("e")).isNull()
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
}
