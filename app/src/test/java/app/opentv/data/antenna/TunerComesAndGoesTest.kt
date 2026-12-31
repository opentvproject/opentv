/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.antenna

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.model.shownName
import app.opentv.testing.FakeTvTuner
import app.opentv.testing.FakeTvTuner.Station
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A TV tuner's channels aren't always there (issue #223): its stick can be pulled out, a scan takes every station away before
 * it finds them again, and the TV may lock one for an evening. What the viewer has chosen for them has to outlast all of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TunerComesAndGoesTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(context, OpenTvDatabase::class.java).allowMainThreadQueries().build()
    private val harbour = Station(1, "1", "Harbour TV", programmes = listOf("Morning Tide", "Harbour News"))
    private val quay = Station(2, "2", "Quay News")
    private val pier = Station(3, "3", "Pier Films")
    private val tuner = FakeTvTuner(context).apply { stations = listOf(harbour, quay, pier) }

    @After fun tearDown() = db.close()

    private suspend fun refresh() = Antenna.refresh(context, db)
    private suspend fun listed() = db.channels().observe(null, null).first()
    private suspend fun favourites() = db.channels().observeFavourites().first().map { it.shownName }
    private suspend fun guide() = db.programmes().window(0, Long.MAX_VALUE)
    private suspend fun programmes() = guide().map { it.title }
    private suspend fun OpenTvDatabase.row(name: String) = channels().allForMatching().single { it.name == name }

    /** Two are favourites, one has another name and a guide of the viewer's choice, one is hidden. */
    private suspend fun choose() {
        db.channels().setFavourite(db.row("Harbour TV").id, true)
        db.channels().setFavourite(db.row("Quay News").id, true)
        db.channels().setCustomName(db.row("Quay News").id, "News at Six")
        db.channels().setEpgOverride(db.row("Quay News").id, "quay.example")
        db.channels().setHidden(db.row("Pier Films").id, true)
    }

    @Test fun `with the stick pulled out the channels stay in Live TV`() = runBlocking<Unit> {
        refresh()
        choose()
        val before = db.channels().allForMatching()
        tuner.plug(false)
        assertThat(refresh()).isEmpty()
        assertThat(db.channels().allForMatching()).isEqualTo(before)
        assertThat(listed().map { it.name }).containsExactly("Harbour TV", "Quay News").inOrder()
        assertThat(db.categories().observe(StreamKind.LIVE).first()).hasSize(1)
        assertThat(programmes()).containsExactly("Morning Tide", "Harbour News")
    }

    @Test fun `so they do while a scan has taken every station away`() = runBlocking<Unit> {
        refresh()
        choose()
        tuner.stations = emptyList()
        refresh()
        assertThat(favourites()).containsExactly("Harbour TV", "News at Six")
    }

    @Test fun `a station that isn't there goes from every list, and comes back as it was`() = runBlocking<Unit> {
        refresh()
        choose()
        val before = db.row("Quay News")
        for (without in listOf(listOf(harbour, pier), listOf(harbour, quay.copy(locked = true), pier))) {
            tuner.stations = without
            refresh()
            assertThat(favourites()).containsExactly("Harbour TV")
            assertThat(listed().map { it.name }).containsExactly("Harbour TV")
            assertThat(db.channels().forSource(ANTENNA_ID)).hasSize(2)
            assertThat(db.channels().toMatch()).hasSize(2)

            // Android numbers the stations anew with every scan.
            tuner.stations = listOf(harbour, quay.copy(row = 92), pier)
            refresh()
            val back = db.row("Quay News")
            assertThat(back).isEqualTo(before.copy(streamUrl = back.streamUrl))
            assertThat(back.streamUrl).endsWith("/92")
            assertThat(favourites()).containsExactly("Harbour TV", "News at Six")
        }
    }

    @Test fun `without the permission they all go, and with it they are back as they were`() = runBlocking<Unit> {
        refresh()
        choose()
        val before = db.channels().allForMatching()
        tuner.allow(false)
        refresh()
        assertThat(listed()).isEmpty()
        assertThat(db.categories().observe(StreamKind.LIVE).first()).isEmpty()
        assertThat(programmes()).isEmpty()
        tuner.allow(true)
        refresh()
        assertThat(db.channels().allForMatching()).isEqualTo(before)
        assertThat(programmes()).containsExactly("Morning Tide", "Harbour News")
    }

    /** After every write Live TV reads its whole list anew, and this happens every quarter of an hour. */
    @Test fun `nothing is written while nothing has changed`() = runBlocking<Unit> {
        fun changes() = db.openHelper.writableDatabase.query("SELECT total_changes()").use { it.moveToFirst(); it.getLong(0) }
        refresh()
        val before = changes()
        repeat(3) { refresh() }
        assertThat(changes()).isEqualTo(before)

        tuner.stations = listOf(harbour.copy(programmes = listOf("Morning Tide", "The Long Pier")), quay, pier)
        val kept = guide().single { it.title == "Morning Tide" }
        refresh()
        assertThat(programmes()).containsExactly("Morning Tide", "The Long Pier")
        assertThat(guide()).contains(kept)
        tuner.stations = listOf(harbour.copy(programmes = listOf("Morning Tide")), quay, pier)
        refresh()
        assertThat(guide()).containsExactly(kept)
    }

    @Test fun `the channel that was on opens although a scan has numbered it anew`() = runBlocking<Unit> {
        refresh()
        val last = db.row("Quay News")
        tuner.stations = listOf(harbour.copy(row = 2), quay.copy(row = 7), pier)
        assertThat(Antenna.resolve(context, last)?.id).isEqualTo(7)
        tuner.stations = listOf(harbour, quay.copy(locked = true), pier)
        assertThat(Antenna.resolve(context, last)).isNull()
    }

    @Test fun `the order is that of the TV, in one piece, whatever came first`() = runBlocking<Unit> {
        val provider = db.sources().insert(Source(name = "IPTV", kind = SourceKind.M3U, url = "http://localhost"))
        db.channels().upsertAll(listOf("Anchor", "Zenith").mapIndexed { at, name ->
            Channel(sourceId = provider, streamId = name, name = name, categoryId = null, logoUrl = null, epgChannelId = null,
                number = null, streamUrl = "http://localhost/$name", sortIndex = at)
        })
        refresh()
        assertThat(listed().map { it.name }).containsExactly("Harbour TV", "Quay News", "Pier Films", "Anchor", "Zenith").inOrder()
        tuner.stations = listOf(harbour.copy(number = "9"), quay, pier, Station(4, "1", "Buoy TV"))
        refresh()
        assertThat(listed().map { it.name })
            .containsExactly("Buoy TV", "Quay News", "Pier Films", "Harbour TV", "Anchor", "Zenith").inOrder()
    }

    /** The number of a station is a different one on every TV, and may be another station's there. */
    @Test fun `a sync between devices leaves the tuner's channels out`() = runBlocking<Unit> {
        refresh()
        choose()
        assertThat(db.channels().favouriteUrls()).isEmpty()
        assertThat(db.channels().hiddenUrls()).isEmpty()
        assertThat(db.channels().addresses()).isEmpty()
    }

    @Test fun `the channel keys go through the tuner's channels, or through the provider's`() = runBlocking<Unit> {
        val provider = db.sources().insert(Source(name = "IPTV", kind = SourceKind.M3U, url = "http://localhost"))
        db.channels().upsertAll(listOf("Anchor", "Zenith").mapIndexed { at, name ->
            Channel(sourceId = provider, streamId = name, name = name, categoryId = null, logoUrl = null, epgChannelId = null,
                number = null, streamUrl = "http://localhost/$name", sortIndex = at)
        })
        refresh()
        TestCatalog(db, AppSettings.get(context)).use { catalog ->
            suspend fun with(name: String) = catalog.repository.listedWith(db.row(name)).map { it.name }
            assertThat(with("Quay News")).containsExactly("Harbour TV", "Quay News", "Pier Films").inOrder()
            assertThat(with("Anchor")).containsExactly("Anchor", "Zenith").inOrder()
        }
    }

    @Test fun `a stick that is put in is noticed`() = runBlocking<Unit> {
        tuner.plug(false)
        var seen = 0
        val watching = launch { Antenna.arrivals(context).collect { seen++ } }
        repeat(5) { yield() }
        tuner.plug(true)
        withTimeout(5_000) {
            while (seen == 0) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                yield()
            }
        }
        assertThat(seen).isEqualTo(1)
        watching.cancel()
    }
}
