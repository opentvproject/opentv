/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.VodFailure
import app.opentv.data.repo.describeVodFailure
import app.opentv.data.repo.fetchVodList
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * The full-list-then-per-category fallback behind the Movies and Shows screens (#36, #9), and
 * the line it draws between "the provider has none" and "the provider would not say".
 */
class VodListFetchTest {

    private data class Title(val id: String, val category: String)

    @Test
    fun `a full list that works is used as is, with no per-category requests`() = runBlocking<Unit> {
        var perCategoryCalls = 0
        val result = fetchVodList(
            categoryIds = listOf("a", "b"),
            full = { listOf(Title("1", "a")) },
            perCategory = { perCategoryCalls++; emptyList() },
            idOf = { it.id },
        )
        assertThat(result.items.map { it.id }).containsExactly("1")
        assertThat(result.failure).isNull()
        assertThat(perCategoryCalls).isEqualTo(0)
    }

    @Test
    fun `a failed full list falls back to categories, merged and de-duplicated`() = runBlocking<Unit> {
        val byCategory = mapOf(
            "a" to listOf(Title("1", "a"), Title("2", "a")),
            // Title 2 is filed under both categories; it must come back once.
            "b" to listOf(Title("2", "b"), Title("3", "b")),
            "c" to emptyList(),
        )
        val result = fetchVodList(
            categoryIds = listOf("a", "b", "c"),
            full = { throw SocketTimeoutException("timeout") },
            perCategory = { byCategory.getValue(it) },
            idOf = { it.id },
        )
        assertThat(result.items.map { it.id }).containsExactly("1", "2", "3")
        assertThat(result.failure).isNull()
    }

    @Test
    fun `an empty full list also falls back to categories`() = runBlocking<Unit> {
        val result = fetchVodList(
            categoryIds = listOf("a"),
            full = { emptyList() },
            perCategory = { listOf(Title("9", it)) },
            idOf = { it.id },
        )
        assertThat(result.items.map { it.id }).containsExactly("9")
    }

    @Test
    fun `one failing category does not lose the others`() = runBlocking<Unit> {
        val result = fetchVodList(
            categoryIds = listOf("a", "bad", "c"),
            full = { throw OutOfMemoryError() },
            perCategory = { if (it == "bad") throw IOException("reset") else listOf(Title(it, it)) },
            idOf = { it.id },
        )
        assertThat(result.items.map { it.id }).containsExactly("a", "c")
        assertThat(result.failure).isNull()
    }

    @Test
    fun `per-category requests run at most four at a time`() = runBlocking<Unit> {
        val inFlight = AtomicInteger()
        val peak = AtomicInteger()
        fetchVodList(
            categoryIds = (1..12).map { "$it" },
            full = { emptyList<Title>() },
            perCategory = {
                peak.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
                delay(10)
                inFlight.decrementAndGet()
                listOf(Title(it, it))
            },
            idOf = { it.id },
        )
        assertThat(peak.get()).isAtMost(4)
    }

    @Test
    fun `an empty list with no error anywhere is a genuine empty, not a failure`() = runBlocking<Unit> {
        val noCategories = fetchVodList(
            categoryIds = emptyList(),
            full = { emptyList<Title>() },
            perCategory = { error("not asked") },
            idOf = { it.id },
        )
        assertThat(noCategories.items).isEmpty()
        assertThat(noCategories.failure).isNull()

        val emptyCategories = fetchVodList(
            categoryIds = listOf("a", "b"),
            full = { emptyList<Title>() },
            perCategory = { emptyList() },
            idOf = { it.id },
        )
        assertThat(emptyCategories.items).isEmpty()
        assertThat(emptyCategories.failure).isNull()
    }

    @Test
    fun `a failure with nothing to fall back on is reported with its reason`() = runBlocking<Unit> {
        val result = fetchVodList(
            categoryIds = emptyList(),
            full = { throw XtreamApi.XtreamException("The provider's server is having problems (HTTP 503).") },
            perCategory = { emptyList<Title>() },
            idOf = { it.id },
        )
        assertThat(result.items).isEmpty()
        assertThat(result.failure?.kind).isEqualTo(VodFailure.Kind.SERVER)
        assertThat(result.failure?.detail).contains("HTTP 503")
    }

    @Test
    fun `when every category fails too, the full list's reason wins`() = runBlocking<Unit> {
        val result = fetchVodList(
            categoryIds = listOf("a", "b"),
            full = { throw SocketTimeoutException("timeout") },
            perCategory = { throw IOException("refused") },
            idOf = { it: Title -> it.id },
        )
        assertThat(result.failure?.kind).isEqualTo(VodFailure.Kind.TIMEOUT)
    }

    @Test
    fun `an empty full list whose categories all fail is a failure, not an empty catalogue`() = runBlocking<Unit> {
        val result = fetchVodList(
            categoryIds = listOf("a"),
            full = { emptyList<Title>() },
            perCategory = { throw IOException("refused") },
            idOf = { it.id },
        )
        assertThat(result.failure?.kind).isEqualTo(VodFailure.Kind.NETWORK)
    }

    @Test
    fun `failures are sorted into plain reasons`() {
        assertThat(describeVodFailure(SocketTimeoutException()).kind).isEqualTo(VodFailure.Kind.TIMEOUT)
        assertThat(describeVodFailure(IOException()).kind).isEqualTo(VodFailure.Kind.NETWORK)
        assertThat(describeVodFailure(OutOfMemoryError()).kind).isEqualTo(VodFailure.Kind.TOO_LARGE)
        assertThat(describeVodFailure(XtreamApi.XtreamException("x")).kind).isEqualTo(VodFailure.Kind.SERVER)
    }
}
