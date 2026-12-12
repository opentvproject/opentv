/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.VodFailure
import app.opentv.data.repo.VodSyncReport
import app.opentv.data.repo.describeVodFailure
import app.opentv.data.repo.fetchVodList
import app.opentv.ui.visibleVodFailure
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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
    fun `per-category requests run at most two at a time`() = runBlocking<Unit> {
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
        assertThat(peak.get()).isAtMost(2)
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

    @Test
    fun `a refused full list is not retried category by category`() = runBlocking<Unit> {
        var perCategoryCalls = 0
        val result = fetchVodList(
            categoryIds = listOf("a", "b"),
            full = { throw XtreamApi.XtreamException("refused (HTTP 403)", refused = true) },
            perCategory = { perCategoryCalls++; listOf(Title(it, it)) },
            idOf = { it.id },
        )
        assertThat(perCategoryCalls).isEqualTo(0)
        assertThat(result.failure?.kind).isEqualTo(VodFailure.Kind.REFUSED)
    }

    @Test
    fun `the fallback stops after three failures of the same kind in a row`() = runBlocking<Unit> {
        val asked = AtomicInteger()
        val result = fetchVodList(
            categoryIds = (1..20).map { "$it" },
            full = { emptyList<Title>() },
            perCategory = { asked.incrementAndGet(); throw SocketTimeoutException() },
            idOf = { it.id },
            concurrency = 1,
        )
        assertThat(asked.get()).isEqualTo(3)
        assertThat(result.failure?.kind).isEqualTo(VodFailure.Kind.TIMEOUT)
    }

    @Test
    fun `the fallback keeps to its time budget and keeps what it got`() = runTest {
        val result = fetchVodList(
            categoryIds = (1..10).map { "$it" },
            full = { emptyList<Title>() },
            // Each category takes 50 s; two at a time, 2 minutes allows four.
            perCategory = { delay(50_000); listOf(Title(it, it)) },
            idOf = { it.id },
        )
        assertThat(result.items).hasSize(4)
        // Six of ten never loaded: more than half, so the load is short and says so.
        assertThat(result.failure?.kind).isEqualTo(VodFailure.Kind.TIMEOUT)
        assertThat(result.failure?.partial).isTrue()
    }

    @Test
    fun `more than half the categories failing is a partial failure that keeps its items`() = runBlocking<Unit> {
        val result = fetchVodList(
            categoryIds = listOf("ok", "bad1", "bad2"),
            full = { emptyList<Title>() },
            perCategory = {
                if (it == "ok") listOf(Title("1", it)) else throw XtreamApi.XtreamException("HTTP 500")
            },
            idOf = { it.id },
        )
        assertThat(result.items.map { it.id }).containsExactly("1")
        assertThat(result.failure?.partial).isTrue()
        assertThat(VodSyncReport(result.failure, null).canStampFresh).isFalse()
    }

    @Test
    fun `only a passing or permanent outcome stamps the catalogue fresh`() {
        assertThat(VodSyncReport(null, null).canStampFresh).isTrue()
        assertThat(VodSyncReport(VodFailure(VodFailure.Kind.SERVER, "HTTP 500"), null).canStampFresh).isTrue()
        assertThat(VodSyncReport(VodFailure(VodFailure.Kind.REFUSED), null).canStampFresh).isTrue()
        assertThat(VodSyncReport(null, VodFailure(VodFailure.Kind.TIMEOUT)).canStampFresh).isFalse()
        assertThat(VodSyncReport(VodFailure(VodFailure.Kind.NETWORK), null).canStampFresh).isFalse()
    }

    @Test
    fun `the screen shows only the failure of the source in view`() {
        val failed = VodFailure(VodFailure.Kind.TIMEOUT)
        val failures = mapOf(2L to failed)
        // Source 1 loaded fine (perhaps to nothing): its own normal state.
        assertThat(visibleVodFailure(failures, selectedSource = 1L, sourceListFailure = null)).isNull()
        assertThat(visibleVodFailure(failures, selectedSource = 2L, sourceListFailure = null)).isEqualTo(failed)
        // Every source in view: one of them failed, so say so.
        assertThat(visibleVodFailure(failures, selectedSource = null, sourceListFailure = null)).isEqualTo(failed)
        assertThat(visibleVodFailure(emptyMap(), selectedSource = null, sourceListFailure = null)).isNull()
        // Not even the list of sources could be read: that is a failure whatever is selected.
        val listFailure = VodFailure(VodFailure.Kind.SERVER, "database")
        assertThat(visibleVodFailure(emptyMap(), selectedSource = 1L, sourceListFailure = listFailure))
            .isEqualTo(listFailure)
    }

    @Test
    fun `refusals are sorted apart from other server errors`() {
        assertThat(describeVodFailure(XtreamApi.XtreamException("x", refused = true)).kind)
            .isEqualTo(VodFailure.Kind.REFUSED)
    }
}
