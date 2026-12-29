/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.data.antenna.ANTENNA_ID
import app.opentv.data.antenna.Antenna
import app.opentv.data.antenna.DelayedGuide
import app.opentv.data.antenna.TunerGuideNames
import app.opentv.data.antenna.StationMap
import app.opentv.data.antenna.StationGuide
import app.opentv.data.antenna.transportKey
import app.opentv.data.antenna.TerrestrialChannel
import app.opentv.data.antenna.isAntenna
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.EpgChannelAlias
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import android.media.tv.TvContract
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class AntennaTest {
    @Test fun freshTunerOffersScanButReturningOrMappedViewersCheckFirst() {
        assertThat(antennaStep(false, false, false, false, false)).isEqualTo(AntennaStep.SCAN)
        assertThat(antennaStep(false, false, false, true, false)).isEqualTo(AntennaStep.CHECK)
        assertThat(antennaStep(false, false, true, false, false)).isEqualTo(AntennaStep.CHECK)
    }

    @Test fun publishedListingsOrStationsSupersedeScanInstructions() {
        for (opened in listOf(false, true)) {
            assertThat(antennaStep(false, true, false, opened, false)).isEqualTo(AntennaStep.REVIEW)
            assertThat(antennaStep(true, false, false, opened, false)).isEqualTo(AntennaStep.CHANNELS_ONLY)
            assertThat(antennaStep(true, true, true, opened, true)).isEqualTo(AntennaStep.CHANNELS_AND_GUIDE)
            assertThat(antennaStep(true, false, false, opened, true)).isEqualTo(AntennaStep.CHANNELS_AND_GUIDE)
        }
    }

    private val mapDocument = """{"version":1,"input":"box/tuner","channels":[
        {"id":42,"number":"7","name":"Seven"},{"id":9,"number":"70","name":"Seven HD"}]}"""

    @Test fun mapsIndependentlyPublishedServicesAndKeepsSimulcastsSeparate() {
        val rows = StationMap.parse(mapDocument)
        fun select(inputs: Set<String> = setOf("box/tuner"), visible: Set<Long> = emptySet(),
                   ids: Set<Long> = setOf(42L, 9L, 81L), id: Long? = null) =
            StationMap.select(rows, inputs, visible, ids, id)
        assertThat(select().map { it.number }).containsExactly("7", "70")
        assertThat(select(id = 9).single().name).isEqualTo("Seven HD")
        assertThat(select(visible = setOf(9L)).single().id).isEqualTo(42L)
        assertThat(select(ids = emptySet())).isEmpty()
        assertThat(select(id = 81)).isEmpty()
        assertThat(select(inputs = setOf("other/tuner"))).isEmpty()
        assertThat(select(inputs = setOf("box/tuner", "box/another"))).isEmpty()
    }

    @Test fun rejectsAmbiguousOrInvalidStationMaps() {
        for (bad in listOf(mapDocument.replace("42", "9"), mapDocument.replace("70", "7"),
            mapDocument.replace("70", "-1"), mapDocument.replace("Seven HD", ""),
            mapDocument.replace("42", "0"), mapDocument.replace("version\":1", "version\":2"))) {
            assertThat(runCatching { StationMap.parse(bad) }.isFailure).isTrue()
        }
    }

    @Test fun suggestionsRequireUnambiguousTrackLabelsAndNeverUseTrackOrProgrammeIds() {
        val a = android.os.Bundle().apply {
            putString("vendor.Service_Name", "Ridge")
            putInt("logicalChannelNumber", 3)
            putString("title", "The crossing")
            putInt("service_id", 13)
        }
        val b = android.os.Bundle().apply {
            putString("channelName", "Ridge HD")
            putInt("lcn", 31)
        }
        assertThat(StationMap.hints(listOf(a))).isEqualTo("Ridge" to "3")
        assertThat(StationMap.hints(listOf(a, b))).isEqualTo("" to "")
        assertThat(StationMap.hints(emptyList())).isEqualTo("" to "")
    }

    @Test fun savedLabelsKeepSimulcastsAndUnnumberedStationsSeparate() {
        val rows = StationMap.parse(mapDocument)
        val unnumbered = rows.map { it.copy(number = "", name = "Same") }
        assertThat(StationMap.parse(StationMap.encode(unnumbered))).isEqualTo(unnumbered)
        assertThat(unnumbered.first().channel(0).number).isNull()
        val duplicate = rows + rows.first().copy(id = 77, number = "07.0")
        assertThat(runCatching { StationMap.parse(StationMap.encode(duplicate)) }.isFailure).isTrue()
        assertThat(runCatching { StationMap.encode(rows + rows.last().copy(input = "other/tuner")) }.isFailure).isTrue()
    }

    @Test fun requiresAnInstalledInputAndAnExplicitBroadcastType() {
        val installed = setOf("tuner")
        for (type in listOf("TYPE_DVB_T", "TYPE_DVB_T2", "TYPE_DVB_C", "TYPE_DVB_C2", "TYPE_DVB_S", "TYPE_DVB_S2")) {
            assertThat(Antenna.accepts(type, "tuner", installed)).isTrue()
            assertThat(Antenna.accepts(type, "gone", installed)).isFalse()
        }
        for (type in listOf(null, "TYPE_DVB_H", "TYPE_DVB_SH", "TYPE_OTHER", "TYPE_PREVIEW")) {
            assertThat(Antenna.accepts(type, "tuner", installed)).isFalse()
        }
    }

    @Test fun ordersNumbersAndSubchannelsWithoutDroppingDifferentInputs() {
        val stations = listOf("10", "2.10", "2", "2.2", "", "2").mapIndexed { index, number ->
            TerrestrialChannel(index.toLong(), "input$index", number, "Station $index")
        }
        assertThat(Antenna.ordered(stations + stations.first()).map { it.id })
            .containsExactly(2L, 5L, 3L, 1L, 0L, 4L).inOrder()
    }

    private val station = TerrestrialChannel(42, "box/input", "3.2", "Ridge", 14, 12, 8)

    @Test fun unnumberedLabelsUseNaturalOrderAndPreserveManualMoves() = checkDb { db ->
        val rows = (1L..12L).map { TerrestrialChannel(it, "box/input", "", "Antenna TV · $it") }
        val ordered = Antenna.ordered(rows.reversed())
        assertThat(ordered).containsExactlyElementsIn(rows).inOrder()
        Antenna.replace(db, rows.sortedBy { it.name }, emptyList(), "Antenna")
        Antenna.replace(db, ordered, emptyList(), "Antenna")
        val saved = db.channels().forSource(ANTENNA_ID).sortedBy { it.sortIndex }
        assertThat(saved.map { it.name }).containsExactlyElementsIn(rows.map { it.name }).inOrder()
        assertThat(saved.all { it.number == null }).isTrue()
        db.channels().setSortIndex(saved.first().id, 1)
        db.channels().setSortIndex(saved[1].id, 0)
        Antenna.replace(db, ordered, emptyList(), "Antenna")
        assertThat(db.channels().forSource(ANTENNA_ID).minBy { it.sortIndex }.id).isEqualTo(saved[1].id)
    }

    @Test fun idleGuideUsesContinuousCoverageInsteadOfTheLastPublishedTimestamp() {
        val now = 120_000L
        val spans = listOf(900_000L to 980_000L, 60_000L to 180_000L, 181_000L to 240_000L)
        assertThat(Antenna.continuousEnd(now, spans)).isEqualTo(240_000L)
        assertThat(Antenna.continuousEnd(now, emptyList())).isEqualTo(now)
    }

    @Test fun idleGuideGroupsOnlyServicesOnTheSameKnownTransport() {
        val neighbour = station.copy(id = 55, service = 10)
        assertThat(station.transportKey()).isEqualTo(neighbour.transportKey())
        assertThat(station.transportKey()).isNotEqualTo(neighbour.copy(input = "other").transportKey())
        assertThat(station.transportKey()).isNotEqualTo(neighbour.copy(network = 1).transportKey())
        assertThat(station.copy(transport = 0).transportKey()).isNotEqualTo(neighbour.copy(transport = 0).transportKey())
    }

    @Test fun tunerIdentityIncludesInputAndService() {
        val channel = station.channel(0)
        assertThat(channel.isAntenna).isTrue()
        assertThat(channel.streamUrl).isEqualTo(TvContract.buildChannelUri(42).toString())
        assertThat(channel.channelNumber.toString()).isEqualTo("3.2")
        assertThat(station.copy(id = 7).key).isEqualTo(station.key)
        assertThat(station.copy(input = "other").key).isNotEqualTo(station.key)
        assertThat(station.copy(service = 9).key).isNotEqualTo(station.key)
        assertThat(station.copy(service = 0).key).isNotEqualTo(station.copy(service = 0, id = 9).key)
        assertThat(channel.copy(sourceId = 1).isAntenna).isFalse()
    }

    private fun checkDb(block: suspend (OpenTvDatabase) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        try { block(db) } finally { db.close() }
    }

    private fun service(id: Long, label: String) = station.copy(id = id, name = label, service = id.toInt(),
        serviceType = TvContract.Channels.SERVICE_TYPE_AUDIO_VIDEO)
    private fun proposed(tv: List<TerrestrialChannel>, guides: List<String>, rows: Map<String, List<Programme>> = emptyMap())
        : StationGuide.Review {
        val aliases = guides.map { EpgChannelAlias(1, it, "$it City", it) }
        return TunerGuideNames.infer(TunerGuideNames.propose(tv, aliases, "City"), tv, "City", rows)
    }

    @Test fun sharedLabelsNeedTheSameProgrammesAndTimes() {
        val names = listOf("Sun Kids", "Sun Family")
        val tv = listOf(service(1, names.joinToString("/")))
        val shows = (1L..5L).map { Programme(feedId = 1, epgChannelId = "sun", startUtcMillis = it,
            endUtcMillis = it + 1, title = "Part $it") }
        val rows = names.associateWith { shows }
        assertThat(proposed(tv, names, rows).automatic[1L]?.inferred).isTrue()
        assertThat(proposed(tv, names, rows + (names.last() to shows.drop(1))).automatic).isEmpty()
        assertThat(proposed(tv, names).automatic).isEmpty()
    }

    @Test fun inferGenreFromSiblingSchedulesWithoutUsingAChannelDictionary() {
        val tv = listOf(service(1, "River"), service(2, "River Sport"), service(3, "River News"))
        val guides = listOf("River", "River Green", "River Gold")
        fun shows(kind: String) = (1L..30L).map { Programme(feedId = 1, epgChannelId = "river",
            startUtcMillis = it, endUtcMillis = it + 1, title = "Part $it", category = kind) }
        val rows = mapOf("River Green" to shows("Sport"), "River Gold" to shows("News"))
        val picks = proposed(tv, guides, rows).automatic
        assertThat(picks[2L]?.guide).isEqualTo("River Green")
        assertThat(picks[3L]?.guide).isEqualTo("River Gold")
        val tie = rows + ("River Gold" to shows("Sport"))
        assertThat(proposed(tv, guides, tie).automatic.keys).containsExactly(1L)
        assertThat(proposed(tv.drop(1), guides, rows).automatic).isEmpty()
    }

    @Test fun numberedNetworksNeedIndependentMatchesAndOneRemainingSchedule() {
        val tv = listOf("Cloud One", "Cloud One HD", "Cloud2", "Cloud Music", "Cloud News")
            .mapIndexed { i, name -> service(i + 1L, name) }
        val guides = listOf("Cloud", "Cloud Metro", "Cloud Music", "Cloud News")
        val picks = proposed(tv, guides).automatic
        assertThat(picks[1L]?.guide).isEqualTo("Cloud")
        assertThat(picks[2L]?.guide).isEqualTo("Cloud")
        assertThat(picks[3L]?.guide).isEqualTo("Cloud Metro")
        assertThat(proposed(tv, guides + "Cloud More").automatic.keys).containsExactly(4L, 5L)
        assertThat(proposed(tv.dropLast(1), guides).automatic.keys).containsExactly(4L)
    }

    @Test fun delayRequiresMatchingReceiverAndUnambiguousBaseGuide() {
        val main = service(1, "River HD")
        val second = service(2, "River HD")
        val delayed = service(3, "River HD +1")
        val rows = listOf(main, second, delayed, service(4, "River +10"), service(5, "River +2"),
            delayed.copy(input = "another"), delayed.copy(network = 51), delayed.copy(serviceType = "RADIO"))
        val pair = DelayedGuide.pairings(rows).single()
        assertThat(pair.target).isEqualTo(delayed)
        val channels = rows.take(3).associate { it.key to it.channel(0) }.toMutableMap()
        channels[main.key] = main.channel(0).copy(epgOverrideId = "original")
        assertThat(DelayedGuide.source(pair, channels)).isEqualTo("original")
        channels[second.key] = second.channel(0).copy(epgOverrideId = "another")
        assertThat(DelayedGuide.source(pair, channels)).isNull()
        channels.remove(second.key)
        channels[delayed.key] = delayed.channel(0).copy(epgOverrideId = "dedicated")
        assertThat(DelayedGuide.source(pair, channels)).isNull()
    }

    @Test fun localDelayMovesOnlyTheRebroadcastAndKeepsTheProgrammeCrossingMidnight() = checkDb { db ->
        val main = service(1, "River")
        val plus = service(2, "River+1")
        val stations = listOf(main, plus)
        val pairs = DelayedGuide.pairings(stations)
        val hour = DelayedGuide.HOUR
        val now = 24 * hour
        val feed = db.epgFeeds().insert(EpgFeed(name = "Regional", enabled = true))
        val row = Programme(feedId = feed, epgChannelId = "river", startUtcMillis = now - 90 * 60000L,
            endUtcMillis = now - 30 * 60000L, title = "Midnight")
        db.programmes().upsertAll(listOf(row))
        Antenna.replace(db, stations, emptyList(), "Tuner")
        val baseId = db.channels().forSource(ANTENNA_ID).single { it.streamId == main.key }.id
        db.channels().setEpgOverride(baseId, "river")
        suspend fun copy(local: List<Programme> = emptyList()) =
            DelayedGuide.supplement(db, pairs, local, now, emptyMap())
        val shifted = copy().single()
        assertThat(shifted.startUtcMillis).isEqualTo(row.startUtcMillis + hour)
        assertThat(shifted.endUtcMillis).isEqualTo(row.endUtcMillis + hour)
        assertThat(shifted.epgChannelId).isEqualTo("dvb:${plus.key}")
        assertThat(shifted.isLiveAt(now)).isTrue()
        assertThat(DelayedGuide.supplement(db, emptyList(), emptyList(), now, emptyMap())).isEmpty()
        val adjusted = DelayedGuide.supplement(db, pairs, emptyList(), now, mapOf("river" to 10)).single()
        assertThat(adjusted.startUtcMillis).isEqualTo(shifted.startUtcMillis + 600000L)
        val native = shifted.copy(title = "Local")
        assertThat(copy(listOf(native))).containsExactly(native)
        assertThat(db.programmes().forGuideChannels(feed, listOf("river"), 0, now).single().startUtcMillis)
            .isEqualTo(row.startUtcMillis)
        val other = db.epgFeeds().insert(EpgFeed(name = "Other", enabled = true))
        db.programmes().upsertAll(listOf(row.copy(feedId = other)))
        assertThat(copy()).isEmpty()
        db.epgFeeds().setEnabled(other, false)
        assertThat(copy()).containsExactly(shifted)
        db.epgFeeds().setEnabled(feed, false)
        assertThat(copy()).isEmpty()
    }

    @Test fun namedStationsPreferTheSelectedCityAndCanShareASimulcastSchedule() {
        val input = station.copy(serviceType = TvContract.Channels.SERVICE_TYPE_AUDIO_VIDEO)
        val stations = listOf("9HD Bay", "Channel 9 Bay", "River", "River HD +1", "ABC TV", "9Go!HD Bay")
            .mapIndexed { i, name -> input.copy(id = i.toLong(), name = name) }
        val aliases = listOf("9 Bay", "9 City", "River", "River City", "ABC Bay", "9Go Bay")
            .map { EpgChannelAlias(1, it, it, it) }
        val review = TunerGuideNames.propose(stations, aliases, "Bay")
        assertThat(review.automatic.mapValues { it.value.name }).containsExactly(
            0L, "9 Bay", 1L, "9 Bay", 2L, "River", 4L, "ABC Bay", 5L, "9Go Bay")
    }

    @Test fun neverGuessForTiesRadioUnpublishedStationsOrAnotherRegion() {
        val station = station.copy(serviceType = TvContract.Channels.SERVICE_TYPE_AUDIO_VIDEO, name = "Ridge")
        val alias = EpgChannelAlias(3, "id", "Ridge Bay", "ridge")
        val other = alias.copy(epgId = "other")
        assertThat(TunerGuideNames.propose(listOf(station), listOf(alias), "City").automatic).isEmpty()
        val review = TunerGuideNames.propose(listOf(station), listOf(alias, other), "Bay")
        assertThat(review.automatic).isEmpty()
        assertThat(review.possible[station.id]).hasSize(2)
        for (type in listOf(null, "OEM_RADIO", TvContract.Channels.SERVICE_TYPE_AUDIO)) {
            assertThat(TunerGuideNames.propose(listOf(station.copy(serviceType = type)), listOf(alias), "Bay")
                .automatic).isEmpty()
        }
    }

    @Test fun saveOnlyReviewedGuideIdsWithCurrentListingsAndPreserveTunerMetadata() = checkDb { db ->
        val input = station.copy(serviceType = TvContract.Channels.SERVICE_TYPE_AUDIO_VIDEO, name = "Ridge HD")
        Antenna.replace(db, listOf(input), emptyList(), "TV")
        val feed = db.epgFeeds().insert(EpgFeed(name = "Guide", enabled = true))
        val alias = EpgChannelAlias(feed, "ridge", "Ridge", "ridge")
        db.epgAliases().upsertAll(listOf(alias, alias.copy(epgId = "empty")))
        val now = System.currentTimeMillis()
        db.programmes().upsertAll(listOf(Programme(feedId = feed, epgChannelId = "ridge", startUtcMillis = now,
            endUtcMillis = now + 60000, title = "News")))
        val review = TunerGuideNames.review(db, listOf(input), feed, "")
        assertThat(review.automatic.getValue(input.id).guide).isEqualTo("ridge")
        suspend fun saved() = db.channels().forSource(ANTENNA_ID).single()
        val before = saved()
        assertThat(before.epgOverrideId).isNull()
        val choices = listOf(input.copy(guide = StationGuide.Link(feed, "ridge")))
        TunerGuideNames.save(db, choices)
        assertThat(saved()).isEqualTo(before.copy(epgOverrideId = "ridge"))
        db.channels().setEpgOverride(before.id, "manual")
        assertThat(runCatching { TunerGuideNames.save(db, choices) }.isFailure).isTrue()
        assertThat(saved().epgOverrideId).isEqualTo("manual")
    }

    @Test fun mixedGuideAndTunerRemovalLeaveIptvAlone() = checkDb { db ->
        val provider = db.sources().insert(Source(name = "IPTV", kind = SourceKind.M3U, url = "http://localhost"))
        val local = station.channel(0)
        val ip = local.copy(sourceId = provider, streamId = "42", groupKey = "ridge", epgChannelId = "guide",
            streamUrl = "http://localhost/42", favourite = true)
        db.channels().upsertAll(listOf(ip))
        val tv = Programme(feedId = ANTENNA_ID, epgChannelId = local.epgChannelId!!, startUtcMillis = 10,
            endUtcMillis = 30, title = "Broadcast")
        db.programmes().upsertAll(listOf(tv.copy(feedId = 1, epgChannelId = "guide", title = "Stream")))
        Antenna.replace(db, listOf(station), listOf(tv), "Antenna")
        assertThat(db.channels().observe(null, null).first().map { it.groupKey }).containsExactly(ip.groupKey, local.groupKey)
        assertThat(db.channels().observe(provider, null).first().single().isAntenna).isFalse()
        assertThat(db.channels().observe(ANTENNA_ID, null).first().single().isAntenna).isTrue()
        assertThat(db.programmes().observeWindow(15, 20).first().map { it.title }).containsExactly("Broadcast", "Stream")
        assertThat(db.sources().enabled().map { it.id }).containsExactly(provider)
        db.sources().setEnabled(provider, false)
        assertThat(db.channels().observe(null, null).first().single().isAntenna).isTrue()
        db.sources().setEnabled(provider, true)
        Antenna.replace(db, emptyList(), emptyList(), "Antenna")
        assertThat(db.categories().observe(StreamKind.LIVE).first()).isEmpty()
        assertThat(db.programmes().observeWindow(15, 20).first().single().title).isEqualTo("Stream")
        assertThat(db.channels().observe(null, null).first().single().favourite).isTrue()
    }

    @Test fun rescanKeepsFavouritesAndManualGuideAndReplacesStaleEntries() = checkDb { db ->
        val old = Programme(feedId = ANTENNA_ID, epgChannelId = station.channel(0).epgChannelId!!,
            startUtcMillis = 1, endUtcMillis = 20, title = "Old")
        Antenna.replace(db, listOf(station, station.copy(id = 4, service = 99)), listOf(old), "Antenna")
        val id = db.channels().bySourceStream(ANTENNA_ID, station.key)!!.id
        db.channels().setFavourite(id, true)
        db.channels().setEpgOverride(id, "xmltv")
        Antenna.replace(db, listOf(station.copy(id = 91)), emptyList(), "Antenna")
        val restored = db.channels().observeFavourites().first().single()
        assertThat(restored.id).isEqualTo(id)
        assertThat(restored.streamUrl).isEqualTo(TvContract.buildChannelUri(91).toString())
        assertThat(restored.epgCandidates).containsExactly("xmltv", old.epgChannelId).inOrder()
        assertThat(db.channels().countForSource(ANTENNA_ID)).isEqualTo(1)
        assertThat(db.programmes().countForFeed(ANTENNA_ID)).isEqualTo(0)
    }

    @Test fun countryAndRegionRespectSystemDefaultsWithoutMixingCountries() {
        val au = java.util.Locale("en", "AU")
        assertThat(StationGuide.defaults(au, "Australia/Hobart")).isEqualTo(StationGuide.Area("AU", "Hobart"))
        assertThat(StationGuide.regions("AU")).contains("Melbourne")
        assertThat(StationGuide.defaults(au, "Europe/Berlin")).isEqualTo(StationGuide.Area("AU", ""))
        assertThat(StationGuide.defaults(java.util.Locale.ROOT, "Pacific/Auckland"))
            .isEqualTo(StationGuide.Area("NZ", "Auckland"))
        assertThat(StationGuide.defaults(java.util.Locale.ROOT, "Etc/UTC").country).isEmpty()
    }

    private fun show(title: String, start: Long, channel: String = "local") =
        Programme(feedId = ANTENNA_ID, epgChannelId = channel, title = title,
            startUtcMillis = start, endUtcMillis = start + 600_000L)

    @Test fun weakAndTiedMatchesStayAvailableForManualSelection() {
        val matcher = StationGuide.Matcher(mapOf(42L to listOf(show("One", 0))), "City", now = 1)
        matcher.channel("a", "Network Coast")
        matcher.channel("b", "Network City")
        matcher.channel("c", "Arts")
        matcher.programme(show("One", 0, "a"))
        matcher.programme(show("One", 0, "b"))
        val review = matcher.review()
        assertThat(review.automatic).isEmpty()
        assertThat(review.initial(listOf(station), 7)).isEmpty()
        assertThat(review.choices(station).map { it.guide }).containsExactly("b", "a", "c").inOrder()
        assertThat(review.choices(station, " COAST ").single().evidence.single().online.title).isEqualTo("One")
        assertThat(review.choices(station, "arts").single().evidence).isEmpty()
        assertThat(review.choices(station, "missing")).isEmpty()
    }

    @Test fun missingListingsStillAllowBrowsingAndKeepExistingLinksScopedToTheFeed() {
        val matcher = StationGuide.Matcher(emptyMap(), "Other")
        matcher.channel("manual", "Ridge")
        matcher.channel("", "Invalid")
        val review = matcher.review()
        assertThat(review.choices(station).single().name).isEqualTo("Ridge")
        val linked = station.copy(guide = StationGuide.Link(7, "manual"))
        assertThat(review.initial(listOf(linked), 7).getValue(42).guide).isEqualTo("manual")
        assertThat(review.initial(listOf(linked), 8)).isEmpty()
    }

    @Test fun tiedSchedulesFavourExistingNamesAndAvoidReusingAChannelSilently() {
        val shows = listOf(show("One", 0), show("Two", 600_000))
        val hd = station.copy(id = 43, name = "Ridge HD")
        val matcher = StationGuide.Matcher(mapOf(42L to shows, 43L to shows), "", now = 1)
        for (key in listOf("a", "b")) {
            matcher.channel(key, if (key == "a") "Ridge" else "Ridge HD")
            for (show in shows) matcher.programme(show.copy(epgChannelId = key))
            if (key == "a") assertThat(matcher.review().initial(listOf(station, hd), 7)).isEmpty()
        }
        val review = matcher.review()
        assertThat(review.choices(hd).first().name).isEqualTo("Ridge HD")
        assertThat(review.choices(hd.copy(name = "Unknown"), used = setOf("a")).first().guide).isEqualTo("b")
        assertThat(review.automatic).isEmpty()
    }

    @Test fun antennaRegionOverrideIsPerGuideAndAllIsDistinctFromDeviceDefault() {
        val settings = app.opentv.core.AppSettings.get(ApplicationProvider.getApplicationContext())
        assertThat(settings.antennaRegion(71)).isNull()
        settings.setAntennaRegion(71, "Local")
        assertThat(settings.antennaRegion(71)).isEqualTo("Local")
        assertThat(settings.antennaRegion(72)).isNull()
        settings.setAntennaRegion(71, "")
        assertThat(settings.antennaRegion(71)).isEmpty()
    }

    @Test fun matchingRequiresDistinctShowsTimesAndOneRegionalWinner() {
        val local = listOf(show("One!", 0), show("One!", 600_000), show("Two", 1200_000))
        val schedules = mapOf(12L to local, 13L to local.take(2))
        val all = StationGuide.Matcher(schedules, "")
        val city = StationGuide.Matcher(schedules, "City", now = 700_000L)
        for (matcher in listOf(all, city)) {
            for (key in listOf("a", "b")) {
                matcher.channel(key, if (key == "a") "Network City" else "Network Coast")
                matcher.programme(show("one", 0, key))
                matcher.programme(show("ONE", 600_000, key))
                matcher.programme(show("Two", 1700_000, key))
                if (key == "a") assertThat(matcher.results()).isEmpty()
                matcher.programme(show("Two", 1300_000, key))
            }
        }
        assertThat(all.results()).isEmpty()
        val result = city.results()
        assertThat(result.keys).containsExactly(12L)
        val match = result.getValue(12L)
        assertThat(match.guide).isEqualTo("a")
        assertThat(match.name).isEqualTo("Network City")
        assertThat(match.evidence.map { it.broadcast.title }).containsExactly("One!", "Two").inOrder()
        assertThat(match.evidence.map { it.online.title }).containsExactly("ONE", "Two").inOrder()
        assertThat(match.evidence.first().broadcast.start).isEqualTo(600_000L)
        assertThat(match.evidence.last().broadcast.start).isEqualTo(1_200_000L)
        assertThat(match.evidence.last().online.start).isEqualTo(1_300_000L)
        assertThat(match.evidence.last().online.end).isEqualTo(1_900_000L)
    }

    @Test fun onlyConfirmedStationsUseOnlineGapsAndBroadcastWins() {
        val local = listOf(show("On air", 0, "dvb:${station.key}"))
        val optIn = station.copy(guide = StationGuide.Link(1, "channel.a"))
        val remote = listOf(show("Overlap", 300_000), show("Later", 600_000))
        val guides = mapOf(optIn.guide!! to remote)
        fun merge(s: TerrestrialChannel, guide: Map<StationGuide.Link, List<Programme>>) =
            StationGuide.merge(listOf(s), local, guide, 0)
        assertThat(merge(station, guides)).isEqualTo(local)
        assertThat(merge(optIn, emptyMap())).isEqualTo(local)
        val result = merge(optIn, guides)
        assertThat(result.map { it.title }).containsExactly("On air", "Later").inOrder()
        assertThat(result.last().epgChannelId).isEqualTo(local.single().epgChannelId)
        val fromDisk = StationMap.parse(StationMap.encode(listOf(optIn, station.copy(id = 43, number = "5"))))
        assertThat(fromDisk.map { it.guide }).containsExactly(optIn.guide, null).inOrder()
    }

    @Test fun legacyCountryLinksRetainLabelsWithoutAdoptingAnUnrelatedFeed() {
        val old = mapDocument.replace("Seven HD", """Seven HD","guide":"AU/Seven.au""")
        val row = StationMap.parse(old).last()
        assertThat(row.name).isEqualTo("Seven HD")
        assertThat(row.number).isEqualTo("70")
        assertThat(row.guide).isNull()
    }

    @Test fun prefersSavedThenRegionalEnabledFeedsOnly() {
        val custom = EpgFeed(id = 7, name = "Local", url = "https://example.test/local.xml")
        val builtIn = EpgFeed(id = 9, name = "Australia — epgshare01", builtIn = true)
        val feeds = listOf(custom, builtIn)
        assertThat(StationGuide.preferred(feeds, null, "AU")).isEqualTo(builtIn)
        assertThat(StationGuide.preferred(feeds, 7, "AU")).isEqualTo(custom)
        assertThat(StationGuide.preferred(listOf(custom.copy(enabled = false)), 7, "AU")).isNull()
    }

    @Test fun selectedGuideOwnsMatchesAndGapFillingEvenWithSharedXmltvIds() = checkDb { db ->
        val feeds = db.epgFeeds()
        val a = feeds.insert(EpgFeed(name = "National", builtIn = true))
        val b = feeds.insert(EpgFeed(name = "City", url = "https://example.test/area.xml"))
        val local = listOf(show("First", 0), show("Second", 600_000))
        for (feed in listOf(a, b)) {
            db.epgAliases().upsertAll(listOf(EpgChannelAlias(feed, "same", "Station $feed", "station")))
            val rows = local + show("Later $feed", 1200_000)
            db.programmes().upsertAll(rows.map { it.copy(feedId = feed, epgChannelId = "same") })
        }
        suspend fun matches(feed: Long) = StationGuide.compare(db, feed, "", mapOf(42L to local), emptyMap(), 1)
        assertThat(matches(a)[42L]?.name).isEqualTo("Station $a")
        assertThat(matches(b)[42L]?.name).isEqualTo("Station $b")
        val selected = station.copy(guide = StationGuide.Link(b, "same"))
        suspend fun future() = StationGuide.supplement(db, listOf(selected), emptyList(), 1200_000, emptyMap())
        val later = future().single()
        assertThat(later.title).isEqualTo("Later $b")
        assertThat(later.id).isEqualTo(0L)
        assertThat(later.feedId).isEqualTo(ANTENNA_ID)
        Antenna.replace(db, listOf(selected), listOf(later), "Antenna")
        assertThat(db.programmes().countForFeed(b)).isEqualTo(3)
        feeds.setEnabled(b, false)
        assertThat(matches(b)).isEmpty()
        assertThat(future()).isEmpty()
        feeds.setEnabled(b, true)
        assertThat(future().single().title).isEqualTo("Later $b")
        feeds.delete(b)
        assertThat(future()).isEmpty()
        assertThat(matches(a)).isNotEmpty()
    }
}
