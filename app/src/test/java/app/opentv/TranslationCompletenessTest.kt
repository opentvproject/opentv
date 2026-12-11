/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Every language carries every string, with the same placeholders.
 *
 * A missing string doesn't break anything you can see in English: Android quietly falls back to
 * the English text, so a French screen turns half English and nobody notices until a user does.
 * A new string therefore has to land in every values-xx/strings.xml in the same change.
 */
class TranslationCompletenessTest {

    private val res = File("src/main/res")
    private val placeholder = Regex("""%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[sdfxXc%]""")

    @Test
    fun `every language has every translatable string`() {
        val base = entries(File(res, "values/strings.xml")).keys
        val gaps = languages().mapNotNull { dir ->
            val missing = base - entries(File(dir, "strings.xml")).keys
            if (missing.isEmpty()) null else "${dir.name}: ${missing.sorted().take(5)} (${missing.size})"
        }
        assertWithMessage("strings missing from a language").that(gaps).isEmpty()
    }

    @Test
    fun `no language has a string English doesn't`() {
        val base = entries(File(res, "values/strings.xml")).keys
        val extra = languages().flatMap { dir ->
            (entries(File(dir, "strings.xml")).keys - base).map { "${dir.name}: $it" }
        }
        assertWithMessage("strings that no longer exist in English").that(extra).isEmpty()
    }

    @Test
    fun `translations keep the English placeholders`() {
        val base = entries(File(res, "values/strings.xml"))
        val wrong = languages().flatMap { dir ->
            entries(File(dir, "strings.xml")).mapNotNull { (name, texts) ->
                val english = base[name]?.last() ?: return@mapNotNull null
                val want = placeholder.findAll(english).map { it.value }.sorted().toList()
                val bad = texts.any { placeholder.findAll(it).map { m -> m.value }.sorted().toList() != want }
                if (bad) "${dir.name}: $name" else null
            }
        }
        assertWithMessage("placeholders changed in translation").that(wrong).isEmpty()
    }

    @Test
    fun `the scan finds the languages it is meant to check`() {
        assertWithMessage("languages found").that(languages().size).isGreaterThan(20)
    }

    private fun languages(): List<File> =
        res.listFiles { f -> f.isDirectory && f.name.startsWith("values-") && File(f, "strings.xml").isFile }
            .orEmpty().sortedBy { it.name }

    /**
     * name -> texts whose placeholders must match English: the string itself, or for plurals every
     * quantity except zero/one/two (those may spell the number out), "other" last.
     */
    private fun entries(file: File): Map<String, List<String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val out = LinkedHashMap<String, List<String>>()
        val nodes = doc.documentElement.childNodes
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            if (el.getAttribute("translatable") == "false") continue
            when (el.tagName) {
                "string" -> out[el.getAttribute("name")] = listOf(el.textContent)
                "plurals" -> {
                    val items = el.getElementsByTagName("item")
                    val byQuantity = (0 until items.length).map { items.item(it) as Element }
                        .associate { it.getAttribute("quantity") to it.textContent }
                    val counted = byQuantity.filterKeys { it !in setOf("zero", "one", "two", "other") }
                    out[el.getAttribute("name")] = counted.values.toList() + listOfNotNull(byQuantity["other"])
                }
            }
        }
        return out
    }
}
