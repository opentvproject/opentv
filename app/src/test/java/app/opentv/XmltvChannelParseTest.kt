/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Programme
import app.opentv.data.parser.XmltvParser
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Covers the `<channel>` half of the parser.
 *
 * The programme half was already tested; the channel half was not, and it is the half the
 * EPG matcher depends on entirely — every alias in `epg_channels` comes from here. A guide
 * whose `<channel>` elements are silently dropped still ingests programmes normally, so the
 * failure shows up much later as "the guide is empty" with no error anywhere.
 */
// Robolectric 4.13 has no SDK 35 image yet; the parser touches nothing version-specific.
// A plain Application avoids booting OpenTvApp, which schedules WorkManager on start — the
// parser needs an Android runtime for android.util.Xml and nothing else.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class XmltvChannelParseTest {

    private data class Parsed(
        val aliases: List<Pair<String, String?>>,
        val programmes: List<Programme>,
        val stats: XmltvParser.Stats,
    )

    private suspend fun parse(xml: String): Parsed {
        val aliases = mutableListOf<Pair<String, String?>>()
        val programmes = mutableListOf<Programme>()
        val stats = XmltvParser.parse(
            input = xml.byteInputStream(),
            feedId = 1L,
            onChannelAlias = { id, names -> aliases += id to names.joinToString().ifEmpty { null } },
            onProgramme = { programmes += it },
        )
        return Parsed(aliases, programmes, stats)
    }

    @Test
    fun `shared times preserve offsets and survive replacement during a large import`() = runBlocking<Unit> {
        val starts = buildList {
            add("20270101100000 +1100")
            add("20270101100000 -0400")
            add("20270101100000 +1100")
            add("20270101100000" + " ".repeat(40) + "+1100")
            repeat(720) { minute ->
                val hhmm = (minute / 60 * 100 + minute % 60).toString().padStart(4, '0')
                add("20270101${hhmm}00 Z")
            }
            add("20270101100000 +1100")
        }
        val result = parse(buildString {
            append("<tv>")
            for (start in starts) {
                append("""<programme channel="a" start="$start"><title>News</title></programme>""")
            }
            append("""<programme channel="a" start="invalid"/><programme channel="a" start="invalid"/>""")
            append("</tv>")
        })

        assertThat(result.stats.skippedProgrammes).isEqualTo(2)
        assertThat(result.programmes.map { it.startUtcMillis })
            .containsExactlyElementsIn(starts.map { XmltvParser.parseXmltvTime(it) }).inOrder()
    }

    @Test
    fun `reads display names from a plain guide`() = runBlocking<Unit> {
        val result = parse(
            """
            <tv>
              <channel id="bbc1.uk"><display-name>BBC One</display-name></channel>
              <channel id="itv1.uk"><display-name>ITV1</display-name></channel>
            </tv>
            """.trimIndent(),
        )

        assertThat(result.aliases).containsExactly(
            "bbc1.uk" to "BBC One",
            "itv1.uk" to "ITV1",
        )
    }

    /**
     * The shape epgshare01 and most real rippers actually ship: an `<icon>` sibling, several
     * `<display-name>` variants, and attributes on the lot.
     */
    @Test
    fun `reads channels that carry icons and multiple display names`() = runBlocking<Unit> {
        val result = parse(
            """
            <tv>
              <channel id="BBCOne.uk">
                <display-name lang="en">BBC One</display-name>
                <display-name lang="en">101</display-name>
                <icon src="https://example.invalid/bbc1.png"/>
              </channel>
              <channel id="ITV1.uk">
                <display-name lang="en">ITV1</display-name>
                <icon src="https://example.invalid/itv1.png"/>
              </channel>
            </tv>
            """.trimIndent(),
        )

        assertThat(result.aliases).containsExactly(
            "BBCOne.uk" to "BBC One",
            "ITV1.uk" to "ITV1",
        )
        assertThat(result.stats.channelCount).isEqualTo(2)
    }

    /** Channels and programmes in one document — the normal case end to end. */
    @Test
    fun `reads channels followed by programmes`() = runBlocking<Unit> {
        val result = parse(
            """
            <tv>
              <channel id="bbc1.uk">
                <display-name>BBC One</display-name>
                <icon src="https://example.invalid/bbc1.png"/>
              </channel>
              <programme channel="bbc1.uk" start="20260727183000 +0100" stop="20260727190000 +0100">
                <title>The Six O'Clock News</title>
                <desc>The latest news.</desc>
                <category>News</category>
              </programme>
            </tv>
            """.trimIndent(),
        )

        assertThat(result.aliases).containsExactly("bbc1.uk" to "BBC One")
        assertThat(result.programmes).hasSize(1)
        assertThat(result.programmes.single().title).isEqualTo("The Six O'Clock News")
        assertThat(result.programmes.single().description).isEqualTo("The latest news.")
    }

    /** A self-closing channel with no display-name still has to produce an alias. */
    @Test
    fun `falls back to the id when there is no display name`() = runBlocking<Unit> {
        val result = parse(
            """
            <tv>
              <channel id="bare.uk"/>
              <channel id="empty.uk"><display-name></display-name></channel>
            </tv>
            """.trimIndent(),
        )

        assertThat(result.aliases).containsExactly("bare.uk" to null, "empty.uk" to null)
    }

    @Test
    fun `a channel's number is passed on just before its name`() = runBlocking<Unit> {
        val order = mutableListOf<String>()
        XmltvParser.parse(
            input = """
                <tv>
                  <channel id="US28055"><display-name>WNYW-HD</display-name><display-name>5.1</display-name><icon src="x"/></channel>
                  <channel id="GB1"><display-name>BBC One</display-name><lcn>101</lcn></channel>
                  <channel id="GB2"><display-name>E4</display-name><display-name>4seven</display-name></channel>
                  <channel id="GB3"><display-name>7</display-name></channel>
                </tv>
            """.trimIndent().byteInputStream(),
            feedId = 1L,
            onChannelNumbers = { id, numbers -> order += "$id $numbers" },
            onChannelAlias = { id, names -> order += "$id ${names.joinToString()}" },
            onProgramme = { },
        )
        assertThat(order).containsExactly(
            "US28055 [5.1]", "US28055 WNYW-HD", "GB1 [101]", "GB1 BBC One", "GB2 E4, 4seven", "GB3 [7]", "GB3 7",
        ).inOrder()
    }

    /** What tv_grab_na_dd and zap2xml write, and Tvheadend's readers of such files compare with all of (issue #156). */
    @Test
    fun `a name with the number in front isn't the channel's name if there is another`() = runBlocking<Unit> {
        fun channel(id: String, vararg names: String) =
            names.joinToString("", "<channel id=\"$id\">", "</channel>") { "<display-name>$it</display-name>" }
        val result = parse(
            "<tv>" +
                channel("a", "7 WHBR", "7 WHBR NY12345:-", "7", "12 WHBR fcc", "WHBR", "WHBR", "Harbour Affiliate") +
                channel("b", "7.1 WHBRDT", "7.1", "WHBRDT", "WHBR-DT (Harbour)") +
                channel("c", "101", "Harbour One") +
                // Here the number is part of the name.
                channel("d", "24 Horas", "24") +
                channel("e", "4 Music", "4") +
                channel("f", "Quay\n                News") +
                channel("g", *(1..20).map { "Name $it" }.toTypedArray()) +
                "</tv>",
        )
        assertThat(result.aliases).containsExactly(
            "a" to "WHBR, Harbour Affiliate", "b" to "WHBRDT, WHBR-DT (Harbour)", "c" to "Harbour One",
            "d" to "24 Horas", "e" to "4 Music", "f" to "Quay News", "g" to (1..8).joinToString { "Name $it" },
        ).inOrder()
    }
}
