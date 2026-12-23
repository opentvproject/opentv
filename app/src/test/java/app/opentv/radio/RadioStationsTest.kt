/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.repo.CategoryLocks
import app.opentv.data.repo.ViewerRules
import app.opentv.data.repo.liveGroupKey
import app.opentv.radio.RadioSection.Kind
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How the stations are laid out on the Radio page, and which of them may be there at all. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class RadioStationsTest {
    private val music = category("m", "UK| Music Radio")
    private val talk = category("t", "Talk Radio")
    private val musicHd = category("9", "Music Radio HD", sourceId = 2)
    private val categories = listOf(music, talk, musicHd)

    private val harbour = station(1, "Harbour FM", "m")
    private val jazz = station(2, "Jazz Quay", "m")
    private val shoreline = station(3, "Talk Shoreline", "t")
    private val harbourHd = station(4, "Harbour FM", "9", sourceId = 2, quality = 200)

    private fun list(
        vararg channels: Channel,
        rules: ViewerRules = ViewerRules(),
        merged: Boolean = true,
        favouriteOrder: List<Long> = emptyList(),
        categoryOrder: List<String> = emptyList(),
    ) = RadioList.of(channels.toList(), categories, rules, merged, favouriteOrder, categoryOrder)

    private fun RadioList.names() = sections.map { section -> section.title to section.stations.map { it.name } }
    private fun RadioList.ids() = sections.flatMap { it.stations }.map { it.id }.toSet()

    @Test
    fun `stations under their categories, in the provider's order`() {
        assertThat(list(harbour, shoreline, jazz).names()).containsExactly(
            "Music Radio" to listOf("Harbour FM", "Jazz Quay"),
            "Talk Radio" to listOf("Talk Shoreline"),
        ).inOrder()
    }

    @Test
    fun `copies make one row, the best one first`() {
        val list = list(harbour, jazz, harbourHd)
        assertThat(list.names()).containsExactly("Music Radio" to listOf("Harbour FM", "Jazz Quay"))
        val station = list.stationOf(harbour.id)!!
        assertThat(station.channel).isEqualTo(harbourHd)
        assertThat(list.stationOf(harbourHd.id)).isSameInstanceAs(station)
        assertThat(station.copies).hasSize(2)
    }

    @Test
    fun `unmerged, every copy is on its own, under its own category and the provider's name`() {
        val list = list(harbour, harbourHd.copy(name = "UK| Harbour FM HD"), merged = false)
        assertThat(list.names()).containsExactly(
            "UK| Music Radio" to listOf("Harbour FM"),
            "Music Radio HD" to listOf("UK| Harbour FM HD"),
        ).inOrder()
    }

    @Test
    fun `a station with copies in two categories is under both`() {
        val list = list(harbour, station(5, "Harbour FM", "t"), shoreline)
        assertThat(list.names()).containsExactly(
            "Music Radio" to listOf("Harbour FM"),
            "Talk Radio" to listOf("Harbour FM", "Talk Shoreline"),
        ).inOrder()
    }

    @Test
    fun `favourites first, in the viewer's own order`() {
        val list = list(
            harbour.copy(favourite = true), jazz, shoreline.copy(favourite = true),
            favouriteOrder = listOf(shoreline.id, harbour.id),
        )
        assertThat(list.sections.first().kind).isEqualTo(Kind.FAVOURITES)
        assertThat(list.names().first().second).containsExactly("Talk Shoreline", "Harbour FM").inOrder()
        // They stay under their categories as well.
        assertThat(list.sections).hasSize(3)
    }

    @Test
    fun `the viewer's order of categories counts here too`() {
        val order = list(harbour, shoreline, categoryOrder = listOf(liveGroupKey(talk)))
        assertThat(order.names().map { it.first }).containsExactly("Talk Radio", "Music Radio").inOrder()
        val unmerged = list(harbour, shoreline, merged = false, categoryOrder = listOf("t", "m"))
        assertThat(unmerged.names().map { it.first }).containsExactly("Talk Radio", "UK| Music Radio").inOrder()
    }

    @Test
    fun `stations without a category come last`() {
        val lost = station(6, "Lost Signal", null)
        val sections = list(lost, harbour).sections
        assertThat(sections.last().kind).isEqualTo(Kind.UNFILED)
        assertThat(sections.last().stations.single().name).isEqualTo("Lost Signal")
    }

    @Test
    fun `switched-off, PIN-hidden and locked stations are not there`() {
        assertThat(list(harbour, shoreline, rules = ViewerRules(off = setOf("1|m"))).ids()).containsExactly(3L)
        assertThat(list(harbour, shoreline, rules = ViewerRules(locked = setOf("1|3"))).ids()).containsExactly(1L)
        val byName = ViewerRules(behindPin = CategoryLocks.of(setOf(liveGroupKey(music)), AppSettings.PlaylistMode.MERGED))
        assertThat(list(harbour, harbourHd, shoreline, rules = byName).ids()).containsExactly(3L)
        assertThat(list(harbour, rules = ViewerRules(off = setOf("1|m"))).isEmpty).isTrue()
    }

    @Test
    fun `a locked copy doesn't take the open one with it`() {
        val station = list(harbour, harbourHd, rules = ViewerRules(locked = setOf("2|4"))).stationOf(harbour.id)!!
        assertThat(station.copies).containsExactly(harbour)
    }

    @Test
    fun `next and previous in a mixed list and in a category`() {
        val list = list(harbour, jazz, shoreline, harbourHd)
        // 77 is a television channel; 1 and 4 are the same station.
        assertThat(list.among(listOf(shoreline.id, 77, harbour.id, harbourHd.id)).map { it.name })
            .containsExactly("Talk Shoreline", "Harbour FM").inOrder()
        assertThat(list.neighboursOf(jazz.id).map { it.name }).containsExactly("Harbour FM", "Jazz Quay").inOrder()
        assertThat(list.neighboursOf(77)).isEmpty()
    }

    @Test
    fun `a favourite's neighbours are those of its category`() {
        val list = list(harbour.copy(favourite = true), jazz)
        assertThat(list.neighboursOf(harbour.id).map { it.name }).containsExactly("Harbour FM", "Jazz Quay").inOrder()
    }

    // ---- From the database -----------------------------------------------------------------------

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: OpenTvDatabase
    private lateinit var app: TestCatalog
    private val catalog get() = app.repository
    private val settings = AppSettings.get(context)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, OpenTvDatabase::class.java).allowMainThreadQueries().build()
        app = TestCatalog(db, settings)
    }

    @After
    fun tearDown() {
        app.close()
        db.close()
        settings.setLiveEnabled(true)
        settings.setCategoriesOff(settings.offCategories.value, off = false)
    }

    private suspend fun observed() = RadioStations.observe(catalog, settings).first()

    @Test
    fun `television, hidden stations and switched-off providers stay out`() = runBlocking<Unit> {
        for (id in 1L..2L) {
            db.sources().insert(Source(id = id, name = "Test $id", kind = SourceKind.M3U, url = "http://example.test/$id"))
        }
        db.categories().upsertAll(categories)
        db.channels().upsertAll(
            listOf(harbour, jazz.copy(hidden = true), shoreline, station(7, "Harbour News", "m").copy(radio = false)),
        )
        assertThat(observed().ids()).containsExactly(1L, 3L)

        settings.setCategoriesOff(listOf(AppSettings.categoryKey(1, "t")), off = true)
        assertThat(observed().ids()).containsExactly(1L)
        settings.setLiveEnabled(false)
        assertThat(observed().isEmpty).isTrue()
    }

    private fun category(id: String, name: String, sourceId: Long = 1) =
        Category(id = id, sourceId = sourceId, name = name, kind = StreamKind.LIVE)

    private fun station(id: Long, name: String, categoryId: String?, sourceId: Long = 1, quality: Int = 0) = Channel(
        id = id, sourceId = sourceId, streamId = "$id", name = name, groupKey = "radio:" + name.lowercase(),
        qualityRank = quality, categoryId = categoryId, logoUrl = null, epgChannelId = null, number = null,
        streamUrl = "http://example.test/$id", radio = true,
    )
}
