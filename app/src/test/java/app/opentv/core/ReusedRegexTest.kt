/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.random.Random
import org.junit.Test

/** It has to find what a [Regex] finds. Which Matcher it is done with is nobody else's business. */
class ReusedRegexTest {

    private val patterns = listOf(
        """([\w-]+)="([^"]*)"""",
        """^\s*(?:[\[(]((?!XXX\b)[A-Z]{2,3})[\])]\s*[|:\-–—]?|((?!XXX\b)[A-Z]{2,3})\s*[|:\-–—])\s*""",
        """(?<![\p{L}\p{Nd}])(?:hd|sd|18\s?\+)(?![\p{L}\p{Nd}])""",
        """\s*[\[(]\s*([A-Za-z]{2})\s*[\])]\s*$""",
        """([a-z])([A-Z])""",
        """\b(19|20)\d{2}\b""",
        """x*""",
    )

    private val pieces = listOf(
        "UK", "US", "XXX", "One", "bbc", "Two", "é", "Ж", "中", "ᴴᴰ", "HD", "sd", "18+", "1999", "2024", "a", "x", "xx", " ", " ", " ", "  ",
        "\t", "|", "-", "–", ":", "(", ")", "[", "]", "\"", "=\"", "=", ".", "\n", "🎬",
    )

    private fun name(random: Random) = List(random.nextInt(14)) { pieces[random.nextInt(pieces.size)] }.joinToString("")

    @Test
    fun `it finds what a Regex finds, however often it is asked`() {
        val random = Random(236)
        var found = 0
        for (pattern in patterns) for (options in listOf(emptySet(), setOf(RegexOption.IGNORE_CASE))) {
            val regex = Regex(pattern, options)
            val reused = ReusedRegex(pattern, *options.toTypedArray())
            repeat(3_000) {
                val text = name(random)
                val all = reused.findAll(text)
                assertWithMessage("$pattern in '$text'").that(all.map { it.range to it.groupValues })
                    .isEqualTo(regex.findAll(text).map { it.range to it.groupValues }.toList())
                assertThat(reused.find(text)?.value).isEqualTo(regex.find(text)?.value)
                assertThat(reused.containsMatchIn(text)).isEqualTo(regex.containsMatchIn(text))
                assertThat(reused.matches(text)).isEqualTo(regex.matches(text))
                assertThat(reused.matchEntire(text)?.groupValues).isEqualTo(regex.matchEntire(text)?.groupValues)
                assertThat(reused.replace(text, "<$0>")).isEqualTo(regex.replace(text, "<$0>"))
                found += all.size
            }
        }
        assertThat(found).isGreaterThan(20_000)
    }

    @Test
    fun `threads that ask at the same time don't get each other's answers`() {
        val word = ReusedRegex("""(\d+)-(\w+)""")
        val wrong = Collections.synchronizedList(ArrayList<String>())
        List(8) { n ->
            thread {
                repeat(20_000) { i ->
                    val match = word.find("... $n$i-name$n ...")
                    if (match?.groupValues != listOf("$n$i-name$n", "$n$i", "name$n")) wrong += "$n $i ${match?.groupValues}"
                }
            }
        }.forEach { it.join() }
        assertThat(wrong).isEmpty()
    }
}
