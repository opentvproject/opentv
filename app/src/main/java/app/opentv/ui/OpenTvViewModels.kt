/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import app.opentv.data.antenna.ANTENNA_ID
import app.opentv.data.antenna.Antenna
import androidx.annotation.VisibleForTesting
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.repo.VodFailure
import app.opentv.data.repo.describeVodFailure
import app.opentv.data.repo.CategoryLocks
import app.opentv.data.model.Addon
import app.opentv.data.model.AddonKind
import app.opentv.data.model.AddonTypes
import app.opentv.data.model.AddonVideo
import app.opentv.data.model.Category
import app.opentv.data.repo.moveFavouriteIds
import app.opentv.data.model.Channel
import app.opentv.data.model.shownName
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.LiveStreamFormat
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Profile
import app.opentv.data.model.Programme
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StremioStream
import app.opentv.data.model.StreamKind
import app.opentv.data.model.catchupCovers
import app.opentv.data.parser.LanguageDetector
import app.opentv.data.parser.displayTitle
import app.opentv.data.repo.Addons
import app.opentv.data.repo.CatalogRepository
import app.opentv.data.repo.GuideUpdates
import app.opentv.data.work.SyncWorker
import app.opentv.data.repo.GenreGroup
import app.opentv.data.repo.MovieVariantGroup
import app.opentv.data.repo.PersonTitle
import app.opentv.data.repo.distinctByQuality
import app.opentv.data.repo.isVodCategoryHidden
import app.opentv.R
import app.opentv.ui.channels.GuideLoadWindow
import app.opentv.ui.vod.CarryOn
import app.opentv.ui.vod.VodChoices
import app.opentv.ui.vod.carryOn
import app.opentv.pairing.ManagerServer
import app.opentv.recording.Nas
import app.opentv.sync.NasSync
import app.opentv.sync.SyncBundle
import app.opentv.sync.SyncClient
import androidx.annotation.StringRes
import app.opentv.backup.BackupManager
import app.opentv.backup.BackupException
import app.opentv.backup.BackupCodec
import app.opentv.sync.SyncFailure
import app.opentv.sync.SharingDevices
import app.opentv.sync.SharingDevice
import app.opentv.sync.DeviceCopy
import app.opentv.sync.SyncEngine
import app.opentv.sync.SyncServer
import kotlinx.serialization.json.Json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import android.util.Log
import app.opentv.core.StatusBus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * View models for the whole app.
 *
 * Grouped in one file on purpose: they are small, they share the same dependency graph, and
 * a contributor tracking down "where does the channel list come from" finds it in one place.
 */

class SourcesViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)

    data class UiState(
        val sources: List<Source> = emptyList(),
        /**
         * False until the saved sources have been read from the database once. Distinguishing
         * "no sources yet loaded" from "loaded, and there are none" is what stops a returning
         * user being sent to the setup screen — and asked for their provider again — during the
         * brief moment before the database responds on a cold launch.
         */
        val loaded: Boolean = false,
        /** False when everything comes from media servers that have no channels. */
        val hasLiveTv: Boolean = true,
        val hasAntenna: Boolean = false,
        val testing: Boolean = false,
        val testResult: String? = null,
        val testError: String? = null,
        val syncing: Boolean = false,
        val syncMessage: String? = null,
        /** The last provider added or changed could not be saved, or nothing could be loaded from it. */
        val saveFailed: Boolean = false,
        /** Why the last load brought no channels, for the page that stays empty because of it. */
        val loadError: String? = null,
    )

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    /** Ids of the media servers that no longer accept their saved login. */
    val signedOutServers: StateFlow<Set<Long>> = graph.mediaServers.signedOut

    init {
        viewModelScope.launch {
            combine(
                graph.sourceRepository.observeAll(),
                graph.sourceRepository.observeHasLiveTv(),
                graph.catalogRepository.observeCategories(StreamKind.LIVE)
                    .map { groups -> groups.any { it.sourceId == ANTENNA_ID } }.distinctUntilChanged(),
            ) { sources, live, antenna -> Triple(sources, live, antenna) }
                .collect { (sources, live, antenna) ->
                    _ui.value = _ui.value.copy(sources = sources, loaded = true, hasLiveTv = live, hasAntenna = antenna)
                }
        }
    }

    /** A provider that has just been added, with [films] for a media server that has no channels. */
    data class Added(val sourceId: Long, val films: Boolean)

    private val _added = MutableStateFlow<Added?>(null)

    /** What the user now wants to see, until the main screen has shown it: see [addedIsShown]. */
    val added: StateFlow<Added?> = _added.asStateFlow()

    fun addedIsShown() { _added.value = null }

    fun test(draft: Source) {
        viewModelScope.launch {
            _ui.value = _ui.value.copy(testing = true, testResult = null, testError = null)
            val result = graph.sourceRepository.test(draft)
            _ui.value = _ui.value.copy(
                testing = false,
                testResult = result.getOrNull(),
                testError = result.exceptionOrNull()?.message,
            )
        }
    }

    /**
     * Saves, then immediately pulls the catalogue so the user sees channels, not a spinner.
     * [onSaved] gets the provider's id as soon as there is one, whatever comes of the rest.
     * With [adding] the main screen then shows it; one that was only edited changes nothing there.
     */
    fun saveAndSync(draft: Source, adding: Boolean, onSaved: (Long) -> Unit = {}, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            _ui.value = _ui.value.copy(syncing = true, syncMessage = "Saving source…", saveFailed = false, loadError = null)
            val ready = try {
                graph.sourceRepository.prepared(draft)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.value = _ui.value.copy(syncing = false, syncMessage = e.message ?: "Could not save source.", saveFailed = true)
                onDone(false)
                return@launch
            }
            val id = graph.sourceRepository.save(ready)
            onSaved(id)
            val saved = graph.sourceRepository.byId(id)
            if (saved == null) {
                _ui.value = _ui.value.copy(syncing = false, syncMessage = "Could not save source.", saveFailed = true)
                onDone(false)
                return@launch
            }

            _ui.value = _ui.value.copy(syncMessage = "Loading channels…")
            val now = System.currentTimeMillis()
            // Load live channels first and get the user watching straight away. Movies, series and
            // the guide are what make a big provider take minutes — they load in the background so
            // "loading channels" is a few seconds, not a twenty-minute blank screen.
            val result = graph.catalogRepository.syncLive(saved, now)
            // Most media servers have no channels, and one that can't say so has films all the same.
            if (saved.kind.isMediaServer && (result as? CatalogRepository.SyncResult.Success)?.channelCount.let { it == null || it == 0 }) {
                _ui.value = _ui.value.copy(
                    syncing = false,
                    syncMessage = getApplication<Application>().getString(R.string.server_added, saved.name),
                )
                if (adding) _added.value = Added(id, films = true)
                onDone(true)
                return@launch
            }
            when (result) {
                is CatalogRepository.SyncResult.Failed -> {
                    _ui.value = _ui.value.copy(syncing = false, syncMessage = result.reason, saveFailed = true, loadError = result.reason)
                    onDone(false)
                    return@launch
                }
                is CatalogRepository.SyncResult.Success -> {
                    // Its channels are what a restored backup may have been waiting for.
                    runCatching { BackupManager.from(getApplication()).applyPending(now, films = false) }
                        .onFailure { Log.w("OpenTV", "Applying restored choices failed", it) }
                    _ui.value = _ui.value.copy(
                        syncing = false,
                        syncMessage = "Loaded ${result.channelCount} channels. The guide is " +
                            "loading in the background; Movies and Shows load when you open them.",
                    )
                    if (adding) _added.value = Added(id, films = false)
                    onDone(true)
                }
            }

            // Background: the guide. Movies/series are pulled on demand from their own tabs, so
            // nothing the user hasn't asked for ever blocks the channels they can already watch.
            runCatching {
                val summary = StatusBus.during("Building the TV guide…") {
                    graph.guideUpdates.updateAll(now)
                }
                _ui.value = _ui.value.copy(
                    syncMessage = when {
                        summary.channelsMatched > 0 ->
                            "Guide ready — matched ${summary.channelsMatched} of " +
                                "${summary.channelsTotal} channels."
                        else ->
                            "Channels ready. No guide data matched yet — add a free guide " +
                                "under Guide settings."
                    },
                )
            }.onFailure { Log.w("OpenTV", "Background VOD/guide load failed", it) }
        }
    }

    fun delete(source: Source) {
        viewModelScope.launch { graph.catalogRepository.deleteSource(source.id) }
    }

    /**
     * Change an Xtream source's live-stream container. The repository rewrites the source's live
     * channel URLs in place, so the switch takes effect without a re-sync; the observed source list
     * then re-emits with the new [Source.liveFormat]. A no-op for M3U sources and unchanged values.
     */
    /**
     * Switches a provider off or on without losing it. Turning it back on refreshes it, since its
     * catalogue may have gone stale while it was off — what's on disk shows straight away meanwhile.
     */
    fun setEnabled(source: Source, enabled: Boolean) {
        if (source.enabled == enabled) return
        viewModelScope.launch {
            graph.catalogRepository.setSourceEnabled(source.id, enabled)
            if (enabled) SyncWorker.refreshNow(getApplication())
        }
    }

    /** Per-provider channels / movies / series. Anything newly turned on is fetched straight away. */
    fun setContent(source: Source, live: Boolean, movies: Boolean, series: Boolean) {
        viewModelScope.launch {
            graph.catalogRepository.setSourceContent(source.id, live, movies, series)
            val added = (live && !source.syncLive) || (movies && !source.syncMovies) ||
                (series && !source.syncSeries)
            if (added && source.enabled) SyncWorker.refreshNow(getApplication())
        }
    }

    fun setLiveFormat(source: Source, format: LiveStreamFormat) {
        if (source.kind != SourceKind.XTREAM || source.liveFormat == format) return
        viewModelScope.launch { graph.catalogRepository.setLiveFormat(source.id, format) }
    }

    fun refreshAll() {
        viewModelScope.launch {
            _ui.value = _ui.value.copy(syncing = true, syncMessage = "Refreshing…")
            val now = System.currentTimeMillis()
            var channels = Antenna.refresh(getApplication(), graph.database).orEmpty().size
            var problems = 0
            var loadError: String? = null
            for (source in graph.sourceRepository.enabled()) {
                when (val result = graph.catalogRepository.sync(source, now)) {
                    is CatalogRepository.SyncResult.Success -> channels += result.channelCount
                    is CatalogRepository.SyncResult.Failed -> {
                        problems++
                        loadError = loadError ?: result.reason
                    }
                }
            }
            val summary = graph.guideUpdates.updateAll(now, force = true)
            problems += summary.feedsFailed
            _ui.value = _ui.value.copy(
                syncing = false,
                loadError = loadError,
                syncMessage = if (problems == 0) {
                    "Refreshed $channels channels, guide matched " +
                        "${summary.channelsMatched} of ${summary.channelsTotal}."
                } else {
                    "Refreshed $channels channels, $problems problem(s) — see Guide settings."
                },
            )
        }
    }

    fun blankDraft() = Source(name = "", kind = SourceKind.XTREAM, url = "")
}

class ChannelsViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)
    private val settings = graph.settings

    /** null = All. Exposed so the sidebar can highlight the active entry. */
    val selectedCategory = MutableStateFlow<String?>(null)
    val favouritesOnly = MutableStateFlow(false)
    /** Provider filter for the live guide. null = every source. Only surfaced when there's >1 source. */
    val selectedSource = MutableStateFlow<Long?>(null)
    private val query = MutableStateFlow("")
    private val nowTick = MutableStateFlow(System.currentTimeMillis())

    /**
     * One rail entry = one *logical* category.
     *
     * Providers split categories by codec — 'UK| GENERAL HD/RAW' and 'UK| GENERAL hevc'
     * are the same shelf twice. Fold them by normalised name, show the clean label, and
     * filter across every underlying id at once. This is the on-device version of what
     * Viewella did on a server it had to pay for.
     */
    data class CategoryGroup(
        val key: String,
        val label: String,
        /** The providers' numbers for the categories folded in: for the database only, as two providers can share one. */
        val ids: List<String>,
        /** [AppSettings.categoryKey] of every provider category folded in: what is in it, and what switching off uses. */
        val categoryKeys: List<String> = emptyList(),
        /** What the viewer's saved order calls it. */
        val orderKey: String = key,
        /** What an order saved by 0.15.8 or before may call it instead. */
        val formerOrderKey: String = orderKey,
    )

    /**
     * The guide's category groups, minus every category the user switched off. Cold, so start-up
     * can tell "categories not read yet" apart from "there are none" (see [pickFirstCategory]).
     */
    private val categoryGroupsFlow =
        combine(
            graph.catalogRepository.observeCategories(StreamKind.LIVE),
            selectedSource,
            settings.playlistMode,
            settings.offCategories,
            settings.liveCategoryOrder,
        ) { raw, sourceId, mode, off, order ->
            // Scope the category rail to the chosen provider, so a second playlist's categories show
            // on their own (cardiodoc's "keep sources separate"); null folds across every provider.
            val scoped = raw.filter {
                (sourceId == null || it.sourceId == sourceId) &&
                    AppSettings.categoryKey(it.sourceId, it.id) !in off
            }
            sortLiveCategories(liveCategoryGroups(scoped, mode), order)
        }.flowOn(Dispatchers.Default)

    val categoryGroups: StateFlow<List<CategoryGroup>> =
        categoryGroupsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The switched-off categories, for the channel managers to show and toggle. */
    val offCategories: StateFlow<Set<String>> = settings.offCategories
    val lockedChannels: StateFlow<Set<String>> = settings.lockedChannels
    val pinIsSet: StateFlow<Boolean> = settings.pinIsSet
    fun verifyPin(pin: String): Boolean = settings.verifyPin(pin)
    fun setPin(pin: String) = settings.setPin(pin)

    /** Switch a whole (logical) category off — its channels vanish from the guide — or back on. */
    fun setCategoryOff(group: CategoryGroup, off: Boolean) {
        if (off && !favouritesOnly.value && selectedCategory.value == group.key) {
            // Don't leave the guide sitting on a category that just disappeared: move to the next one.
            val visible = visibleCategoryGroups.value
            val index = visible.indexOfFirst { it.key == group.key }
            selectedCategory.value = (visible.getOrNull(index + 1) ?: visible.getOrNull(index - 1))?.key
        }
        settings.setCategoriesOff(group.categoryKeys, off)
        // Switched back on: its channels were skipped by sync while it was off, so fetch them now.
        if (!off) viewModelScope.launch { graph.catalogRepository.resyncSourcesOf(group.categoryKeys) }
    }

    /** One raw provider category, as the bulk "Manage categories" dialog lists it. */
    data class LiveCategoryOption(val key: String, val label: String, val count: Int)

    /**
     * Every live provider category that holds channels on an enabled source, scoped to the manager's
     * provider filter like the rail. Suspends for the channel counts, so the dialog loads it once.
     */
    suspend fun liveCategoryOptions(): List<LiveCategoryOption> {
        val catalog = graph.catalogRepository
        val sourceIds = catalog.enabledSources().map { it.id }.toSet() + ANTENNA_ID
        val source = managerSelectedSource.value
        val counts = catalog.categoryChannelCounts().associate { (it.sourceId to it.categoryId) to it.count }
        val off = settings.offCategories.value
        return catalog.liveCategories()
            .filter { it.sourceId in sourceIds && (source == null || it.sourceId == source) }
            .mapNotNull { category ->
                val key = AppSettings.categoryKey(category.sourceId, category.id)
                val count = counts[category.sourceId to category.id] ?: 0
                // A switched-off category can have no stored channel left, yet must stay listed so it can be
                // switched back on. An empty category that is on has nothing to switch, so it stays out.
                if (count == 0 && key !in off) return@mapNotNull null
                LiveCategoryOption(key, category.name, count)
            }
    }

    /** The bulk dialog's Save: [enabled] keys stay on and every other listed category switches off. */
    fun setCategoriesEnabled(options: List<LiveCategoryOption>, enabled: Set<String>) {
        val (on, off) = options.partition { it.key in enabled }
        // Only categories going from off to on need their channels fetched. Read before saving, since
        // saving changes the set. Saving with nothing switched on must not start a download.
        val wasOff = settings.offCategories.value
        val switchedOn = on.map { it.key }.filter { it in wasOff }
        settings.setCategoriesOff(off.map { it.key }, true)
        settings.setCategoriesOff(on.map { it.key }, false)
        if (switchedOn.isNotEmpty()) viewModelScope.launch { graph.catalogRepository.resyncSourcesOf(switchedOn) }
    }

    /** The keys of the [categoryGroups] that are behind the PIN as a whole, whether or not this session shows them. */
    val lockedCategories: StateFlow<Set<String>> =
        combine(
            categoryGroups,
            graph.catalogRepository.observeCategories(StreamKind.LIVE),
            settings.hiddenCategories,
            settings.playlistMode,
        ) { groups, live, stored, mode ->
            val locks = CategoryLocks.of(stored, mode)
            val held = live.filter(locks::holds).mapTo(HashSet<String>()) { AppSettings.categoryKey(it.sourceId, it.id) }
            groups.filter { held.containsAll(it.categoryKeys) }.mapTo(HashSet<String>()) { it.key }
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Hides a whole (logical) category behind the PIN, or shows it again. */
    fun setCategoryLocked(group: CategoryGroup, locked: Boolean) {
        viewModelScope.launch {
            val live = graph.catalogRepository.everyLiveCategory()
            val members = live.filter { AppSettings.categoryKey(it.sourceId, it.id) in group.categoryKeys }
            val locks = CategoryLocks.of(settings.hiddenCategories.value, settings.playlistMode.value)
            settings.setHiddenCategories(if (locked) locks.with(members, live) else locks.without(members, live))
        }
    }

    /**
     * The rail's view of categories: those hidden behind the PIN drop out until the session is
     * unlocked, and those without a channel to show until they have one. Providers list plenty of
     * them: for events that come and go, or as mere headings.
     */
    private val visibleCategoryGroupsFlow =
        combine(
            categoryGroupsFlow,
            graph.catalogRepository.observeVisible(),
            graph.catalogRepository.observeFilledCategories(),
        ) { groups, visible, filled ->
            groups.filter { group -> group.categoryKeys.any { it in filled && it !in visible.closedCategories } }
        }

    // The rail and the opening selection need the same category and channel queries.
    // Share the first real result, keeping "not read yet" distinct from an empty list.
    private val railGroups = visibleCategoryGroupsFlow.shareIn(
        viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1,
    )

    val visibleCategoryGroups: StateFlow<List<CategoryGroup>> =
        railGroups.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * True while the guide is still deciding what to open on. Nothing is loaded meanwhile — the
     * old behaviour of building "All channels" (every channel against the whole EPG window) at
     * start-up was the slowest thing the app did, and nobody needs all 20k rows to start watching.
     */
    private val startupPending = MutableStateFlow(true)
    private var pickJob: kotlinx.coroutines.Job? = null

    /**
     * On launch, prefer the visible group of the last channel, then the first group. Waits until channels are on disk (a fresh
     * install's first sync writes the categories a while before them); a catalogue with channels but
     * no categories at all (some M3U files) falls back to All.
     */
    private fun pickFirstCategory(appStart: Boolean = false, vararg preferredChannels: Long) {
        startupPending.value = true
        pickJob?.cancel()
        pickJob = viewModelScope.launch {
            // "Open Live TV on Favourites": only when the app starts, and only with favourites to show.
            if (appStart && settings.startOnFavourites.value) {
                if (graph.catalogRepository.listedFavourites().isNotEmpty()) {
                    if (startupPending.value) {
                        selectedCategory.value = null
                        favouritesOnly.value = true
                        startupPending.value = false
                    }
                    return@launch
                }
            }
            val hasChannels = graph.catalogRepository.observeHasChannels(selectedSource.value)
            // After a provider change the rail may still show the previous provider's groups.
            val candidates = if (appStart) railGroups else visibleCategoryGroupsFlow
            val groups = combine(candidates, hasChannels) { groups, any -> groups to any }
                .first { (groups, any) -> groups.isNotEmpty() || any }.first
                // These are separate queries, answered one after the other. Before the channels are taken
                // for having no categories at all, the one about the categories is asked again.
                .ifEmpty { visibleCategoryGroupsFlow.first() }
            // A category ID alone can name different groups on different providers.
            // Never reveal an unavailable group or override an explicit Favourites launch.
            val preferred = preferredChannels.filter { it > 0L }.distinct().firstNotNullOfOrNull { id ->
                graph.catalogRepository.channel(id)?.let { channel ->
                    val key = AppSettings.categoryKey(channel.sourceId, channel.categoryId)
                    groups.firstOrNull { key in it.categoryKeys }
                        ?.takeIf { graph.catalogRepository.mayList(id) }
                }
            }
            if (startupPending.value) {
                selectedCategory.value = (preferred ?: groups.firstOrNull())?.key
                favouritesOnly.value = false
                startupPending.value = false
            }
        }
    }

    // The entry it was chosen by comes first: what is on may be a copy out of another category.
    init { pickFirstCategory(appStart = true, settings.lastChosenId, settings.lastChannelId) }

    /**
     * One row on screen = one *logical* channel.
     *
     * [primary] is the best-quality variant and what plays on click; [variants] is every
     * quality of the same channel, for the in-player switch. In merged mode `UK| BBC ONE SD/HD/FHD/RAW`
     * is one row, not four; in original playlist mode each channel is kept as its own row.
     */
    @androidx.compose.runtime.Immutable
    data class Row(
        val primary: Channel,
        val variants: List<Channel>,
        val now: Programme?,
        val next: Programme?,
        /** Every programme for this channel inside the guide window, start-ordered. */
        val programmes: List<Programme>,
        val rawName: Boolean = false,
    ) {
        val key: Any get() = if (primary.groupKey.isEmpty() || variants.size <= 1) primary.id else primary.groupKey
        val shownTitle: String get() = primary.shownName(rawName)
        val shownName: String get() = shownTitle

        fun withProgrammesOf(other: Row) = copy(now = other.now, next = other.next, programmes = other.programmes)
    }

    /**
     * The guide's left edge: the current half-hour, rounded down. Programme block positions
     * are measured from here. Recomputed on each tick so the grid drifts with real time.
     */
    /** Which day the guide is browsing: 0 = today, 1 = tomorrow… so it pages forward like Sky Q. */
    private val _guideDayOffset = MutableStateFlow(0)
    val guideDayOffset: StateFlow<Int> = _guideDayOffset.asStateFlow()

    /**
     * Page the guide a day forward/back — clamped to yesterday…+[GUIDE_MAX_DAYS] — or jump
     * back to now.
     *
     * Yesterday is reachable because that is where the past is: the guide window starts at
     * the current half-hour, so a programme that has already aired is not on today's page.
     */
    fun nudgeGuideDay(delta: Int) {
        _guideDayOffset.value = (_guideDayOffset.value + delta).coerceIn(-1, GUIDE_MAX_DAYS)
    }

    fun guideToNow() { _guideDayOffset.value = 0 }

    val windowStartMillis: StateFlow<Long> =
        combine(nowTick.map { it - it % HALF_HOUR_MILLIS }, _guideDayOffset) { base, day ->
            // Today tracks the current half-hour so live is always on screen; any other day
            // starts at that day's local midnight, so the whole day's schedule is browsable —
            // which is how yesterday's programmes, and the catch-up they offer, are reached.
            if (day == 0) base else startOfLocalDay(base, day)
        }.stateIn(
            viewModelScope, SharingStarted.WhileSubscribed(5_000),
            System.currentTimeMillis().let { it - it % HALF_HOUR_MILLIS },
        )

    /**
     * The local midnight of the day [dayOffset] days away from [millis].
     *
     * Calendar arithmetic rather than adding 24-hour chunks: a clock change in the night
     * would otherwise move the start of the day by an hour — which on a guide that is
     * drawn to the minute is a whole programme off.
     */
    private fun startOfLocalDay(millis: Long, dayOffset: Int): Long {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = millis
        if (dayOffset != 0) cal.add(java.util.Calendar.DAY_OF_YEAR, dayOffset)
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    /** What an entry of the rail stands for: see [CategoryGroup.ids] and [CategoryGroup.categoryKeys]. */
    private data class Chosen(val ids: List<String>, val categoryKeys: Set<String>) {
        fun holds(channel: Channel) = AppSettings.categoryKey(channel.sourceId, channel.categoryId) in categoryKeys
    }

    private fun List<CategoryGroup>.chosen(key: String): Chosen =
        firstOrNull { it.key == key }.let { Chosen(it?.ids.orEmpty(), it?.categoryKeys.orEmpty().toSet()) }

    private data class RowsKey(
        /** Still choosing the start-up category: load nothing yet. */
        val pending: Boolean,
        /** null = All; an empty one = a category that no longer exists (shows nothing, never "All"). */
        val category: Chosen?,
        val favs: Boolean,
        val query: String,
        /** Categories switched off or behind the PIN. */
        val closed: Set<String>,
        val playlistMode: AppSettings.PlaylistMode,
        val source: Long?,
    )

    private val _nothingHere = MutableStateFlow(false)

    /**
     * True once what is selected has been read and there is nothing in it. Empty [rows] alone can also
     * mean that they are still being read.
     */
    val nothingHere: StateFlow<Boolean> = _nothingHere.asStateFlow()

    /** Guards the start-up loading bar so it shows once, on the first build, not on every tap. */
    @Volatile
    private var guideBuilt = false

    /** The guide rows on screen, first..last, as the grid or list last reported them. */
    private val guideViewport = MutableStateFlow(0 to 0)

    /** The highlighted row's [Row.key]: always loaded, wherever the list has scrolled. */
    private val guidePinnedKey = MutableStateFlow<Any?>(null)

    /** The rows of the last guide that was read, those with programmes. */
    @Volatile private var rowsWithGuide: Map<Any, Row> = emptyMap()

    /** The grid/list reports which rows are on screen; a long list loads only those (see [GuideLoadWindow]). */
    fun setGuideViewport(firstVisible: Int, lastVisible: Int) {
        guideViewport.value = firstVisible to lastVisible
    }

    /** The row the info pane and channel menu describe, so its programmes stay loaded. */
    fun setGuidePinnedRow(key: Any?) {
        guidePinnedKey.value = key
    }

    /**
     * The guide's rows for whatever's selected.
     *
     * Speed comes from only ever reading what's on screen: the selected category's channels, then
     * the guide window for *just those channels' guide ids* (see [EpgRepository.observeWindowFor]).
     * The old pipeline read and grouped the whole catalogue's programme window — hundreds of
     * thousands of rows on a big provider — before anything could show, and again whenever an EPG
     * sync touched the table. A category is a few hundred channels, so a tap is now a small query.
     *
     * Memory is bounded the same way (0.15.2). The rows themselves are built once per channel list;
     * programmes are read and attached only for the rows [GuideLoadWindow] picks — all of them for a
     * category-sized list, the rows on screen plus a margin for "All channels" on a big provider —
     * so a guide sync re-reads a few hundred channels' programmes, never the whole day's guide.
     * Rows outside the loaded pages carry no programmes; they are off screen, and scrolling to them
     * loads them.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val rows: StateFlow<List<Row>> =
        combine(
            combine(selectedCategory, categoryGroups, startupPending) { category, groups, pending ->
                pending to category?.let { groups.chosen(it) }
            },
            favouritesOnly,
            query,
            graph.catalogRepository.observeVisible(),
            combine(settings.playlistMode, selectedSource) { mode, source -> mode to source },
        ) { (pending, category), favs, q, visible, (mode, source) ->
            RowsKey(pending, category, favs, q, visible.closedCategories, mode, source)
        }
            // Category lists re-emit on every sync; only rebuild when the selection really changed.
            .distinctUntilChanged()
            .flatMapLatest { key ->
                _nothingHere.value = false
                if (key.pending) return@flatMapLatest flowOf(emptyList())
                val channelFlow = when {
                    key.query.isNotBlank() -> graph.catalogRepository.searchChannels(key.query)
                    key.favs -> graph.catalogRepository.observeFavouriteChannels()
                    key.category != null ->
                        if (key.category.ids.isEmpty()) flowOf(emptyList())
                        else graph.catalogRepository.observeChannelsIn(key.category.ids)
                            .map { channels -> channels.filter(key.category::holds) }
                    else -> graph.catalogRepository.observeChannels(key.source)
                }
                channelFlow
                    .map { channels ->
                        // Scope to the chosen provider. The "All" branch already fetched only this
                        // source in SQL, so this is a no-op there; for favourites/search/category
                        // (which don't take a sourceId) it's what keeps a second playlist separate.
                        val scoped = if (key.source == null) channels else channels.filter { it.sourceId == key.source }
                        // Adult/hidden and switched-off categories drop out everywhere they could
                        // otherwise leak — All, search and favourites.
                        if (key.closed.isEmpty()) scoped
                        else scoped.filter { AppSettings.categoryKey(it.sourceId, it.categoryId) !in key.closed }
                    }
                    // A favourite toggle elsewhere re-emits the channel table; skip identical lists.
                    .distinctUntilChanged()
                    // Not for a category that isn't there (any more, or yet): the page goes on to another.
                    .onEach { _nothingHere.value = it.isEmpty() && key.category?.ids?.isEmpty() != true }
                    // A sync rewrites the channel table in bursts; only the latest list matters.
                    .conflate()
                    .map { visible ->
                        // Show the size-aware loading bar for the FIRST guide build only.
                        val firstBuild = !guideBuilt
                        if (firstBuild) StatusBus.set(sizeMessage(visible.size), 0f)
                        // The rows without programmes: grouped and ordered once per channel list,
                        // not again on every guide-table change.
                        buildRows(
                            channels = visible,
                            byEpgChannel = emptyMap(),
                            now = System.currentTimeMillis(),
                            reportProgress = firstBuild,
                            mergeChannels = (key.playlistMode == AppSettings.PlaylistMode.MERGED),
                            rawNames = (key.playlistMode == AppSettings.PlaylistMode.ORIGINAL),
                        )
                    }
                    .flatMapLatest { bare -> withGuide(bare) }
            }
            // Only the newest rows matter. Without this, flowOn's hand-off buffer queued up to 64
            // finished row lists behind a slow collector while a guide sync kept producing them;
            // conflate() fuses with flowOn into a one-slot hand-off.
            .conflate()
            // Building rows is list work; keep it off the main thread so the UI never stalls.
            .flowOn(Dispatchers.Default)
            // Once the first guide is on screen, clear the start-up bar — and never show it for a
            // plain category switch again.
            .onEach { if (!guideBuilt && !startupPending.value) { guideBuilt = true; StatusBus.set(null) } }
            // The last rows are kept while the guide is off screen (full-screen TV, a detail page),
            // so coming back shows the guide at once and focus can land on the channel just watched.
            // stateIn compares each new list with the last one (every row, every programme); on a
            // big provider that took over 5 s and froze the remote (ANR) when it ran on Main, so the
            // sharing coroutine runs on Default too. Compose reads the StateFlow from any thread.
            .stateIn(
                CoroutineScope(viewModelScope.coroutineContext + Dispatchers.Default),
                SharingStarted.WhileSubscribed(5_000),
                emptyList(),
            )

    /**
     * [bare] (rows with no programmes) with the guide window attached to the rows [GuideLoadWindow]
     * picks. Re-reads when the window moves on the half-hour, when the viewport crosses a page, when
     * the highlighted row leaves the loaded pages, and when the guide table changes.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun withGuide(bare: List<Row>): Flow<List<Row>> {
        if (bare.isEmpty()) return flowOf(bare)
        val load = if (bare.size <= GuideLoadWindow.FULL_LOAD_ROWS) {
            // For a fully loaded category neither scrolling nor focus can change the query.
            flowOf(GuideLoadWindow.load(0, 0, bare.size))
        } else {
            combine(guideViewport, guidePinnedKey) { (first, last), pinnedKey ->
                GuideLoadWindow.loadForKey(first, last, bare.size, pinnedKey) { bare[it].key }
            }.distinctUntilChanged()
        }
        // Not combined with the minute tick: "now" is captured per build, and the guide's live
        // progress bars advance off the screen's own clock. The window only moves on the half-hour,
        // which re-reads these rows' programmes.
        val enriched: Flow<List<Row>> = combine(windowStartMillis, load) { windowStart, rowsToLoad -> windowStart to rowsToLoad }
            .flatMapLatest { (windowStart, rowsToLoad) ->
                val indices = rowsToLoad.indices()
                val guideIds = LinkedHashSet<String>()
                indices.forEach { i -> bare[i].variants.forEach { guideIds.addAll(it.epgCandidates) } }
                graph.epgRepository.observeWindowFor(guideIds, windowStart, windowStart + GUIDE_LOOKAHEAD_MILLIS)
                    // An EPG sync invalidates the table once per batch it writes; a slow build only
                    // ever needs the newest read, never a queue of them.
                    .conflate()
                    .map { programmes ->
                        val byEpgChannel = programmes.groupBy { it.epgChannelId }
                        val now = System.currentTimeMillis()
                        // Rows outside the loaded pages stay as they are (no programmes): only the
                        // loaded ones are rebuilt, and the list itself is one array of references.
                        val out = ArrayList<Row>(bare)
                        val loaded = mutableMapOf<Any, Row>()
                        for (i in indices) {
                            val row = withProgrammes(bare[i], byEpgChannel, now)
                            out[i] = row
                            if (row.programmes.isNotEmpty()) loaded[row.key] = row
                        }
                        rowsWithGuide = loaded
                        out
                    }
            }
        return enriched.onStart { emit(reuseGuide(bare, rowsWithGuide)) }
    }

    // A star or refresh can change the row while leaving its listing intact. The same
    // merged name in two groups can also refer to different stations. Only carry a
    // listing across if the guide would try the same candidates in the same order.
    private fun reuseGuide(bare: List<Row>, loaded: Map<Any, Row>): List<Row> {
        if (loaded.isEmpty()) return bare
        var result: ArrayList<Row>? = null
        for ((index, row) in bare.withIndex()) {
            val previous = loaded[row.key] ?: continue
            if (row.variants.size != previous.variants.size) continue
            if (!row.variants.indices.all { i ->
                val a = row.variants[i]
                val b = previous.variants[i]
                a === b || a.epgCandidates == b.epgCandidates
            }) continue
            if (result == null) result = ArrayList(bare)
            result[index] = row.withProgrammesOf(previous)
        }
        return result ?: bare
    }

    /**
     * [row] with its guide: the programmes of the first of its variants' guide ids that has any.
     *
     * Walks every variant's guide-id candidates (override → provider → matched) and uses the first
     * that actually has programmes. An id that never lights up must not shadow a sibling variant
     * whose id does.
     */
    private fun withProgrammes(row: Row, byEpgChannel: Map<String, List<Programme>>, now: Long): Row {
        if (byEpgChannel.isEmpty()) return row
        val list = row.variants
            .flatMap { it.epgCandidates }
            .firstNotNullOfOrNull { id -> byEpgChannel[id] }
            ?.sortedBy { it.startUtcMillis }
            .orEmpty()
        if (list.isEmpty()) return row
        return row.copy(
            now = list.firstOrNull { it.isLiveAt(now) },
            next = list.firstOrNull { it.startUtcMillis > now },
            programmes = list,
        )
    }

    private fun buildRows(
        channels: List<Channel>,
        byEpgChannel: Map<String, List<Programme>>,
        now: Long,
        reportProgress: Boolean = false,
        mergeChannels: Boolean = true,
        rawNames: Boolean = false,
    ): List<Row> {
        // Quality-variant folding is pure list work; the programmes, when given, arrive already read
        // for just these channels and grouped by guide id.
        val groups = LinkedHashMap<Any, MutableList<Channel>>()
        for (channel in channels) {
            val key: Any = if (mergeChannels) {
                channel.groupKey.ifEmpty { channel.id }
            } else {
                channel.id
            }
            groups.getOrPut(key) { mutableListOf() } += channel
        }

        val total = groups.size.coerceAtLeast(1)
        var built = 0
        // A snapshot, deliberately: a row is rebuilt when the channel list changes, not every time
        // a test finishes. The player asks again at the moment of tuning, so a stale row still
        // opens the right copy.
        val picks = graph.diagnostics.picks.value
        return groups.values.map { group ->
            val variants = if (mergeChannels) {
                // Best quality first; among equals, the copy that tested strongest.
                group.sortWith(
                    compareByDescending<Channel> { it.qualityRank }
                        .thenByDescending { app.opentv.diagnostics.CopyPicker.sortWeight(picks[it.id]) },
                )
                // Only genuinely different qualities are switchable; identical-quality dupes
                // (same stream in two categories) collapse to one, so no false "2 qualities".
                distinctByQuality(group)
            } else {
                group
            }
            val primary = if (picks.isEmpty() || !mergeChannels) variants.first()
            else app.opentv.diagnostics.DiagnosticsRepository.preferredAmong(variants.first(), variants, picks)

            // Feed the progress bar as rows come together — this is the slow part on a big
            // provider, so it's what the percentage should actually track.
            if (reportProgress) {
                built++
                if (built % 400 == 0 || built == total) {
                    StatusBus.setProgress(built.toFloat() / total)
                }
            }

            withProgrammes(
                Row(primary = primary, variants = variants, now = null, next = null, programmes = emptyList(), rawName = rawNames),
                byEpgChannel,
                now,
            )
        }
    }

    /** A friendly, size-aware line for the load — a small provider gets a quick word, a huge one
     * gets a "bear with me". Used at start-up so the wait always says what it's doing. */
    private fun sizeMessage(count: Int): String = when {
        count <= 0 -> "Building the guide…"
        count < 2000 -> "Loading $count channels — a small one, this'll be quick."
        count < 8000 -> "Loading $count channels — a fair few, give me a moment…"
        else -> "Loading $count channels — a big one, bear with me, I'm on it…"
    }

    /**
     * The programmes this channel has already finished, newest first — the catch-up list.
     *
     * The guide grid starts at the current half-hour, so the past never reaches the screen
     * even though the rows are still in the table. They are exactly what the archive plays
     * back, and they are the difference between a catch-up feature and a dead button.
     *
     * Only what the provider still keeps is offered: a link to a recording it has thrown
     * away is a 404 waiting to happen.
     */
    suspend fun finishedProgrammes(row: Row, nowUtcMillis: Long, limit: Int = 12): List<Programme> =
        finishedProgrammes(row.primary, row.variants, nowUtcMillis, limit)

    /**
     * The same list, for a channel the caller already has: the player knows the channel it
     * is showing and does not have a [Row] to hand.
     */
    suspend fun finishedProgrammes(
        channel: Channel,
        variants: List<Channel>,
        nowUtcMillis: Long,
        limit: Int = 12,
    ): List<Programme> {
        if (!channel.tvArchive) return emptyList()
        val past = graph.epgRepository.finished(
            epgChannelIds = (listOf(channel) + variants).flatMap { it.epgCandidates }.distinct(),
            nowUtcMillis = nowUtcMillis,
            limit = limit,
        )
        return past.filter { channel.catchupCovers(it.startUtcMillis, nowUtcMillis) }
    }

    /** A new subscription checks what is on disk now, including a just-completed import. */
    fun channelsPresent(sourceId: Long?): Flow<Boolean> = graph.catalogRepository.observeHasChannels(sourceId)

    fun selectCategory(id: String?) {
        startupPending.value = false
        favouritesOnly.value = false
        selectedCategory.value = id
    }

    fun selectFavourites() {
        startupPending.value = false
        favouritesOnly.value = true
        selectedCategory.value = null
    }

    /**
     * Switch the live guide's provider filter. Categories differ per source, so the guide reopens
     * on the new source's first category — never on a full "All" load.
     */
    fun selectSource(sourceId: Long?, preferredChannel: Long = 0L) {
        selectedSource.value = sourceId
        selectedCategory.value = null
        favouritesOnly.value = false
        pickFirstCategory(appStart = false, preferredChannel)
    }

    fun search(text: String) { query.value = text }

    // ---- Dedicated channel search --------------------------------------------------------------
    // Kept separate from the guide's `rows` on purpose: `rows` loads the entire 12-hour EPG
    // window, which is far too heavy to run on every keystroke (that was the ~30s search lag).
    // This path is channel-only — no programme window — debounced, and capped by the DAO's LIMIT.
    private val searchInput = MutableStateFlow("")

    fun setSearchQuery(text: String) { searchInput.value = text }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    val searchResults: StateFlow<List<Row>> =
        combine(
            searchInput.map { it.trim() }.debounce(200).distinctUntilChanged(),
            settings.playlistMode,
            settings.searchIncludeHidden,
        ) { q, mode, includeHidden -> Triple(q, mode, includeHidden) }
            .flatMapLatest { (q, mode, includeHidden) ->
                if (q.length < 2) flowOf(emptyList())
                else graph.catalogRepository.searchChannels(q, includeHidden)
                    // No EPG here — group channels into rows with no now/next. Finding and
                    // playing the channel is the job; guide detail would cost the slow query.
                    .map { channels ->
                        buildRows(
                            channels,
                            emptyMap(),
                            System.currentTimeMillis(),
                            mergeChannels = (mode == AppSettings.PlaylistMode.MERGED),
                            rawNames = (mode == AppSettings.PlaylistMode.ORIGINAL),
                        )
                    }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun tick() { nowTick.value = System.currentTimeMillis() }

    // ---- Channel manager (search, then hide/show or favourite) ---------------------------------
    private val managerInput = MutableStateFlow("")

    fun setManagerQuery(text: String) { managerInput.value = text }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    val managerResults: StateFlow<List<Row>> =
        combine(
            managerInput.map { it.trim() }.debounce(200).distinctUntilChanged(),
            settings.playlistMode,
        ) { q, mode -> q to mode }
            .flatMapLatest { (q, mode) ->
                if (q.length < 2) flowOf(emptyList())
                else graph.catalogRepository.searchChannelsIncludingHidden(q)
                    .map { channels ->
                        buildRows(
                            channels,
                            emptyMap(),
                            System.currentTimeMillis(),
                            mergeChannels = (mode == AppSettings.PlaylistMode.MERGED),
                            rawNames = (mode == AppSettings.PlaylistMode.ORIGINAL),
                        )
                    }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // ---- Channel manager: browse by category ---------------------------------------------------
    // Deliberately independent of the guide's `selectedCategory`/`rows`: browsing here never moves
    // what Live TV is showing. Two differences from the guide feed — it can be scoped to a single
    // provider (cardiodoc's "keep sources separate"), and it includes HIDDEN channels so they can
    // be brought back. Always scoped to one category, never the whole catalogue, so the right pane
    // stays a size a remote can scroll (no flat 20k-row list).

    /** Provider filter for the manager. null = every source ("All sources"). */
    val managerSelectedSource = MutableStateFlow<Long?>(null)

    /** The [CategoryGroup.key] whose channels fill the manager's right pane; null = none picked. */
    val managerSelectedCategory = MutableStateFlow<String?>(null)

    /** Every provider, the switched-off ones too. */
    val sources: StateFlow<List<Source>> =
        graph.sourceRepository.observeAll()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** A provider, or the device's own tuner. */
    data class LiveSource(val id: Long, val name: String)

    /** The ones to choose from on Live TV and in the manager, each of which offers that when there's more than one. */
    val liveSources: StateFlow<List<LiveSource>> =
        combine(graph.sourceRepository.observeWithLiveTv(), graph.catalogRepository.observeCategories(StreamKind.LIVE)) { sources, groups ->
            val antenna = groups.firstOrNull { it.sourceId == ANTENNA_ID }
            sources.map { LiveSource(it.id, it.name) } + listOfNotNull(antenna?.let { LiveSource(it.sourceId, it.name) })
        }.distinctUntilChanged()
            .onEach { live ->
                // A choice that was removed or switched off since would leave the page empty.
                fun isGone(chosen: Long?) = chosen != null && live.none { it.id == chosen }
                if (isGone(selectedSource.value)) selectSource(null)
                if (isGone(managerSelectedSource.value)) selectManagerSource(null)
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * The manager's category rail: like [categoryGroups] but scoped to [managerSelectedSource], and
     * NOT filtered by the adult/hidden-category setting — the manager shows every category so a
     * hidden one's channels can still be reached and un-hidden.
     */
    val managerCategoryGroups: StateFlow<List<CategoryGroup>> =
        combine(
            graph.catalogRepository.observeCategories(StreamKind.LIVE),
            managerSelectedSource,
            settings.playlistMode,
            settings.liveCategoryOrder,
        ) { raw, sourceId, mode, order ->
            val scoped = if (sourceId == null) raw else raw.filter { it.sourceId == sourceId }
            sortLiveCategories(liveCategoryGroups(scoped, mode), order)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Channels in the selected manager category (and source), grouped into [Row]s exactly like the
     * guide — but including hidden channels. Empty until a category is picked. Reuses [buildRows]
     * with no EPG window (the manager needs logo/name/state, not now/next).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val managerRows: StateFlow<List<Row>> =
        combine(managerSelectedSource, managerSelectedCategory, managerCategoryGroups, settings.playlistMode) { source, key, groups, mode ->
            Triple(source, key?.let { groups.chosen(it) }, mode)
        }
            .distinctUntilChanged()
            .flatMapLatest { (source, category, mode) ->
                if (category == null || category.ids.isEmpty()) flowOf(emptyList())
                else graph.catalogRepository.observeChannelsInIncludingHidden(source, category.ids)
                    .map { channels ->
                        buildRows(
                            channels.filter(category::holds),
                            emptyMap(),
                            System.currentTimeMillis(),
                            mergeChannels = (mode == AppSettings.PlaylistMode.MERGED),
                            rawNames = (mode == AppSettings.PlaylistMode.ORIGINAL),
                        )
                    }
            }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Switch the manager's provider filter; the category resets since categories differ per source. */
    fun selectManagerSource(sourceId: Long?) {
        managerSelectedSource.value = sourceId
        managerSelectedCategory.value = null
    }

    fun selectManagerCategory(key: String?) { managerSelectedCategory.value = key }

    /** Hide or show a whole logical channel — every quality variant follows. */
    fun setRowHidden(row: Row, hidden: Boolean) {
        viewModelScope.launch {
            row.variants.forEach { graph.catalogRepository.setChannelHidden(it.id, hidden) }
        }
    }

    /**
     * Lock or unlock a whole logical channel behind the parental PIN — every copy follows (#126), those too
     * that [row] doesn't know of, as they are in another category or come from another provider.
     */
    fun setRowLocked(row: Row, locked: Boolean) {
        val here = row.variants + row.primary
        settings.setChannelsLocked(here, locked)
        // Whoever leaves the page at once has still locked all of them.
        graph.scope.launch {
            val copies = graph.catalogRepository.everyCopy(here)
            // Unless it has been changed back meanwhile.
            if (settings.isChannelLocked(row.primary) == locked) settings.setChannelsLocked(copies, locked)
        }
    }

    fun toggleFavourite(row: Row) {
        viewModelScope.launch {
            // Favouriting the row favourites the logical channel: every variant follows,
            // so the choice survives switching quality.
            val target = !row.primary.favourite
            row.variants.forEach { graph.catalogRepository.setChannelFavourite(it.id, target) }
        }
    }

    /**
     * Move a favourite one place up or down the Favourites list ([delta] of -1 or 1), or to the top
     * when [toTop]. Works on what the guide is showing, so it moves past the row the user sees next
     * to it even when a provider filter hides other favourites in between.
     */
    fun moveFavourite(row: Row, delta: Int, toTop: Boolean = false) {
        val shown = rows.value
        val index = shown.indexOfFirst { it.key == row.key }
        val anchor = if (toTop) shown.firstOrNull() else shown.getOrNull(index + delta)
        if (index < 0 || anchor == null || anchor.key == row.key) return
        viewModelScope.launch {
            val all = graph.catalogRepository.observeFavouriteChannels().first().map { it.id }
            settings.setFavouriteOrder(
                moveFavouriteIds(
                    all = all,
                    moving = shown[index].variants.map { it.id },
                    anchor = anchor.variants.map { it.id },
                    before = toTop || delta < 0,
                ),
            )
        }
    }

    fun hide(row: Row) {
        viewModelScope.launch {
            row.variants.forEach { graph.catalogRepository.setChannelHidden(it.id, true) }
        }
    }

    private companion object {
        const val GUIDE_LOOKAHEAD_MILLIS = 24 * 60 * 60 * 1000L  // a full day fits the grid
        const val DAY_MILLIS = 24 * 60 * 60 * 1000L
        const val GUIDE_MAX_DAYS = 6  // browse up to a week out, matching typical XMLTV depth
        const val HALF_HOUR_MILLIS = 30 * 60 * 1000L
    }
}

/** Backs the Guide settings screen: feed list, toggles, custom URLs, match report. */
class EpgViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)

    data class UiState(
        val feeds: List<EpgFeed> = emptyList(),
        /** What is being downloaded, by whoever asked for it. */
        val updates: GuideUpdates.State = GuideUpdates.State(),
        /** Built-in feed the app thinks fits this region, offered but never auto-enabled. */
        val suggestion: String? = null,
    )

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch { graph.epgRepository.ensureFeeds() }
        viewModelScope.launch {
            graph.epgRepository.observeFeeds().collect { feeds ->
                _ui.value = _ui.value.copy(feeds = feeds)
            }
        }
        viewModelScope.launch {
            graph.guideUpdates.state.collect { updates ->
                _ui.value = _ui.value.copy(updates = updates)
            }
        }
        viewModelScope.launch {
            graph.settings.epgSuggestion.collect { name ->
                _ui.value = _ui.value.copy(suggestion = name)
            }
        }
    }

    /**
     * Accepts the offered guide. This is the only place a built-in feed gets enabled from the
     * suggestion, and it is a tap the user made — the download that follows is their choice.
     */
    fun acceptSuggestion() {
        val name = _ui.value.suggestion ?: return
        viewModelScope.launch {
            graph.settings.setEpgSuggestion(null)
            _ui.value.feeds.firstOrNull { it.name == name }?.let { feed -> setEnabled(feed, true) }
        }
    }

    fun dismissSuggestion() {
        viewModelScope.launch { graph.settings.setEpgSuggestion(null) }
    }

    fun setEnabled(feed: EpgFeed, enabled: Boolean) {
        viewModelScope.launch { graph.guideUpdates.switch(feed, enabled) }
    }

    fun addCustom(name: String, url: String, providerSourceId: Long? = null) {
        viewModelScope.launch {
            graph.epgRepository.addCustomFeed(name, url, providerSourceId)?.let(graph.guideUpdates::start)
        }
    }

    fun remove(feed: EpgFeed) {
        viewModelScope.launch { graph.guideUpdates.remove(feed) }
    }

    fun update(feed: EpgFeed) = graph.guideUpdates.start(feed.id)

    fun cancelUpdate(feed: EpgFeed) = graph.guideUpdates.cancel(feed.id)

    /** Downloads every guide that is on. */
    fun updateAll() = graph.guideUpdates.startAll()
}

class VodViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)
    private val settings = graph.settings

    /** One card in the Continue Watching shelf — a movie or episode with somewhere left to go. */
    data class ResumeItem(
        val mediaKey: String,
        val title: String,
        val posterUrl: String?,
        val streamUrl: String,
        /** Null for the next episode of a show, which hasn't been begun. */
        val progress: Float?,
        val sourceId: Long,
        /** When this was last played, or the episode before it. */
        val playedAtMillis: Long,
        /** For an episode of a provider: the show it is of. */
        val show: Series? = null,
    ) {
        /** The same for every episode of a show, as they follow each other on one card. */
        val key: String get() = show?.let { "show:${it.id}" } ?: mediaKey
    }

    data class HistoryItem(
        val mediaKey: String,
        val title: String,
        val resumeTitle: String,
        val subtitle: String?,
        val posterUrl: String?,
        val streamUrl: String,
        /** Null for the next episode of a show, which hasn't been begun. */
        val progress: Float?,
        /** See [ResumeItem.playedAtMillis]. */
        val playedAtMillis: Long,
        val isWatched: Boolean,
        val movie: Movie? = null,
        val series: Series? = null,
        /** The other copies of the film that this one stands for. */
        val otherCopies: List<String> = emptyList(),
    ) {
        /** See [ResumeItem.key]. */
        val key: String get() = series?.let { "show:${it.id}" } ?: mediaKey
    }

    /** Provider filter for Movies/Shows. null = every source. Surfaced only when there's >1 source. */
    val selectedVodSource = MutableStateFlow<Long?>(null)

    /** Continue Watching filtered to movies only — for the Movies tab. */
    val continueWatchingMovies: StateFlow<List<ResumeItem>> = continueWatchingIn(StreamKind.MOVIE, AddonKind.MOVIES)

    /** Continue Watching filtered to shows only — for the Shows tab. A show has one card, see [carryOn]. */
    val continueWatchingEpisodes: StateFlow<List<ResumeItem>> = continueWatchingIn(StreamKind.SERIES, AddonKind.SHOWS)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun continueWatchingIn(kind: StreamKind, addonKind: AddonKind): StateFlow<List<ResumeItem>> {
        // Who is watching, and again each time that something changes in what has been watched.
        val viewer = settings.activeProfileId.flatMapLatest { profileId ->
            graph.database.invalidationTracker.createFlow("playback_positions").map { profileId }
        }
        return combine(viewer, selectedVodSource, switchedOff(kind), ::Triple)
            .mapLatest { (profileId, chosen, off) ->
                resumeItems(profileId, kind, addonKind) { (chosen == null || it == chosen) && it !in off }
            }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    }

    /** What a profile can carry on with, the last [MOST_TO_RESUME] of it. */
    private suspend fun resumeItems(
        profileId: Long,
        kind: StreamKind,
        addonKind: AddonKind,
        offered: (sourceId: Long) -> Boolean,
    ): List<ResumeItem> {
        val left = graph.playbackPositions.playedBesidesShows(profileId).filterNot { it.isFinished }
        val fromProviders = when (kind) {
            StreamKind.SERIES -> carryOn(graph.database, profileId, MOST_TO_RESUME, offered).map(::resumeShow)
            else -> resumeMovies(left, offered)
        }
        val fromAddons = left.filter { Addons.isKey(it.mediaKey, addonKind) }.mapNotNull { resumeAddon(it) }.filter { offered(it.sourceId) }
        return (fromProviders + fromAddons).sortedByDescending { it.playedAtMillis }.take(MOST_TO_RESUME)
    }

    /** The providers that are switched off, or what they have of this [kind]. Add-ons aren't among them. */
    private fun switchedOff(kind: StreamKind): Flow<Set<Long>> = graph.sourceRepository.observeAll().map { sources ->
        sources.filterNot { it.enabled && if (kind == StreamKind.MOVIE) it.syncMovies else it.syncSeries }.map { it.id }.toSet()
    }.distinctUntilChanged()

    val favouriteMovies: StateFlow<List<Movie>> =
        graph.catalogRepository.observeFavouriteMovies()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val favouriteSeries: StateFlow<List<Series>> =
        graph.catalogRepository.observeFavouriteSeries()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** For My Views: what there is to carry on with, however long ago it was played, and what has been watched lately. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val watchHistory: StateFlow<List<HistoryItem>> =
        combine(
            settings.activeProfileId
                .flatMapLatest { profileId -> graph.playbackPositions.observeForProfile(profileId).map { profileId to it } }
                .mapLatest { (profileId, recent) -> (begun(profileId) + watched(recent)).sortedByDescending { it.playedAtMillis } },
            switchedOff(StreamKind.MOVIE),
            switchedOff(StreamKind.SERIES),
        ) { items, filmsOff, showsOff ->
            items.filter { it.isWatched || it.movie?.sourceId !in filmsOff && it.series?.sourceId !in showsOff }
        }.flowOn(Dispatchers.Default).stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000, replayExpirationMillis = 0),
            emptyList(),
        )

    /** What a profile can carry on with: films it left part-way, and shows. */
    private suspend fun begun(profileId: Long): List<HistoryItem> {
        val left = graph.playbackPositions.playedBesidesShows(profileId).filter { !it.isFinished && it.filmId != null }
        val films = graph.catalogRepository.moviesByIds(left.mapNotNull { it.filmId })
        return left.mapNotNull { position -> films[position.filmId]?.let { historyItem(it, position) } } +
            carryOn(graph.database, profileId).mapNotNull { place ->
                place.show?.let { historyItem(it, place.episode, place.progress, place.playedAtMillis, isWatched = false) }
            }
    }

    /** Of the [positions], those that say a film has been watched, and for each show the last that says so of an episode. */
    private suspend fun watched(positions: List<PlaybackPosition>): List<HistoryItem> {
        val finished = positions.filter { it.isFinished }
        val moviesById = graph.catalogRepository.moviesByIds(finished.mapNotNull { it.filmId })
        val episodesById = graph.catalogRepository.episodesByIds(finished.mapNotNull { it.episodeId })
        val seriesByProviderId = graph.catalogRepository.seriesForProviderIds(episodesById.values.map { it.seriesId })
        // A film watched elsewhere is ticked on every copy of it here, all with the same time.
        val copies = finished.filter { it.isTick && it.filmId != null }
            .groupBy({ it.updatedAtMillis }, { moviesById[it.filmId] })
            .values.flatMap { graph.catalogRepository.collapseVariants(it.filterNotNull()) }
            .associate { film -> film.primary.id to film.variants.map { it.movie.id } }

        val seenShows = mutableSetOf<Long>()
        return finished.mapNotNull { position ->
            val film = moviesById[position.filmId]
            val episode = episodesById[position.episodeId]
            val show = episode?.let { seriesByProviderId[it.sourceId to it.seriesId] }
            when {
                film != null -> historyItem(film, position, copies[film.id].orEmpty()).takeUnless { position.isTick && film.id !in copies }
                show != null && seenShows.add(show.id) ->
                    historyItem(show, episode, position.fraction, position.updatedAtMillis, isWatched = true)
                else -> null
            }
        }
    }

    private val PlaybackPosition.filmId: Long? get() = mediaKey.removePrefix("movie:").toLongOrNull()
    private val PlaybackPosition.episodeId: Long? get() = mediaKey.removePrefix("ep:").toLongOrNull()

    private fun historyItem(film: Movie, position: PlaybackPosition, copies: List<Long> = emptyList()) = HistoryItem(
        mediaKey = position.mediaKey,
        title = film.displayTitle,
        resumeTitle = film.displayTitle,
        subtitle = film.year?.toString(),
        posterUrl = film.posterUrl,
        streamUrl = film.streamUrl,
        progress = position.fraction,
        playedAtMillis = position.updatedAtMillis,
        isWatched = position.isFinished,
        movie = film,
        otherCopies = copies.filter { it != film.id }.map { "movie:$it" },
    )

    private fun historyItem(show: Series, episode: Episode, progress: Float?, playedAtMillis: Long, isWatched: Boolean): HistoryItem {
        val episodeLabel = "S${episode.season} E${episode.episodeNumber}"
        return HistoryItem(
            mediaKey = "ep:${episode.id}",
            title = show.displayTitle,
            resumeTitle = episode.numberedTitle,
            subtitle = "$episodeLabel · ${episode.title.ifBlank { episodeLabel }}",
            posterUrl = show.posterUrl ?: episode.stillUrl,
            streamUrl = episode.streamUrl,
            progress = progress,
            playedAtMillis = playedAtMillis,
            isWatched = isWatched,
            series = show,
        )
    }

    fun clearHistoryItem(item: HistoryItem) {
        val profileId = settings.activeProfileId.value
        viewModelScope.launch {
            when {
                item.movie != null ->
                    (item.otherCopies + item.mediaKey).forEach { graph.playbackPositions.delete(profileId, it) }
                item.series != null -> graph.playbackPositions.deleteForSeries(
                    profileId,
                    item.series.sourceId,
                    item.series.seriesId,
                )
            }
        }
    }

    fun clearWatchHistory() {
        val profileId = settings.activeProfileId.value
        viewModelScope.launch {
            graph.playbackPositions.deleteForProfile(profileId)
            graph.addons.forgetAllBut(graph.playbackPositions.addonKeys().toSet())
        }
    }

    private fun resumeShow(place: CarryOn): ResumeItem = with(place.episode) {
        val poster = stillUrl ?: place.show?.posterUrl
        ResumeItem("ep:$id", numberedTitle, poster, streamUrl, place.progress, sourceId, place.playedAtMillis, place.show)
    }

    /** The films among what was [left] part-way. No more are looked up than it takes to find enough. */
    private suspend fun resumeMovies(left: List<PlaybackPosition>, offered: (sourceId: Long) -> Boolean): List<ResumeItem> = buildList {
        for (some in left.filter { it.filmId != null }.chunked(MOST_TO_RESUME)) {
            val films = graph.catalogRepository.moviesByIds(some.mapNotNull { it.filmId })
            for (pos in some) {
                films[pos.filmId]?.takeIf { offered(it.sourceId) }?.let {
                    add(ResumeItem(pos.mediaKey, it.displayTitle, it.posterUrl, it.streamUrl, pos.fraction, it.sourceId, pos.updatedAtMillis))
                }
            }
            if (size >= MOST_TO_RESUME) break
        }
    }

    /** It opens the title's page, as the address it played from the last time may be no good any more. */
    private suspend fun resumeAddon(pos: PlaybackPosition): ResumeItem? = graph.addons.watched(pos.mediaKey)?.let {
        ResumeItem(pos.mediaKey, it.label, it.poster, streamUrl = "", pos.fraction, Addon.idOf(it.address), pos.updatedAtMillis)
    }

    private val movieCategory = MutableStateFlow<String?>(null)
    private val seriesCategory = MutableStateFlow<String?>(null)

    /** What the Movies page offers to choose from, and what is chosen; null until that is known. */
    val movieChoices: StateFlow<VodChoices?> = choicesOf(StreamKind.MOVIE, AddonKind.MOVIES)
    val seriesChoices: StateFlow<VodChoices?> = choicesOf(StreamKind.SERIES, AddonKind.SHOWS)

    private fun choicesOf(kind: StreamKind, addonKind: AddonKind): StateFlow<VodChoices?> =
        combine(graph.sourceRepository.observeAll(), graph.addons.all, selectedVodSource) { sources, addons, chosen ->
            VodChoices(
                providers = sources.filter { it.offers(kind) },
                addons = addons.filter { it.lists(addonKind).isNotEmpty() || it.searchable(addonKind).isNotEmpty() },
                chosen = chosen,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Finds out what the add-ons have by now. They may have been asked a day ago. */
    fun lookAtAddons() {
        viewModelScope.launch { graph.addons.look() }
    }

    /** The provider's categories, without those that have nothing left in them once the hidden languages are out. */
    private fun categoriesOf(kind: StreamKind): Flow<List<Category>> =
        combine(graph.catalogRepository.observeCategories(kind), graph.catalogRepository.observeEmptiedCategories(kind)) { all, emptied ->
            if (emptied.isEmpty()) all else all.filterNot { AppSettings.categoryKey(it.sourceId, it.id) in emptied }
        }

    // Category chips scoped to the chosen provider and filtered/ordered by user settings.
    val movieCategories: StateFlow<List<Category>> =
        combine(
            categoriesOf(StreamKind.MOVIE),
            movieChoices,
            settings.userHiddenMovieCategories,
            settings.movieCategoryOrder,
        ) { raw, choices, hidden, order ->
            choices?.addon?.let { return@combine listsOf(it, StreamKind.MOVIE, AddonKind.MOVIES) }
            val sourceId = choices?.provider
            val scoped = if (sourceId == null) raw else raw.filter { it.sourceId == sourceId }
            val visible = scoped.filterNot { isVodCategoryHidden(it, hidden) }
            sortVodCategories(visible, order)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val seriesCategories: StateFlow<List<Category>> =
        combine(
            categoriesOf(StreamKind.SERIES),
            seriesChoices,
            settings.userHiddenSeriesCategories,
            settings.seriesCategoryOrder,
        ) { raw, choices, hidden, order ->
            choices?.addon?.let { return@combine listsOf(it, StreamKind.SERIES, AddonKind.SHOWS) }
            val sourceId = choices?.provider
            val scoped = if (sourceId == null) raw else raw.filter { it.sourceId == sourceId }
            val visible = scoped.filterNot { isVodCategoryHidden(it, hidden) }
            sortVodCategories(visible, order)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** An add-on's lists stand where a provider has its categories. A single one is all there is anyway. */
    private fun listsOf(addon: Addon, kind: StreamKind, addonKind: AddonKind): List<Category> =
        addon.lists(addonKind).takeIf { it.size > 1 }.orEmpty().mapIndexed { index, list ->
            Category(id = list.key, sourceId = addon.id, name = addon.nameOf(list, addonKind), kind = kind, sortIndex = index)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    val movies: StateFlow<List<Movie>> = combine(movieCategory, selectedVodSource) { category, sourceId ->
        category to sourceId
    }.flatMapLatest { (category, sourceId) ->
        if (category == null) flowOf(emptyList())
        else graph.catalogRepository.observeMovies(category, sourceId)
    }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000, replayExpirationMillis = 0),
            emptyList(),
        )

    @OptIn(ExperimentalCoroutinesApi::class)
    val series: StateFlow<List<Series>> = combine(seriesCategory, selectedVodSource) { category, sourceId ->
        category to sourceId
    }.flatMapLatest { (category, sourceId) ->
        if (category == null) flowOf(emptyList())
        else graph.catalogRepository.observeSeries(category, sourceId)
    }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000, replayExpirationMillis = 0),
            emptyList(),
        )

    fun selectMovieCategory(id: String?) { movieCategory.value = id }

    fun selectSeriesCategory(id: String?) { seriesCategory.value = id }

    /**
     * True when a Stremio add-on is set up that has streams for films, or hasn't said yet what it
     * has — gates the "add-on sources" button.
     */
    val hasAddons: StateFlow<Boolean> =
        graph.addons.all
            .map { list -> list.any { it.manifest?.offers("stream", AddonTypes.MOVIE) ?: true } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), settings.stremioAddons.value.isNotEmpty())

    /**
     * The streams the add-ons offer for [movie], which they know by its IMDb number: the provider's,
     * or found with the viewer's TMDB key. Null when there is none.
     */
    suspend fun addonStreams(movie: Movie): Flow<Addons.Found>? {
        val imdb = graph.catalogRepository.imdbIdFor(movie) ?: return null
        return graph.addons.streams(AddonTypes.MOVIE, AddonVideo(imdb, movie.displayTitle))
    }

    /** For the subtitles that come with it, when the player asks. */
    fun remember(stream: StremioStream) = graph.addons.remember(stream)

    /** Switch the Movies/Shows provider filter; category selections reset since they differ per source. */
    fun selectVodSource(sourceId: Long?) {
        movieCategory.value = null
        seriesCategory.value = null
        if (selectedVodSource.value == sourceId) return
        homeFeedsRound++
        loadedHomeFeeds = null
        _homeFeedsLoading.value = true
        selectedVodSource.value = sourceId
        // The rows of the provider that was shown until now.
        _recommendedMovies.value = emptyList()
        _movieGenreRows.value = emptyList()
        _seriesGenreRows.value = emptyList()
        loadHomeFeeds()
    }

    // ---- Netflix-style home rows ----------------------------------------------------------------
    // All of them hold to the provider filter. "Recently added" is reactive: it fills in live as a
    // VOD sync lands. The computed feeds (recommended, by-genre) are held in the StateFlows below
    // and (re)built by [loadHomeFeeds] from one shared scan of the library — guarded so opening the
    // tab twice, or recomposing, does not re-scan a 20k-title catalogue; it recomputes only on a
    // change of profile or provider, or catalogue growth.

    @OptIn(ExperimentalCoroutinesApi::class)
    val recentlyAddedMovies: StateFlow<List<Movie>> =
        selectedVodSource.flatMapLatest { graph.catalogRepository.recentlyAddedMovies(it) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val recentlyAddedSeries: StateFlow<List<Series>> =
        selectedVodSource.flatMapLatest { graph.catalogRepository.recentlyAddedSeries(it) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _recommendedMovies = MutableStateFlow<List<Movie>>(emptyList())
    val recommendedMovies: StateFlow<List<Movie>> = _recommendedMovies.asStateFlow()

    private val _movieGenreRows = MutableStateFlow<List<GenreGroup<Movie>>>(emptyList())
    val movieGenreRows: StateFlow<List<GenreGroup<Movie>>> = _movieGenreRows.asStateFlow()

    private val _seriesGenreRows = MutableStateFlow<List<GenreGroup<Series>>>(emptyList())
    val seriesGenreRows: StateFlow<List<GenreGroup<Series>>> = _seriesGenreRows.asStateFlow()

    /** What the computed rows were last built for — the redundant-reload guard. */
    private data class HomeFeedsKey(
        val profileId: Long,
        val sourceId: Long?,
        val movieCount: Int,
        val seriesCount: Int,
        val closed: List<String>,
        val hiddenLanguages: Set<String>,
    )

    /** The categories of films and those of shows that are hidden. */
    private val closedTitles: Flow<List<String>> =
        combine(listOf(StreamKind.MOVIE, StreamKind.SERIES).map(graph.catalogRepository::observeClosedTitles)) { it.toList() }

    @Volatile private var loadedHomeFeeds: HomeFeedsKey? = null

    /** Goes up when another provider is chosen: rows still being worked out for the one before are dropped. */
    private var homeFeedsRound = 0

    private val _homeFeedsLoading = MutableStateFlow(false)

    /** Another provider was chosen and its rows are being worked out: no rows doesn't mean no films yet. */
    val homeFeedsLoading: StateFlow<Boolean> = _homeFeedsLoading.asStateFlow()

    /** Serialises [loadHomeFeeds] so two near-simultaneous calls (screen open + the profile emit in
     *  `init`) can't both start the heavy scan — the second waits, sees the guard satisfied, returns.
     *  MUST be declared before the `init` block below: `activeProfileId` is a StateFlow, so its
     *  `collect` fires synchronously during construction, and Kotlin initialises properties top to
     *  bottom — declared after `init`, this mutex would still be null when the first collect runs. */
    private val homeFeedsMutex = Mutex()

    init {
        // The home feeds are per profile (Recommended) and per catalogue (the genre rows). Rebuild
        // them when the active profile changes — and once at start. Routed through the guarded
        // [loadHomeFeeds] so a profile switch triggers exactly one library scan, and re-opening the
        // tab with the same profile and an unchanged catalogue triggers none. Reads an empty result
        // until a VOD sync has populated the catalogue; [ensureVodLoaded] re-runs it once one has.
        viewModelScope.launch {
            settings.activeProfileId.collect { loadHomeFeeds() }
        }
        // And when a category is hidden, or shown again, while the pages are there.
        viewModelScope.launch {
            closedTitles.distinctUntilChanged().drop(1).collect { loadHomeFeeds() }
        }
        viewModelScope.launch {
            settings.hiddenLanguages.drop(1).collect { loadHomeFeeds() }
        }
        // A filter on a provider that has been removed since would leave both pages empty.
        viewModelScope.launch {
            graph.sourceRepository.observeAll().collect { all ->
                val chosen = selectedVodSource.value
                if (chosen != null && all.none { it.id == chosen }) selectVodSource(null)
            }
        }
    }

    /**
     * Recompute recommendations and genre shelves only for a changed library or profile.
     * The repository ranks lightweight cursor rows before fetching the titles to display.
     */
    fun loadHomeFeeds() {
        viewModelScope.launch {
            homeFeedsMutex.withLock {
                val round = homeFeedsRound
                val profileId = settings.activeProfileId.value
                val sourceId = selectedVodSource.value
                val movieCount = runCatching { graph.catalogRepository.movieCount(sourceId) }.getOrDefault(0)
                val seriesCount = runCatching { graph.catalogRepository.seriesCount(sourceId) }.getOrDefault(0)

                // Already built for this profile and this exact catalogue? Then a tab re-open or a
                // recomposition must not trigger another full-library scan. Only a change of profile
                // or provider, other hidden categories or languages, or a catalogue whose size moved gets past here.
                val wanted = HomeFeedsKey(profileId, sourceId, movieCount, seriesCount, closedTitles.first(), settings.hiddenLanguages.value)
                if (loadedHomeFeeds != wanted) {
                    loadMovieHomeFeeds(profileId, sourceId, round)
                    loadSeriesHomeFeeds(sourceId, round)
                }
                // Another provider chosen in the meantime? Its own run is waiting for this one.
                if (homeFeedsRound == round) {
                    loadedHomeFeeds = wanted
                    _homeFeedsLoading.value = false
                }
            }
        }
    }

    private suspend fun loadMovieHomeFeeds(profileId: Long, sourceId: Long?, round: Int) {
        val (recommended, genres) = runCatching {
            graph.catalogRepository.movieHome(profileId, sourceId)
        }.getOrDefault(emptyList<Movie>() to emptyList())
        if (homeFeedsRound != round) return
        _recommendedMovies.value = recommended
        _movieGenreRows.value = genres
    }

    private suspend fun loadSeriesHomeFeeds(sourceId: Long?, round: Int) {
        val genres = runCatching {
            graph.catalogRepository.seriesHome(sourceId)
        }.getOrDefault(emptyList())
        if (homeFeedsRound != round) return
        _seriesGenreRows.value = genres
    }

    // Movies + series load on demand — the first time the user opens Movies or Shows — rather than
    // up front at login. A provider's 40,000-title VOD list is exactly what makes a first sync
    // crawl, and most sessions only ever watch live TV. Each source is asked once per app run.
    private val _vodLoading = MutableStateFlow(false)
    val vodLoading: StateFlow<Boolean> = _vodLoading.asStateFlow()

    /** When each source was last asked in this run, so one that keeps failing is not asked at every visit. */
    private val vodAsked = mutableMapOf<Long, Long>()
    private val vodSync = Mutex()
    private var vodRefreshing = false

    // Why the last load could not fetch movies / shows, per source, when it could not. A source
    // that loaded (even to an empty list) has no entry, so the screens keep their plain "no
    // movies" message for it and only say "couldn't load" for a source that actually failed.
    private val movieFailures = MutableStateFlow<Map<Long, VodFailure>>(emptyMap())
    private val seriesFailures = MutableStateFlow<Map<Long, VodFailure>>(emptyMap())

    /** The list of sources itself could not be read, so nothing was even asked for. */
    private val sourceListFailure = MutableStateFlow<VodFailure?>(null)

    /** The failure to show on Movies for the source(s) in view, or null to show its normal state. */
    val movieLoadFailure: StateFlow<VodFailure?> =
        combine(movieFailures, selectedVodSource, sourceListFailure, ::visibleVodFailure)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The failure to show on Shows for the source(s) in view, or null to show its normal state. */
    val seriesLoadFailure: StateFlow<VodFailure?> =
        combine(seriesFailures, selectedVodSource, sourceListFailure, ::visibleVodFailure)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Called each time Movies or Shows opens. It asks only the sources that are due (see
     * [VodSyncPolicy]), so one added since the last visit gets its films and shows without the app
     * being restarted.
     */
    fun ensureVodLoaded() {
        viewModelScope.launch { vodSync.withLock { syncVodIfStale(force = false) } }
    }

    /**
     * Force a fresh download of the movies/series catalogue, ignoring the freshness cache. Wired
     * to the pull-to-refresh / refresh action so the user always has a way to pull new titles in
     * before the TTL lapses.
     */
    fun refreshVod() {
        if (vodRefreshing) return
        vodRefreshing = true
        viewModelScope.launch {
            try {
                vodSync.withLock { syncVodIfStale(force = true) }
            } finally {
                vodRefreshing = false
            }
        }
    }

    private fun vodSyncedAt(source: Source): Long =
        if (source.kind == SourceKind.STALKER && graph.portalLibrary.isUnfinished(source.id)) 0L else settings.vodSyncedAtMillis(source.id)

    private suspend fun syncVodIfStale(force: Boolean) {
        val now = System.currentTimeMillis()

        val sources = try {
            graph.sourceRepository.enabled()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // Not knowing which providers there are is not the same as them having no movies.
            sourceListFailure.value = describeVodFailure(t)
            return
        }
        sourceListFailure.value = null

        // Warm-launch fast path. The catalogue is persisted in Room, so once it has been fetched
        // there is no reason to re-download and re-upsert a 40k-title list on every launch — that
        // was both the multi-minute "Loading movies & shows…" and the bandwidth hog that starved
        // the live preview into buffering. Only sources whose stamp has lapsed are fetched; the
        // stamp is per source so one provider that keeps failing does not drag the others along.
        val due = if (force) sources else VodSyncPolicy.due(sources, vodAsked, { id -> vodSyncedAt(sources.first { it.id == id }) }, now)
        if (due.isEmpty()) {
            loadHomeFeeds()
            return
        }

        _vodLoading.value = true
        StatusBus.during("Loading movies & shows…") {
            for (source in due) {
                vodAsked[source.id] = now
                // Never throws; null for a source kind with no VOD here.
                val report = graph.catalogRepository.syncVod(source, now, progress = StatusBus::setProgress)
                StatusBus.setProgress(null)
                movieFailures.value = movieFailures.value.withFailure(source.id, report?.movies)
                seriesFailures.value = seriesFailures.value.withFailure(source.id, report?.series)
                // Stamp unless a retry might do better (a timeout, no connection, or a fallback
                // that left most categories out). A provider that simply has no movies or series
                // is stamped like any other, so it is not re-fetched on every launch.
                if (report == null || report.canStampFresh) settings.setVodSyncedAtMillis(source.id, now)
            }
        }
        _vodLoading.value = false
        // What a restored backup has about films has been waiting for them.
        if (movieFailures.value.isEmpty() && seriesFailures.value.isEmpty()) {
            runCatching { BackupManager.from(getApplication()).applyPending(now) }
                .onFailure { Log.w("OpenTV", "Applying restored choices failed", it) }
        }
        // The catalogue may have grown — recompute the computed home rows off the fresh data.
        loadHomeFeeds()
    }

    // ---- VOD search (shared by the unified search screen) --------------------------------------
    private val vodSearchInput = MutableStateFlow("")

    fun setVodSearchQuery(text: String) { vodSearchInput.value = text }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    val movieResults: StateFlow<List<Movie>> =
        vodSearchInput.map { it.trim() }.debounce(200).distinctUntilChanged()
            .combine(settings.searchIncludeHidden, ::Pair)
            .flatMapLatest { (q, includeHidden) ->
                if (q.length < 2) flowOf(emptyList()) else graph.catalogRepository.searchMovies(q, includeHidden)
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    val seriesResults: StateFlow<List<Series>> =
        vodSearchInput.map { it.trim() }.debounce(200).distinctUntilChanged()
            .combine(settings.searchIncludeHidden, ::Pair)
            .flatMapLatest { (q, includeHidden) ->
                if (q.length < 2) flowOf(emptyList()) else graph.catalogRepository.searchSeries(q, includeHidden)
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The languages of the films and shows that were found, by id. One that can't be told isn't in here. */
    class ResultLanguages(val ofMovies: Map<Long, String> = emptyMap(), val ofShows: Map<Long, String> = emptyMap()) {
        /** Those there are, the one with the most titles first. */
        val all: List<String> = (ofMovies.values + ofShows.values).groupingBy { it }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key }
    }

    val resultLanguages: StateFlow<ResultLanguages> =
        combine(
            movieResults,
            seriesResults,
            graph.catalogRepository.observeCategoryLanguages(StreamKind.MOVIE),
            graph.catalogRepository.observeCategoryLanguages(StreamKind.SERIES),
        ) { movies, shows, ofFilms, ofShows ->
            fun of(name: String, sourceId: Long, categoryId: String?, languages: Map<String, String>) =
                LanguageDetector.detect(name, languages[AppSettings.categoryKey(sourceId, categoryId)])
            ResultLanguages(
                buildMap { for (m in movies) of(m.name, m.sourceId, m.categoryId, ofFilms)?.let { put(m.id, it) } },
                buildMap { for (s in shows) of(s.name, s.sourceId, s.categoryId, ofShows)?.let { put(s.id, it) } },
            )
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ResultLanguages())

    fun toggleMovieFavourite(movie: Movie) {
        viewModelScope.launch {
            graph.catalogRepository.setMovieFavourite(movie.id, !movie.favourite)
        }
    }

    /**
     * Episodes are fetched on demand rather than during catalogue sync.
     *
     * Pulling every episode of every series up front is what makes a first sync take twenty
     * minutes on a large provider, and most of it is never looked at.
     */
    fun loadEpisodes(series: Series) {
        viewModelScope.launch {
            val source = graph.sourceRepository.byId(series.sourceId) ?: return@launch
            graph.catalogRepository.ensureEpisodes(source, series.seriesId)
        }
    }

    fun episodes(series: Series) =
        graph.catalogRepository.observeEpisodes(series.sourceId, series.seriesId)

    /** For the series detail screen: look the series up by row id. */
    fun seriesById(id: Long): kotlinx.coroutines.flow.Flow<Series?> =
        kotlinx.coroutines.flow.flow { emit(graph.catalogRepository.series(id)) }

    /** An always-empty episode flow, so the detail screen has something before a series loads. */
    val noEpisodes: kotlinx.coroutines.flow.Flow<List<app.opentv.data.model.Episode>> =
        kotlinx.coroutines.flow.flowOf(emptyList())

    suspend fun movieById(id: Long): Movie? = graph.catalogRepository.movie(id)

    // ---- Detail screens -------------------------------------------------------------------------
    // Thin wrappers over the repository's detail feeds. The screens drive them from `produceState`
    // keyed on the id, so each detail instance owns its own state and a "More like this" hop to
    // another title loads cleanly without two screens fighting over one shared StateFlow.

    /** Loads a movie, lazily enriching backdrop/cast/genre on first open. See CatalogRepository.movieDetail. */
    suspend fun movieDetail(id: Long): Movie? = graph.catalogRepository.movieDetail(id)

    /** Loads a series, lazily enriching backdrop/cast/genre on first open. See CatalogRepository.seriesDetail. */
    suspend fun seriesDetail(id: Long): Series? = graph.catalogRepository.seriesDetail(id)

    /** "More like this" for the movie detail screen. */
    suspend fun moreLikeThis(movie: Movie): List<Movie> = graph.catalogRepository.moreLikeThis(movie)

    /** "More like this" for the series detail screen. */
    suspend fun moreLikeThisSeries(series: Series): List<Series> =
        graph.catalogRepository.moreLikeThisSeries(series)

    /** Every library title (movies + series) featuring a person — the Person screen's grid. */
    suspend fun titlesWithPerson(name: String): List<PersonTitle> =
        graph.catalogRepository.titlesWithPerson(name)

    /** The active profile's saved resume position for a movie/episode, or null — drives Resume vs Watch now. */
    suspend fun resumePosition(mediaKey: String): PlaybackPosition? =
        graph.playbackPositions.get(settings.activeProfileId.value, mediaKey)

    /** Live download state for a movie/episode (drives the detail screen's Download button). */
    fun downloadFlow(mediaKey: String): kotlinx.coroutines.flow.Flow<app.opentv.data.model.Download?> =
        graph.downloadRepository.observeByMediaKey(mediaKey)

    /** Every download by its media key, so a show's page can mark each episode's state. */
    fun downloadsByKey(): kotlinx.coroutines.flow.Flow<Map<String, app.opentv.data.model.Download>> =
        graph.downloadRepository.observeAll().map { list -> list.associateBy { it.mediaKey } }

    /** One copy of a film the provider offers, as a row in the download picker. */
    data class DownloadOption(val movie: Movie, val qualityLabel: String, val sizeBytes: Long?)

    /**
     * The copies of [movie] that can be downloaded — the provider's own quality tiers of the same
     * film (4K / FHD / HD / SD listings), best first, each with its real file size where the provider
     * reports one. A film listed once yields a single option. Nothing is re-encoded on the device.
     */
    fun downloadOptions(movie: Movie): kotlinx.coroutines.flow.Flow<List<DownloadOption>> = kotlinx.coroutines.flow.flow {
        val ctx = getApplication<Application>()
        // The copy on screen first, so the choice is there at once; sizes and siblings fill in after.
        var options = listOf(DownloadOption(movie, "", null))
        emit(options)
        val ownSize = app.opentv.data.work.Downloads.probeSize(ctx, movie.streamUrl, movie.sourceId)
        options = listOf(DownloadOption(movie, "", ownSize))
        emit(options)

        val fragment = app.opentv.data.work.DownloadSizes.nameFragment(movie.name) ?: return@flow
        val siblings = runCatching {
            withContext(Dispatchers.IO) { graph.catalogRepository.copiesFor(movie, graph.database.movies().search(fragment, 400).first()) }
        }.getOrDefault(emptyList())
        val variants = graph.catalogRepository.collapseVariants(siblings)
            .firstOrNull { group -> group.variants.any { it.movie.id == movie.id } }
            ?.variants
            ?.distinctBy { it.qualityLabel }
            ?.take(6)
            ?.takeIf { it.size > 1 }
            ?: return@flow
        options = variants.map { v ->
            DownloadOption(v.movie, v.qualityLabel, if (v.movie.id == movie.id) ownSize else null)
        }
        emit(options)
        // One at a time: probing every copy at once would trip a single-connection provider.
        for (v in variants) {
            if (v.movie.id == movie.id) continue
            val size = app.opentv.data.work.Downloads.probeSize(ctx, v.movie.streamUrl, v.movie.sourceId)
            options = options.map { if (it.movie.id == v.movie.id) it.copy(sizeBytes = size) else it }
            emit(options)
        }
    }

    /** Rough size of [episodes] together, from measuring the first; null when the provider won't say. */
    suspend fun seasonSizeEstimate(episodes: List<Episode>): Long? {
        val first = episodes.firstOrNull() ?: return null
        val sample = app.opentv.data.work.Downloads.probeSize(getApplication(), first.streamUrl, first.sourceId)
        return app.opentv.data.work.DownloadSizes.seasonEstimate(sample, episodes.size)
    }

    /** Where downloads are saved right now (this device, NAS or USB), for the download dialogs. */
    fun downloadDestination(): app.opentv.data.work.Downloads.Destination =
        app.opentv.data.work.Downloads.destination(getApplication())

    /** Free space on that storage; null when it can't be read. */
    suspend fun downloadFreeSpace(): Long? = app.opentv.data.work.Downloads.freeSpace(getApplication())

    /**
     * Queue a movie for offline download to the user's recording storage. [copy] is the quality tier
     * to fetch; the download stays filed under [movie], so its page tracks it whichever was chosen.
     */
    fun downloadMovie(movie: Movie, copy: Movie = movie) {
        viewModelScope.launch {
            app.opentv.data.work.Downloads.start(
                getApplication(), "movie:${movie.id}", movie.displayTitle, movie.posterUrl,
                copy.streamUrl, copy.sourceId, copy.containerExtension,
                year = movie.year, genre = movie.genre, plot = movie.plot,
            )
        }
    }

    /** Queue every episode of a season, in order. Ones already downloaded or queued are left alone. */
    fun downloadSeason(episodes: List<Episode>, series: Series?) {
        viewModelScope.launch {
            episodes.sortedBy { it.episodeNumber }.forEach { queueEpisode(it, series) }
        }
    }

    /** Queue a show episode for offline download, carrying its show's metadata for the Library. */
    fun downloadEpisode(ep: Episode, series: Series? = null) {
        viewModelScope.launch { queueEpisode(ep, series) }
    }

    private suspend fun queueEpisode(ep: Episode, series: Series?) {
        run {
            app.opentv.data.work.Downloads.start(
                getApplication(), "ep:${ep.id}",
                ep.numberedTitle,
                ep.stillUrl ?: series?.posterUrl,
                ep.streamUrl, ep.sourceId, null,
                year = series?.year, genre = series?.genre, plot = ep.plot,
                seriesTitle = series?.displayTitle, season = ep.season, episodeNumber = ep.episodeNumber,
            )
        }
    }

    /** Collapses quality variants of a movie list for a browse grid. See CatalogRepository.collapseVariants. */
    fun collapseVariants(movies: List<Movie>): List<MovieVariantGroup> =
        graph.catalogRepository.collapseVariants(movies)

    /** Star / un-star a whole series. Wraps the series DAO through the shared database — no data-layer change. */
    fun toggleSeriesFavourite(series: Series) {
        viewModelScope.launch {
            graph.database.series().setFavourite(series.id, !series.favourite)
        }
    }

    /** The user-agent to play a movie/episode with (per source). */
    suspend fun userAgentForSource(sourceId: Long): String =
        graph.sourceRepository.byId(sourceId)?.userAgent ?: "OpenTV/0.1 (Android)"

    private companion object {
        /** How many cards "Continue watching" has at most on Movies and on Shows. */
        const val MOST_TO_RESUME = 30
    }
}

/**
 * Local viewing profiles. No accounts — just names on this device — with the active one stored in
 * [app.opentv.core.AppSettings] so the whole app agrees on whose watch history is in play.
 */
class ProfilesViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)
    private val settings = graph.settings

    val profiles: StateFlow<List<Profile>> =
        graph.profiles.observeAll()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeProfileId: StateFlow<Long> = settings.activeProfileId

    init {
        // Fresh installs create the table empty (no migration runs), so seed the default profile.
        viewModelScope.launch {
            if (graph.profiles.all().isEmpty()) {
                graph.profiles.insert(Profile(name = "Me", createdAtMillis = 0))
            }
        }
    }

    fun addProfile(name: String) {
        viewModelScope.launch {
            val id = graph.profiles.insert(
                Profile(name = name.trim().ifBlank { "New profile" }, createdAtMillis = 0),
            )
            settings.setActiveProfile(id)
        }
    }

    fun rename(id: Long, name: String) {
        viewModelScope.launch { graph.profiles.rename(id, name.trim().ifBlank { "Profile" }) }
    }

    fun select(id: Long) { settings.setActiveProfile(id) }

    fun remove(id: Long) {
        // The base profile stays — there is always at least one to be.
        if (id == 1L) return
        viewModelScope.launch {
            graph.trakt?.signOut(id)
            graph.profiles.deletePositions(id)
            graph.profiles.delete(id)
            if (settings.activeProfileId.value == id) settings.setActiveProfile(1L)
        }
    }
}

/**
 * Local, device-to-device watch-history sync — no servers of ours.
 *
 * One device shares (a short-lived LAN server behind a six-digit code); the other receives by
 * typing that device's address and code. Only resume positions travel, keyed by stream URL and
 * profile name so they land on the right film and the right person on the other device. Merge is
 * newest-wins per item, so syncing both ways leaves the two devices agreeing.
 */
class SyncViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)
    private val server = SyncServer(viewModelScope) { session ->
        SharingDevices.announce(app, graph.serverDevice.name, session.port, session.everything)
    }
    private val client = SyncClient(graph.httpClient)
    private val engine = SyncEngine(graph)
    private val nearby = SharingDevices(app)

    val serverState: StateFlow<SyncServer.State> = server.state

    /** The devices on the wifi that are sharing, between [lookForDevices] and [stopLooking]. */
    val sharingDevices: StateFlow<List<SharingDevice>> = nearby.devices

    fun lookForDevices() = nearby.start()
    fun stopLooking() = nearby.stop()

    sealed interface ReceiveState {
        data object Idle : ReceiveState
        data object Connecting : ReceiveState
        data class Done(val merged: Int) : ReceiveState
        data class Failed(@StringRes val reason: Int) : ReceiveState
    }

    private val _receiveState = MutableStateFlow<ReceiveState>(ReceiveState.Idle)
    val receiveState: StateFlow<ReceiveState> = _receiveState.asStateFlow()

    // ---- NAS ("cloud") sync ------------------------------------------------------------------

    private val nas = NasSync(graph)

    /** Whether a NAS is set up at all — the NAS pane needs one before it can do anything. */
    val hasNas: Boolean get() = Nas.config(graph.settings) != null
    val nasAutoSync: StateFlow<Boolean> = graph.settings.nasAutoSync

    sealed interface NasState {
        data object Idle : NasState
        data object Syncing : NasState
        data class Done(val message: String) : NasState
        data class Failed(val message: String) : NasState
    }

    private val _nasState = MutableStateFlow<NasState>(NasState.Idle)
    val nasState: StateFlow<NasState> = _nasState.asStateFlow()

    fun setNasAutoSync(enabled: Boolean) = graph.settings.setNasAutoSync(enabled)

    fun syncNas() {
        if (_nasState.value is NasState.Syncing) return
        viewModelScope.launch {
            _nasState.value = NasState.Syncing
            val ctx = getApplication<Application>()
            _nasState.value = when (val result = nas.sync()) {
                is NasSync.Result.Success ->
                    if (result.peers == 0) NasState.Done(ctx.getString(R.string.sync_nas_uploaded))
                    else NasState.Done(ctx.getString(R.string.sync_nas_done, result.merged, result.peers))
                is NasSync.Result.NotConfigured ->
                    NasState.Failed(ctx.getString(R.string.sync_nas_needs_setup))
                is NasSync.Result.Failed ->
                    NasState.Failed(ctx.getString(R.string.sync_nas_failed))
            }
        }
    }

    private val _preparing = MutableStateFlow(false)

    /** Gathering what is to be shared, which takes a moment on a big setup. */
    val preparing: StateFlow<Boolean> = _preparing.asStateFlow()

    fun startSharing() = share { server.start(buildBundleJson()) }

    /** A copy of everything, with the logins, for another device of the viewer's own. */
    fun startCopying() = share {
        // Not the recurring recordings, or both would make them, over the same subscription.
        val everything = BackupManager.from(getApplication()).export(includeCredentials = true).copy(recordingRules = emptyList())
        server.startCopy(withContext(Dispatchers.Default) { BackupCodec.encode(everything) })
    }

    private fun share(start: suspend () -> Unit) {
        if (_preparing.value) return
        _preparing.value = true
        viewModelScope.launch { try { start() } finally { _preparing.value = false } }
    }

    fun stopSharing() = server.stop()

    /**
     * Fetches what the device at [address] is sharing. A watch history is merged at once; about a copy
     * of everything the viewer is asked first, see [app.opentv.backup.Restores].
     */
    fun receive(address: String, code: String) {
        if (_receiveState.value == ReceiveState.Connecting) return
        _receiveState.value = ReceiveState.Connecting
        val digits = code.filter { it in '0'..'9' }
        viewModelScope.launch {
            _receiveState.value = try {
                // By the code and not by what the device says it has: whoever only plays the part of it
                // must not get the code for everything the way that is open to read.
                if (DeviceCopy.isCodeForAll(digits)) {
                    graph.restores.offer(client.copy(address, digits), copy = true)
                    ReceiveState.Idle
                } else {
                    ReceiveState.Done(merge(client.pull(address, digits)))
                }
            } catch (e: SyncFailure) {
                ReceiveState.Failed(e.reason)
            } catch (e: BackupException) {
                ReceiveState.Failed(if (e.reason == BackupException.Reason.TOO_NEW) R.string.backup_too_new else R.string.sync_error_unreachable)
            }
        }
    }

    fun resetReceive() { _receiveState.value = ReceiveState.Idle }

    /**
     * The wifi share uses the same [SyncEngine] as NAS sync: stream addresses travel only as
     * [app.opentv.sync.SyncKeys] hashes, so a provider's username and password never cross the
     * network, and favourites, hidden items and NAS recordings come along with resume points.
     * Older devices that still send raw addresses are understood by [SyncEngine.apply].
     */
    @VisibleForTesting internal suspend fun buildBundleJson(): String = engine.encode(engine.gather())

    @VisibleForTesting internal suspend fun merge(bundle: SyncBundle): Int = engine.apply(bundle).total

    override fun onCleared() {
        server.stop()
        nearby.stop()
    }
}

/**
 * Owns the "manage channels from your phone or laptop" web server for the manage screen.
 *
 * Same ownership shape as [SyncViewModel]: the server is bound to [viewModelScope] (so its idle
 * watchdog is torn down with the screen) and stopped in [onCleared]. The screen also starts it on
 * open and stops it on leave, mirroring the phone-pairing lifecycle — so no socket is ever left
 * listening on the user's network once they navigate away.
 */
class WebManagerViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)
    private val server = ManagerServer(viewModelScope, graph.catalogRepository, graph.settings, graph.sourceRepository)

    val state: StateFlow<ManagerServer.State> = server.state

    fun start() = server.start()

    fun stop() = server.stop()

    override fun onCleared() {
        server.stop()
    }
}

/**
 * Drives the category management settings screen.
 * Supports viewing, reordering and hiding categories for TV channels, Shows and VOD (Movies).
 */
class CategoriesViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)
    val settings = graph.settings

    val selectedKind = MutableStateFlow(StreamKind.LIVE)
    val selectedSource = MutableStateFlow<Long?>(null)

    val sources: StateFlow<List<Source>> =
        graph.sourceRepository.observeAll()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    data class CategoryItem(
        val key: String,
        val label: String,
        val isHidden: Boolean,
        /** Live TV only: every [AppSettings.categoryKey] folded into this group, which hiding switches off. */
        val categoryKeys: List<String> = emptyList(),
        /**
         * What the saved order stores for this row. Usually [key]; in Original mode it's the provider's
         * category id, while [key] stays unique across providers.
         */
        val orderKey: String = key,
    )

    private data class Params(
        val kind: StreamKind,
        val sourceId: Long?,
        val mode: AppSettings.PlaylistMode,
        val hiddenLive: Set<String>,
        val orderLive: List<String>,
        val hiddenMovie: Set<String>,
        val orderMovie: List<String>,
        val hiddenSeries: Set<String>,
        val orderSeries: List<String>,
    )

    private data class CategoryPreferences(
        val hidden: Set<String>,
        val order: List<String>,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    val categories: StateFlow<List<CategoryItem>> =
        combine(
            combine(selectedKind, selectedSource, settings.playlistMode, ::Triple),
            combine(settings.offCategories, settings.liveCategoryOrder, ::CategoryPreferences),
            combine(settings.userHiddenMovieCategories, settings.movieCategoryOrder, ::CategoryPreferences),
            combine(settings.userHiddenSeriesCategories, settings.seriesCategoryOrder, ::CategoryPreferences),
        ) { selection, live, movies, series ->
            Params(
                kind = selection.first,
                sourceId = selection.second,
                mode = selection.third,
                hiddenLive = live.hidden,
                orderLive = live.order,
                hiddenMovie = movies.hidden,
                orderMovie = movies.order,
                hiddenSeries = series.hidden,
                orderSeries = series.order,
            )
        }.flatMapLatest { p ->
            graph.catalogRepository.observeCategories(p.kind).map { raw ->
                val scoped = if (p.sourceId == null) raw else raw.filter { it.sourceId == p.sourceId }
                when (p.kind) {
                    // Original mode lists every provider category under its own name, as the Live TV
                    // rail does in that mode, so prefixes like "UK|" stay visible here too (#89).
                    StreamKind.LIVE -> sortLiveCategories(liveCategoryGroups(scoped, p.mode), p.orderLive).map { group ->
                        CategoryItem(
                            key = group.key,
                            label = group.label,
                            isHidden = group.categoryKeys.all { it in p.hiddenLive },
                            categoryKeys = group.categoryKeys,
                            orderKey = group.orderKey,
                        )
                    }
                    StreamKind.MOVIE -> {
                        val sorted = sortVodCategories(scoped, p.orderMovie)
                        sorted.map { cat ->
                            val key = "${cat.sourceId}:${cat.id}"
                            CategoryItem(
                                key = key,
                                label = categoryLabel(cat, p.sourceId),
                                isHidden = isVodCategoryHidden(cat, p.hiddenMovie),
                            )
                        }
                    }
                    StreamKind.SERIES -> {
                        val sorted = sortVodCategories(scoped, p.orderSeries)
                        sorted.map { cat ->
                            val key = "${cat.sourceId}:${cat.id}"
                            CategoryItem(
                                key = key,
                                label = categoryLabel(cat, p.sourceId),
                                isHidden = isVodCategoryHidden(cat, p.hiddenSeries),
                            )
                        }
                    }
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun categoryLabel(category: Category, sourceId: Long?): String {
        if (sourceId != null || sources.value.size < 2) return category.name
        val sourceName = sources.value.firstOrNull { it.id == category.sourceId }?.name ?: return category.name
        return "$sourceName · ${category.name}"
    }

    fun selectKind(kind: StreamKind) {
        selectedKind.value = kind
    }

    fun selectSource(sourceId: Long?) {
        selectedSource.value = sourceId
    }

    fun toggleHidden(key: String) {
        if (selectedKind.value == StreamKind.LIVE) {
            val item = categories.value.firstOrNull { it.key == key } ?: return
            setLiveOff(item.categoryKeys, !item.isHidden)
        } else {
            settings.toggleCategoryHidden(selectedKind.value, key)
        }
    }

    /**
     * Live TV hides go to the switched-off set the rail, the channel managers and the sync all read,
     * so a category hidden here is hidden everywhere, and showing one fetches its channels back.
     */
    private fun setLiveOff(keys: List<String>, off: Boolean) {
        val wasOff = settings.offCategories.value
        settings.setCategoriesOff(keys, off)
        // Only those that were off need fetching; "Show all" also passes categories already on.
        val switchedOn = keys.filter { it in wasOff }
        if (!off && switchedOn.isNotEmpty()) viewModelScope.launch { graph.catalogRepository.resyncSourcesOf(switchedOn) }
    }

    fun moveCategory(key: String, delta: Int) {
        // Saved order is by orderKey; two providers can share a category id in Original mode, so
        // those rows share one place in the order.
        val items = categories.value
        val orderKey = items.firstOrNull { it.key == key }?.orderKey ?: return
        val currentKeys = items.map { it.orderKey }.distinct()
        val savedOrder = when (selectedKind.value) {
            StreamKind.LIVE -> settings.liveCategoryOrder.value
            StreamKind.MOVIE -> settings.movieCategoryOrder.value
            StreamKind.SERIES -> settings.seriesCategoryOrder.value
        }
        val mergedOrder = reorderVisibleCategories(currentKeys, savedOrder, orderKey, delta) ?: return
        when (selectedKind.value) {
            StreamKind.LIVE -> settings.setLiveCategoryOrder(mergedOrder)
            StreamKind.MOVIE -> settings.setMovieCategoryOrder(mergedOrder)
            StreamKind.SERIES -> settings.setSeriesCategoryOrder(mergedOrder)
        }
    }

    fun resetOrder() {
        settings.resetCategoryOrder(selectedKind.value)
    }

    fun showAll() {
        if (selectedKind.value == StreamKind.LIVE) {
            val keys = if (selectedSource.value == null) settings.offCategories.value.toList() else visibleLiveKeys()
            setLiveOff(keys, false)
        } else if (selectedSource.value == null) {
            settings.showAllCategories(selectedKind.value)
        } else {
            val visibleKeys = categories.value.map { it.key }.toSet()
            settings.showCategories(selectedKind.value, visibleKeys)
        }
    }

    fun hideAll() {
        if (selectedKind.value == StreamKind.LIVE) {
            setLiveOff(visibleLiveKeys(), true)
            return
        }
        val visibleKeys = categories.value.map { it.key }.toSet()
        if (selectedSource.value == null) {
            settings.hideAllCategories(selectedKind.value, visibleKeys)
        } else {
            settings.hideCategories(selectedKind.value, visibleKeys)
        }
    }

    private fun visibleLiveKeys(): List<String> = categories.value.flatMap { it.categoryKeys }
}

/** [this] with [sourceId]'s entry set to [failure], or removed when it loaded. */
private fun Map<Long, VodFailure>.withFailure(sourceId: Long, failure: VodFailure?): Map<Long, VodFailure> =
    if (failure == null) this - sourceId else this + (sourceId to failure)

/**
 * The load failure for what the Movies or Shows screen is showing: the selected source's own, or
 * with every source shown, any source's. A source that loaded — even to nothing — shows nothing.
 */
internal fun visibleVodFailure(
    failures: Map<Long, VodFailure>,
    selectedSource: Long?,
    sourceListFailure: VodFailure?,
): VodFailure? = sourceListFailure
    ?: if (selectedSource != null) failures[selectedSource] else failures.values.firstOrNull()
