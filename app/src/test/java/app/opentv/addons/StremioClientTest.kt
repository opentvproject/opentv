/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.addons

import app.opentv.data.model.AddonCatalog
import app.opentv.data.model.AddonKind
import app.opentv.data.model.Addon
import app.opentv.data.remote.AddonException
import app.opentv.data.remote.AddonProblem
import app.opentv.data.remote.StremioAddress
import app.opentv.data.remote.StremioClient
import app.opentv.player.StreamSpec
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test

class StremioClientTest {
    private val client = StremioClient(OkHttpClient())
    private var addon: FakeAddon? = null

    private fun addon(manifest: String = """{"id":"a","name":"A"}""", below: String = "") = FakeAddon(manifest, below).also { addon = it }

    @After
    fun close() {
        addon?.close()
    }

    private fun problem(ask: suspend () -> Unit): AddonException = assertThrows(AddonException::class.java) { runBlocking { ask() } }

    @Test
    fun `whatever is pasted leads to the manifest`() {
        val expected = mapOf(
            "https://one.example/manifest.json" to "https://one.example/manifest.json",
            "  https://one.example/manifest.json\n" to "https://one.example/manifest.json",
            "stremio://one.example/abc/manifest.json" to "https://one.example/abc/manifest.json",
            "one.example" to "https://one.example/manifest.json",
            "https://one.example/" to "https://one.example/manifest.json",
            "https://one.example/key=1%7C2/configure" to "https://one.example/key=1%7C2/manifest.json",
            "http://192.168.1.4:7000/x/" to "http://192.168.1.4:7000/x/manifest.json",
            "192.168.1.4:7000/x" to "http://192.168.1.4:7000/x/manifest.json",
            "stremio://nas.local/manifest.json" to "http://nas.local/manifest.json",
            "nas:7000" to "http://nas:7000/manifest.json",
            "fd.one.example:7000" to "https://fd.one.example:7000/manifest.json",
            "https://one.example/manifest.json?token=a%2Bb" to "https://one.example/manifest.json?token=a%2Bb",
        )
        for ((typed, address) in expected) assertWithMessage(typed).that(StremioAddress.tidied(typed)).isEqualTo(address)
        for (nothing in listOf("", "   ", "https://", "ftp://one.example/manifest.json", "two words")) {
            assertWithMessage(nothing).that(StremioAddress.tidied(nothing)).isNull()
        }
    }

    @Test
    fun `asks the way add-ons expect it`() {
        fun asked(address: String, id: String, vararg extras: Pair<String, String>) =
            StremioAddress.of(address, "catalog", "movie", id, extras.toMap()).toString()
        assertThat(asked("https://a.example/x/manifest.json", "top")).isEqualTo("https://a.example/x/catalog/movie/top.json")
        assertThat(asked("https://a.example/manifest.json?t=1", "tt1:2:3")).isEqualTo("https://a.example/catalog/movie/tt1%3A2%3A3.json?t=1")
        assertThat(asked("https://a.example/manifest.json", "top", "search" to "Käpt'n & Co/2+2", "skip" to "100"))
            .isEqualTo("https://a.example/catalog/movie/top/search=K%C3%A4pt'n%20%26%20Co%2F2%2B2&skip=100.json")
    }

    @Test
    fun `a manifest says what there is to browse, search and play`() = runBlocking<Unit> {
        val addon = addon(
            """{"id":"org.example","name":"Example","types":["movie","series"],"idPrefixes":["tt"],
              "resources":["catalog",{"name":"stream","types":["movie","tv"],"idPrefixes":["tt","ex:"]},{"name":"meta","types":["series"]}, 7],
              "catalogs":[
                {"type":"movie","id":"top","name":"Popular","extra":[{"name":"search"},{"name":"genre","options":["Drama","War"]},{"name":"skip"}]},
                {"type":"movie","id":"year","name":"New","extra":[{"name":"genre","isRequired":true,"options":["2026","2025"]}]},
                {"type":"movie","id":"find","name":"Find","extra":[{"name":"search","isRequired":true}]},
                {"type":"series","id":"last","name":"Calendar","extra":[{"name":"calendarVideosIds","isRequired":true}]},
                {"type":"series","id":"old_way","genres":["Crime"],"extraSupported":["genre","skip"],"extraRequired":[]},
                {"type":"tv","id":"channels","name":"Channels"},
                {"type":"movie"}, "nonsense"
              ],"behaviorHints":{"configurationRequired":true}}""",
        )
        val manifest = client.manifest(addon.address)
        assertThat(manifest.needsSetUp).isTrue()
        val it = Addon(addon.address, manifest.name, manifest)
        assertThat(it.lists(AddonKind.MOVIES).map { list -> list.name }).containsExactly("Popular", "New").inOrder()
        assertThat(it.lists(AddonKind.SHOWS).map { list -> list.name }).containsExactly("old way", "Channels").inOrder()
        assertThat(it.searchable(AddonKind.MOVIES).map { list -> list.name }).containsExactly("Popular", "Find").inOrder()
        assertThat(it.searchable(AddonKind.SHOWS)).isEmpty()
        assertThat(it.id).isLessThan(0)
        val (popular, new) = it.lists(AddonKind.MOVIES)
        assertThat(listOf(popular.hasMore, popular.needsGenre, new.hasMore, new.needsGenre)).containsExactly(true, false, false, true).inOrder()
        assertThat(it.lists(AddonKind.SHOWS).first().genres).containsExactly("Crime")

        assertThat(manifest.offers("stream", "movie", "ex:7")).isTrue()
        assertThat(manifest.offers("stream", "series", "tt7")).isFalse()
        assertThat(manifest.offers("meta", "series", "tt7")).isTrue()
        assertThat(manifest.offers("meta", "series", "kitsu:7")).isFalse()
        assertThat(manifest.offers("subtitles")).isFalse()
    }

    @Test
    fun `titles are read however untidily they are written`() = runBlocking<Unit> {
        val addon = addon()
        addon.answers["/catalog/movie/top.json"] = """{"metas":[
            {"id":"tt1","type":"movie","name":"One","poster":"https://p.example/1.jpg","releaseInfo":"2019","imdbRating":"8.1","genres":["Drama","War"],"description":"About one."},
            {"id":"tt2","name":"Two","poster":"/relative.jpg","releaseInfo":2020,"imdbRating":7,"genre":"Crime, Drama","runtime":96,"cast":null,"director":"Somebody"},
            {"id":"tt3","name":"Three","posterShape":"landscape","year":"2008–","imdbRating":"","released":"2008-01-20T00:00:00.000Z",
             "links":[{"name":"A Person","category":"Cast","url":"stremio:///x"},{"name":"Drama","category":"Genres","url":"stremio:///y"}]},
            {"id":"tt4"}, {"name":"No id"}, null, 5
        ]}"""
        val (one, two, three) = client.titles(addon.address, AddonCatalog("movie", "top", "Top")).also { assertThat(it).hasSize(3) }
        assertThat(one.poster).isEqualTo("https://p.example/1.jpg")
        assertThat(listOf(one.years, one.year, one.rating, one.genres, one.plot)).containsExactly("2019", 2019, 8.1, listOf("Drama", "War"), "About one.").inOrder()
        assertThat(two.type).isEqualTo("movie")
        assertThat(listOf(two.poster, two.years, two.rating, two.genres, two.runtime, two.directors))
            .containsExactly(null, "2020", 7.0, listOf("Crime", "Drama"), "96 min", listOf("Somebody")).inOrder()
        assertThat(listOf(three.posterIsWhole, three.years, three.rating, three.cast, three.genres))
            .containsExactly(true, "2008", null, listOf("A Person"), listOf("Drama")).inOrder()
    }

    @Test
    fun `episodes come in order, the specials last`() = runBlocking<Unit> {
        val addon = addon()
        addon.answers["/meta/series/tt9.json"] = """{"meta":{"id":"tt9","type":"series","name":"Nine","videos":[
            {"id":"tt9:0:1","season":0,"episode":1,"name":"Special"},
            {"id":"tt9:2:1","season":2,"number":1,"title":"Later","released":"2013-01-20T05:00:00.000Z"},
            {"id":"tt9:1:10","season":1,"episode":"10","name":"Ten","thumbnail":"10.jpg","description":"About ten."},
            {"id":"tt9:1:2","season":1,"episode":2,"name":"Two","firstAired":"2012-02-03","thumbnail":"https://p.example/2.jpg","overview":"About two."},
            {"id":"tt9:1:2","season":1,"episode":2,"name":"Two again"}, {"season":1}
        ]}}"""
        val details = client.details(addon.address, "series", "tt9")!!
        assertThat(details.isSeries).isTrue()
        assertThat(details.videos.map { it.numberedName }).containsExactly("S1E2 · Two", "S1E10 · Ten", "S2E1 · Later", "S0E1 · Special").inOrder()
        assertThat(details.videos[0].releasedAtMillis).isEqualTo(1328227200000)
        // Only an address the picture can be had from is one.
        assertThat(details.videos.map { it.picture }).containsExactly("https://p.example/2.jpg", null, null, null).inOrder()
        assertThat(details.videos.map { it.plot }).containsExactly("About two.", "About ten.", null, null).inOrder()
        assertThat(details.videos[2].releasedAtMillis).isEqualTo(1358658000000)
        // An id with signs in it, and one nobody has heard of.
        assertThat(client.details(addon.address, "series", "a:b/c")).isNull()
        assertThat(addon.asked.last()).isEqualTo("/meta/series/a%3Ab%2Fc.json")
    }

    @Test
    fun `what plays a title that isn't a series`() = runBlocking<Unit> {
        val addon = addon()
        addon.answers["/meta/movie/a.json"] = """{"meta":{"id":"a","name":"A"}}"""
        addon.answers["/meta/movie/b.json"] = """{"meta":[{"id":"b","name":"B","videos":[{"id":"b-file","title":"B"}]}]}"""
        addon.answers["/meta/movie/c.json"] = """{"meta":{"id":"c","name":"C","behaviorHints":{"defaultVideoId":"c-1"}}}"""
        addon.answers["/meta/tv/d.json"] = """{"meta":{"id":"d","type":"tv","name":"D","videos":[{"id":"d-20","title":"News"},{"id":"d-21","title":"Film"}]}}"""
        suspend fun played(type: String, id: String) = client.details(addon.address, type, id)!!.also { assertThat(it.isSeries).isFalse() }.itself.id
        assertThat(listOf(played("movie", "a"), played("movie", "b"), played("movie", "c"), played("tv", "d")))
            .containsExactly("a", "b-file", "c-1", "d").inOrder()
    }

    @Test
    fun `only what can be played is offered, with its headers and subtitles`() = runBlocking<Unit> {
        val addon = addon()
        addon.answers["/stream/series/tt9%3A1%3A2.json"] = """{"streams":[
            {"name":"Example\n4K","title":"Nine.S01E02.mkv\n👤 89 💾 2.1 GB","url":"https://cdn.example/a|b.mkv?x=1+2",
             "behaviorHints":{"bingeGroup":"ex-4k","proxyHeaders":{"request":{"User-Agent":"Some Player/1.0","Referer":"https://ex.example/?a=1&b=2"}}},
             "subtitles":[{"id":"1","url":"https://s.example/1.vtt","lang":"eng"},{"lang":"ger"}]},
            {"title":"Just a title","url":"HTTPS://cdn.example/c.mp4"},
            {"name":"A torrent","infoHash":"24c8802e2624e17d46cd555f364debd949f2c81e","fileIdx":0},
            {"name":"YouTube","ytId":"9bZkp7q19f0"}, {"name":"Web","externalUrl":"https://x.example"}, {"url":"magnet:?xt=1"}
        ]}"""
        val found = client.streams(addon.address, "Example", "series", "tt9:1:2")
        assertThat(found.elsewhere).isEqualTo(4)
        val (first, second) = found.playable.also { assertThat(it).hasSize(2) }
        val spec = StreamSpec.parse(first.url)
        assertThat(spec.url).isEqualTo("https://cdn.example/a%7Cb.mkv?x=1+2")
        assertThat(spec.headers).containsExactly("User-Agent", "Some Player/1.0", "Referer", "https://ex.example/?a=1&b=2")
        assertThat(listOf(first.title, first.details, first.group, first.addonName))
            .containsExactly("Example 4K", "Nine.S01E02.mkv\n👤 89 💾 2.1 GB", "ex-4k", "Example").inOrder()
        assertThat(first.subtitles.map { it.language to it.url }).containsExactly("eng" to "https://s.example/1.vtt")
        assertThat(listOf(second.title, second.details, second.url)).containsExactly("Just a title", null, "HTTPS://cdn.example/c.mp4").inOrder()
        // It has nothing for this one, which is no error.
        assertThat(client.streams(addon.address, "Example", "movie", "tt1").playable).isEmpty()
    }

    @Test
    fun `it says what went wrong, and never with the address`() = runBlocking<Unit> {
        val addon = addon("""{"name":"No id"}""", below = "/secret-key")
        assertThat(problem { client.manifest(addon.address) }.problem).isEqualTo(AddonProblem.NOT_UNDERSTOOD)
        addon.answers["/manifest.json"] = "<html>A page</html>"
        assertThat(problem { client.manifest(addon.address) }.problem).isEqualTo(AddonProblem.NOT_UNDERSTOOD)
        addon.failing = 503
        val refused = problem { client.titles(addon.address, AddonCatalog("movie", "top", "Top")) }
        assertThat(refused.problem to refused.code).isEqualTo(AddonProblem.REFUSED to 503)
        assertThat(problem { client.streams(addon.address, "A", "movie", "tt1") }.code).isEqualTo(503)
        addon.close()
        val gone = problem { client.manifest(addon.address) }
        assertThat(gone.problem).isEqualTo(AddonProblem.UNREACHABLE)
        assertThat(problem { client.manifest("nonsense") }.problem).isEqualTo(AddonProblem.ADDRESS)
        for (said in listOf(refused, gone)) assertThat("${said.message} $said").doesNotContain("secret-key")
    }

    @Test
    fun `nobody waits for an answer that is no longer wanted`() = runBlocking<Unit> {
        val addon = addon()
        val gate = java.util.concurrent.CountDownLatch(1)
        addon.waiting = gate
        val asking = async { client.streams(addon.address, "A", "movie", "tt1") }
        while (addon.asked.isEmpty()) delay(10)
        val from = System.nanoTime()
        asking.cancel()
        runCatching { asking.await() }
        assertThat((System.nanoTime() - from) / 1_000_000).isLessThan(2_000)
        gate.countDown()
    }
}
