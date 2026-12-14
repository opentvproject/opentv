/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.core.AppSettings
import app.opentv.data.model.Category
import app.opentv.data.repo.PrefixRow
import app.opentv.data.model.StreamKind
import app.opentv.data.repo.PrefixFilter
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PrefixFilterTest {

    private var nextId = 1L

    private fun channel(
        name: String,
        category: String?,
        source: Long = 1,
        hidden: Boolean = false,
        display: String = name.substringAfter('|').trim(),
    ) = PrefixRow(
        id = nextId++,
        sourceId = source,
        categoryId = category,
        name = name,
        displayName = display,
        hidden = hidden,
    )

    private fun category(id: String, source: Long = 1) =
        Category(id = id, sourceId = source, name = id, kind = StreamKind.LIVE)

    private fun key(category: String, source: Long = 1) = AppSettings.categoryKey(source, category)

    // ---- summarise ----

    @Test
    fun `groups by merged code with the provider's spellings and a count`() {
        val groups = PrefixFilter.summarise(
            listOf(
                channel("US| ESPN", "a"),
                channel("USA| BET", "a"),
                channel("UK| ITV", "b"),
            ),
            emptySet(),
        )

        assertThat(groups.map { it.code }).containsExactly("US", "UK").inOrder()
        val us = groups.first()
        assertThat(us.count).isEqualTo(2)
        assertThat(us.spellings).containsExactly("US", "USA").inOrder()
    }

    @Test
    fun `spellings keep the tier so the picker shows what a tick also takes`() {
        val groups = PrefixFilter.summarise(
            listOf(
                channel("UK| ITV", "a"),
                channel("UK-SPORTS| SKY 1", "a"),
                channel("uk-sports| SKY 2", "a"),
            ),
            emptySet(),
        )

        val uk = groups.single()
        assertThat(uk.code).isEqualTo("UK")
        assertThat(uk.count).isEqualTo(3)
        assertThat(uk.spellings).containsExactly("UK", "UK-SPORTS").inOrder()
    }

    @Test
    fun `orders by count then code and shows at most three distinct samples`() {
        val channels = listOf("A", "B", "C", "D", "A").map { channel("US| $it", "a") } +
            channel("PL| X", "a")

        val groups = PrefixFilter.summarise(channels, emptySet())

        assertThat(groups.map { it.code }).containsExactly("US", "PL").inOrder()
        assertThat(groups.first().count).isEqualTo(5)
        assertThat(groups.first().samples).containsExactly("A", "B", "C").inOrder()
    }

    @Test
    fun `samples drop the tag even when displayName kept it`() {
        val groups = PrefixFilter.summarise(
            listOf(channel("PRIME| ADULT SWIM", "a", display = "PRIME ADULT SWIM")),
            emptySet(),
        )

        assertThat(groups.single().samples).containsExactly("ADULT SWIM")
    }

    @Test
    fun `summary ignores hidden channels and channels in switched-off categories`() {
        val groups = PrefixFilter.summarise(
            listOf(
                channel("US| SEEN", "a"),
                channel("US| HIDDEN", "a", hidden = true),
                channel("US| IN OFF CATEGORY", "off"),
            ),
            setOf(key("off")),
        )

        assertThat(groups.single().count).isEqualTo(1)
        assertThat(groups.single().samples).containsExactly("SEEN")
    }

    @Test
    fun `summary leaves out channels with no prefix`() {
        val groups = PrefixFilter.summarise(
            listOf(channel("NFL ABC BEARS", "a"), channel("US| ESPN", "a")),
            emptySet(),
        )

        assertThat(groups.map { it.code }).containsExactly("US")
    }

    // ---- plan ----

    @Test
    fun `plan hides every visible channel under the selected codes`() {
        val us = channel("US| ESPN", "a")
        val usa = channel("USA| BET", "a")
        val uk = channel("UK| ITV", "a")

        val plan = PrefixFilter.plan(listOf(us, usa, uk), listOf(category("a")), emptySet(), setOf("US"))

        assertThat(plan.channels).containsExactly(us, usa).inOrder()
        assertThat(plan.countByCode).containsExactly("US", 2)
    }

    @Test
    fun `plan skips channels already hidden and channels in switched-off categories`() {
        val visible = channel("US| ONE", "a")
        val hidden = channel("US| TWO", "a", hidden = true)
        val inOff = channel("US| THREE", "off")

        val plan = PrefixFilter.plan(
            listOf(visible, hidden, inOff),
            listOf(category("a"), category("off")),
            setOf(key("off")),
            setOf("US"),
        )

        assertThat(plan.channels).containsExactly(visible)
    }

    @Test
    fun `a category still holding a visible channel stays on`() {
        val plan = PrefixFilter.plan(
            listOf(channel("US| ESPN", "mixed"), channel("UK| ITV", "mixed")),
            listOf(category("mixed")),
            emptySet(),
            setOf("US"),
        )

        assertThat(plan.channels).hasSize(1)
        assertThat(plan.categories).isEmpty()
    }

    @Test
    fun `a category the plan empties is switched off`() {
        val plan = PrefixFilter.plan(
            listOf(channel("US| A", "usa"), channel("US| B", "usa"), channel("UK| C", "uk")),
            listOf(category("usa"), category("uk")),
            emptySet(),
            setOf("US"),
        )

        assertThat(plan.categories.map { it.id }).containsExactly("usa")
        assertThat(plan.categoryKeys).containsExactly(key("usa"))
    }

    @Test
    fun `a category that was already hidden-out is not touched by the plan`() {
        // Every channel in "quiet" was hidden by the user before. The plan hides nothing in it, so
        // it is not this feature's business to switch it off.
        val plan = PrefixFilter.plan(
            listOf(
                channel("US| ESPN", "usa"),
                channel("UK| ITV", "quiet", hidden = true),
            ),
            listOf(category("usa"), category("quiet")),
            emptySet(),
            setOf("US"),
        )

        assertThat(plan.categories.map { it.id }).containsExactly("usa")
    }

    @Test
    fun `a category already off or already empty is never reported`() {
        val plan = PrefixFilter.plan(
            listOf(channel("US| ESPN", "usa")),
            listOf(category("usa"), category("empty"), category("off")),
            setOf(key("off")),
            setOf("US"),
        )

        assertThat(plan.categories.map { it.id }).containsExactly("usa")
    }

    @Test
    fun `category ids are only unique within a source`() {
        // Same category id "a" on two sources. Emptying it on source 1 must not switch off source 2's.
        val plan = PrefixFilter.plan(
            listOf(
                channel("US| ESPN", "a", source = 1),
                channel("UK| ITV", "a", source = 2),
            ),
            listOf(category("a", source = 1), category("a", source = 2)),
            emptySet(),
            setOf("US"),
        )

        assertThat(plan.categories.map { it.sourceId }).containsExactly(1L)
    }

    @Test
    fun `channels with no category still hide and switch nothing off`() {
        val plan = PrefixFilter.plan(
            listOf(channel("US| ESPN", null)),
            listOf(category("a")),
            emptySet(),
            setOf("US"),
        )

        assertThat(plan.channels).hasSize(1)
        assertThat(plan.categories).isEmpty()
    }

    @Test
    fun `channels without a prefix are never hidden`() {
        val plan = PrefixFilter.plan(
            listOf(channel("NFL ABC BEARS", "a"), channel("US| ESPN", "a")),
            listOf(category("a")),
            emptySet(),
            setOf("US", "NFL"),
        )

        assertThat(plan.channels.map { it.name }).containsExactly("US| ESPN")
    }

    @Test
    fun `an empty selection or an unknown code plans nothing`() {
        val channels = listOf(channel("US| ESPN", "a"))
        val categories = listOf(category("a"))

        assertThat(PrefixFilter.plan(channels, categories, emptySet(), emptySet()).isEmpty).isTrue()
        assertThat(PrefixFilter.plan(channels, categories, emptySet(), setOf("ZZ")).isEmpty).isTrue()
    }

    @Test
    fun `selecting a code does not select a lookalike`() {
        val ar = channel("AR| DUBAI TV", "a")
        val arg = channel("ARG| TN", "a")

        val plan = PrefixFilter.plan(listOf(ar, arg), listOf(category("a")), emptySet(), setOf("ARG"))

        assertThat(plan.channels).containsExactly(arg)
    }

    @Test
    fun `one index answers many selections the same as planning each from scratch`() {
        val rows = listOf(
            channel("US| ESPN", "a"),
            channel("UK| ITV", "a"),
            channel("UK| BBC", "b"),
            channel("NEWS 24", "b"),
        )
        val cats = listOf(category("a"), category("b"))
        val index = PrefixFilter.index(rows, emptySet())

        for (pick in listOf(setOf("US"), setOf("UK"), setOf("US", "UK"))) {
            val fresh = PrefixFilter.plan(rows, cats, emptySet(), pick)
            val reused = index.plan(cats, pick)
            assertThat(reused.channels).isEqualTo(fresh.channels)
            assertThat(reused.categories).isEqualTo(fresh.categories)
        }
        // "b" still holds the untagged NEWS 24, so it must survive even when every UK channel goes.
        assertThat(index.plan(cats, setOf("UK")).categories).isEmpty()
        assertThat(index.plan(cats, setOf("US")).categories.map { it.id }).isEmpty()
        assertThat(index.plan(cats, setOf("US", "UK")).categories.map { it.id }).containsExactly("a")
    }
}
