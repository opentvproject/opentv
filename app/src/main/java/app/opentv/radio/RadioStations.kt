/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import androidx.compose.runtime.Immutable
import app.opentv.core.AppSettings
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.StreamKind
import app.opentv.data.model.shownName
import app.opentv.data.parser.ChannelNameNormalizer
import app.opentv.data.repo.CatalogRepository
import app.opentv.data.repo.HiddenLanguages
import app.opentv.data.repo.LanguageFilter
import app.opentv.data.repo.ViewerRules
import app.opentv.data.repo.inFavouriteOrder
import app.opentv.data.repo.liveGroupKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

/** One station as it is listed: every copy of it the providers have, the one that plays first. */
@Immutable
data class RadioStation(val copies: List<Channel>, private val rawName: Boolean = false) {
    val channel: Channel get() = copies.first()
    val id: Long get() = channel.id
    val name: String get() = channel.shownName(rawName)
    val logoUrl: String? get() = channel.logoUrl ?: copies.firstNotNullOfOrNull { it.logoUrl }
    val favourite: Boolean get() = copies.any { it.favourite }

    /** The guide ids worth trying, in the order the guide itself tries them. */
    val guideIds: List<String> get() = copies.flatMap { it.epgCandidates }.distinct()
}

/** A heading and the stations under it. Only [Kind.CATEGORY] has a [title] of its own. */
@Immutable
data class RadioSection(val kind: Kind, val key: String, val title: String, val stations: List<RadioStation>) {
    enum class Kind { FAVOURITES, CATEGORY, UNFILED }
}

/** Every station the viewer may see, as the Radio page shows them. */
@Immutable
data class RadioList(val sections: List<RadioSection>) {
    val isEmpty: Boolean get() = sections.isEmpty()

    private val byCopy: Map<Long, RadioStation> by lazy {
        HashMap<Long, RadioStation>().also { map ->
            for (section in sections) for (station in section.stations) for (copy in station.copies) map[copy.id] = station
        }
    }

    /** The station that [channelId] is a copy of. */
    fun stationOf(channelId: Long): RadioStation? = byCopy[channelId]

    /** The stations among [channelIds], in that order: what "next" means in a list that also has television. */
    fun among(channelIds: Collection<Long>): List<RadioStation> =
        channelIds.mapNotNull(byCopy::get).distinctBy { it.id }

    /** The stations filed with [channelId]: what "next" means for one that was opened on its own. */
    fun neighboursOf(channelId: Long): List<RadioStation> {
        val station = stationOf(channelId) ?: return emptyList()
        val filedIn = sections.filter { station in it.stations }
        return (filedIn.find { it.kind != RadioSection.Kind.FAVOURITES } ?: filedIn.first()).stations
    }

    companion object {
        val EMPTY = RadioList(emptyList())

        /**
         * @param channels the stations, in the providers' order.
         * @param categories the live categories, in the providers' order.
         * @param merged whether copies of a station make one row and categories that differ only in
         *   quality one heading, as they do in Live TV.
         */
        fun of(
            channels: List<Channel>,
            categories: List<Category>,
            rules: ViewerRules,
            merged: Boolean,
            favouriteOrder: List<Long> = emptyList(),
            categoryOrder: List<String> = emptyList(),
            languages: HiddenLanguages? = null,
        ): RadioList {
            fun isHidden(channel: Channel) = languages?.hides(channel) == true
            val open = channels.filter(rules.over(categories)::shows)
            // One in a hidden language is still among the favourites, but not in its category.
            val starred = open.filter { it.favourite }.let { all -> if (merged && languages != null) LanguageFilter.favourites(all, languages) else all }
                .mapTo(HashSet()) { it.id }
            val shown = open.filter { it.id in starred || !isHidden(it) }
            if (shown.isEmpty()) return EMPTY
            val stations = if (merged) {
                shown.groupBy { it.groupKey.ifEmpty { "#${it.id}" } }.values
                    .map { copies -> RadioStation(copies.sortedByDescending { it.qualityRank }) }
            } else {
                shown.map { RadioStation(listOf(it), rawName = true) }
            }

            class Heading(val title: String, val orderKey: String) {
                val stations = ArrayList<RadioStation>()
            }
            val headings = LinkedHashMap<String, Heading>()
            val headingOf = HashMap<String, Heading>()
            for (category in categories) {
                if (category.kind != StreamKind.LIVE) continue
                val own = AppSettings.categoryKey(category.sourceId, category.id)
                headingOf[own] = if (merged) {
                    val group = liveGroupKey(category)
                    headings.getOrPut(group) { Heading(ChannelNameNormalizer.normalize(category.name).baseName, group) }
                } else {
                    headings.getOrPut(own) { Heading(category.name, category.id) }
                }
            }
            val unfiled = Heading("", "")
            for (station in stations) {
                // Filed under every category that has a copy of it, once in each.
                for (copy in station.copies) {
                    if (isHidden(copy)) continue
                    val heading = headingOf[AppSettings.categoryKey(copy.sourceId, copy.categoryId)] ?: unfiled
                    if (heading.stations.lastOrNull() !== station) heading.stations += station
                }
            }

            val byCopy = HashMap<Long, RadioStation>()
            for (station in stations) for (copy in station.copies) byCopy[copy.id] = station
            val favourites = shown.filter { it.favourite }.inFavouriteOrder(favouriteOrder)
                .mapNotNull { byCopy[it.id] }.distinctBy { it.id }
            val place = categoryOrder.withIndex().associate { it.value to it.index }

            return RadioList(
                buildList {
                    if (favourites.isNotEmpty()) add(RadioSection(RadioSection.Kind.FAVOURITES, "favourites", "", favourites))
                    headings.entries.filter { it.value.stations.isNotEmpty() }
                        .sortedBy { place[it.value.orderKey] ?: Int.MAX_VALUE }
                        .forEach { (key, heading) ->
                            add(RadioSection(RadioSection.Kind.CATEGORY, "category:$key", heading.title, heading.stations))
                        }
                    if (unfiled.stations.isNotEmpty()) add(RadioSection(RadioSection.Kind.UNFILED, "unfiled", "", unfiled.stations))
                },
            )
        }
    }
}

/**
 * The stations, kept up to date while anything is looking at them. One for the whole app: the tab bar
 * asks whether there are any, the page lists them and the player steps through them.
 */
class RadioStations(catalog: CatalogRepository, settings: AppSettings, scope: CoroutineScope) {

    /** Null until the database has been read once, so that "none" is never mistaken for "not yet". */
    val list: StateFlow<RadioList?> =
        observe(catalog, settings).stateIn(scope, SharingStarted.WhileSubscribed(STOP_AFTER_MILLIS), null)

    companion object {
        private const val STOP_AFTER_MILLIS = 5_000L

        /** Stations are part of Live TV: with that section switched off there are none. */
        @OptIn(ExperimentalCoroutinesApi::class)
        internal fun observe(catalog: CatalogRepository, settings: AppSettings): Flow<RadioList> =
            settings.liveEnabled.flatMapLatest { on ->
                if (!on) return@flatMapLatest flowOf(RadioList.EMPTY)
                combine(
                    catalog.observeRadioStations(),
                    catalog.observeCategories(StreamKind.LIVE),
                    ViewerRules.observe(settings),
                    settings.playlistMode,
                    combine(settings.favouriteOrder, settings.liveCategoryOrder, catalog.observeHiddenLanguages(StreamKind.LIVE), ::Triple),
                ) { channels, categories, rules, mode, (favouriteOrder, categoryOrder, languages) ->
                    RadioList.of(
                        channels, categories, rules,
                        merged = mode == AppSettings.PlaylistMode.MERGED,
                        favouriteOrder = favouriteOrder,
                        categoryOrder = categoryOrder,
                        languages = languages,
                    )
                }
            }.conflate().flowOn(Dispatchers.Default)
    }
}
