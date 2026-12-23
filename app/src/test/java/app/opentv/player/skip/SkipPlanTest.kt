/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.skip

import app.opentv.data.model.SkipKind.CREDITS
import app.opentv.data.model.SkipKind.INTRO
import app.opentv.data.model.SkipKind.RECAP
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SkipPlanTest {

    private val minute = 60_000L
    private val episode = 45 * minute
    private val intro = SkipSegment(INTRO, 90_000, 150_000)
    private val recap = SkipSegment(RECAP, 0, 90_000)

    @Test
    fun `the button is there for the intro and gone just before its end`() {
        val plan = SkipPlan(listOf(intro), episode)

        assertThat(plan.offerAt(89_999)).isNull()
        assertThat(plan.offerAt(90_000)).isEqualTo(intro)
        assertThat(plan.offerAt(147_000)).isEqualTo(intro)
        assertThat(plan.offerAt(148_500)).isNull()
        assertThat(plan.offerAt(20 * minute)).isNull()
    }

    @Test
    fun `skipping a recap lands on the intro, which is then offered`() {
        val plan = SkipPlan(listOf(intro, recap), episode)

        assertThat(plan.offerAt(10_000)).isEqualTo(recap)
        assertThat(plan.offerAt(recap.endMillis)).isEqualTo(intro)
    }

    @Test
    fun `times marked on another episode are offered early but never skipped early`() {
        val marked = intro.copy(approximate = true)
        val plan = SkipPlan(listOf(marked), episode)

        assertThat(plan.offerAt(74_000)).isNull()
        assertThat(plan.offerAt(76_000)).isEqualTo(marked)
        assertThat(plan.startingAt(76_000)).isNull()
        assertThat(plan.startingAt(90_400)).isEqualTo(marked)
    }

    @Test
    fun `going back into the middle of an intro does not skip it again`() {
        val plan = SkipPlan(listOf(intro), episode)

        assertThat(plan.startingAt(90_500)).isEqualTo(intro)
        assertThat(plan.startingAt(110_000)).isNull()
    }

    @Test
    fun `end credits have no button but say when to offer the next episode`() {
        val plan = SkipPlan(listOf(SkipSegment(CREDITS, 43 * minute, episode)), episode)

        assertThat(plan.offerAt(44 * minute)).isNull()
        assertThat(plan.creditsStartMillis).isEqualTo(43 * minute)
    }

    @Test
    fun `whoever stops during the end credits has seen it all`() {
        val plan = SkipPlan(listOf(intro, SkipSegment(CREDITS, 40 * minute, episode)), episode)
        assertThat(plan.reached(39 * minute)).isEqualTo(39 * minute)
        assertThat(plan.reached(40 * minute)).isEqualTo(episode)
        // Files are often a little longer than they say.
        assertThat(plan.reached(episode + 500)).isEqualTo(episode + 500)

        assertThat(SkipPlan(listOf(intro), episode).reached(44 * minute)).isEqualTo(44 * minute)
        assertThat(SkipPlan.EMPTY.reached(44 * minute)).isEqualTo(44 * minute)
    }

    @Test
    fun `credits marked by hand are measured from the end of each episode`() {
        val marked = SkipSegment(CREDITS, -90_000, 0, approximate = true)

        assertThat(SkipPlan(listOf(marked), episode).creditsStartMillis).isEqualTo(episode - 90_000)
        assertThat(SkipPlan(listOf(marked), 30 * minute).creditsStartMillis).isEqualTo(30 * minute - 90_000)
        assertThat(SkipPlan(listOf(marked), 0).creditsStartMillis).isNull()
    }

    @Test
    fun `credits that make no sense are not used`() {
        // A minute in, and the last few seconds.
        assertThat(SkipPlan(listOf(SkipSegment(CREDITS, minute, episode)), episode).creditsStartMillis).isNull()
        assertThat(SkipPlan(listOf(SkipSegment(CREDITS, episode - 4_000, episode)), episode).creditsStartMillis).isNull()
    }

    @Test
    fun `each kind comes whole from the first source that has it`() {
        val mine = SkipSegment(INTRO, 100_000, 160_000, approximate = true)
        val fromFile = listOf(intro, SkipSegment(CREDITS, 43 * minute, episode))
        val online = listOf(SkipSegment(INTRO, 1, 60_000), recap)

        val plan = SkipPlan.of(episode, listOf(mine), fromFile, online)

        assertThat(plan.segments).containsExactly(mine, fromFile[1], recap)
    }

    @Test
    fun `broken times are dropped`() {
        val plan = SkipPlan(
            listOf(
                SkipSegment(INTRO, 100_000, 100_000),
                SkipSegment(INTRO, 100_000, 50_000),
                SkipSegment(INTRO, 100_000, 102_000),
                SkipSegment(INTRO, episode + 1, episode + minute),
                SkipSegment(INTRO, 0, 0),
            ),
            episode,
        )
        assertThat(plan.segments).isEmpty()
    }

    @Test
    fun `chapter names people really use are recognised`() {
        fun kinds(vararg names: String) = names.map { SkipChapters.kindOf(it) }.toSet()

        assertThat(kinds("Intro", "INTRO", " Opening ", "OP", "Main Titles", "Chapter 2: Opening Credits", "03. Intro", "[Intro]", "Vorspann", "Générique de début", "オープニング", "Sigla iniziale"))
            .containsExactly(INTRO)
        assertThat(kinds("Recap", "Previously", "Previously on Lost", "Was bisher geschah …", "Rückblick")).containsExactly(RECAP)
        assertThat(kinds("Credits", "End Credits", "ED", "Outro", "Abspann", "Générique de fin", "Titoli di coda", "エンディング")).containsExactly(CREDITS)
    }

    @Test
    fun `scene names are left alone`() {
        listOf("Chapter 1", "The Opening Move", "Ending It All", "Introducing Bond", "Edinburgh", "Operation", "Credit Card", "", "12", "Part A")
            .forEach { assertThat(SkipChapters.kindOf(it)).isNull() }
    }

    @Test
    fun `chapters become times, using the next one for an end that is missing`() {
        val chapters = listOf(
            NamedChapter("Recap", 0, null),
            NamedChapter("Scene", 60_000, null),
            NamedChapter("Intro", 120_000, 180_000),
            NamedChapter("Act 1", 180_000, null),
            NamedChapter("Credits", 43 * minute, null),
        )

        assertThat(SkipChapters.segments(chapters, episode)).containsExactly(
            SkipSegment(RECAP, 0, 60_000),
            SkipSegment(INTRO, 120_000, 180_000),
            SkipSegment(CREDITS, 43 * minute, episode),
        ).inOrder()
    }

    @Test
    fun `a first scene called Opening is not an intro`() {
        val disc = listOf(NamedChapter("Opening", 0, 8 * minute), NamedChapter("The Chase", 8 * minute, null))
        assertThat(SkipChapters.segments(disc, episode)).isEmpty()
    }

    @Test
    fun `one word for the titles at both ends is sorted out by where it is`() {
        val chapters = listOf(
            NamedChapter("Générique", 30_000, 90_000),
            NamedChapter("Acte 1", 90_000, 43 * minute),
            NamedChapter("Générique", 43 * minute, episode),
        )
        assertThat(SkipChapters.segments(chapters, episode).map { it.kind }).containsExactly(INTRO, CREDITS).inOrder()
    }
}
