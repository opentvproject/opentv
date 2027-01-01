/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import android.os.SystemClock
import android.util.Log
import app.opentv.core.AppSettings
import app.opentv.data.db.ChannelDao
import app.opentv.data.db.EpgChannelAliasDao
import app.opentv.data.db.EpgFeedDao
import app.opentv.data.db.ProgrammeDao
import app.opentv.data.db.SourceDao
import app.opentv.data.model.EpgChannelAlias
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.parser.ChannelNameNormalizer
import app.opentv.data.parser.GuideAddresses
import app.opentv.data.parser.XmltvParser
import app.opentv.data.remote.AddressLogin
import app.opentv.data.remote.GuideDownload
import app.opentv.data.remote.XtreamApi
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Owns the electronic programme guide, end to end: feeds in, matched channels out.
 *
 * ## The feed model
 *
 * Guide data can come from three places at once — the provider's own XMLTV (usually thin or
 * empty), the curated free sources shipped with the app, and URLs the user adds. Each is an
 * [EpgFeed] row; every enabled feed is downloaded and merged into one guide. Two that have a
 * channel under the same id don't show it twice: the viewer's own goes first, then the
 * provider's, then the free ones, and the next only fills in where the one before has nothing.
 * After a sync, [EpgMatcher] joins provider channels to guide channels by normalised name, which
 * is what makes a free national guide light up channels named `UK| BBC ONE FHD`.
 *
 * ## The failure this class exists to prevent
 *
 * The standard way to refresh an EPG is: delete everything, download the new XMLTV, insert
 * it. It is simple and it is why so many IPTV players lose their guide — one stalled
 * download and the user is left with nothing, plus advice to reinstall.
 *
 * OpenTV never deletes before it has the replacement:
 *
 * - Programmes are **upserted in batches** as they stream out of the parser. The unique index
 *   on `(feedId, epgChannelId, startUtcMillis)` makes a re-run idempotent, so a sync that
 *   dies at 60% leaves 60% of a fresher guide behind — strictly better than before.
 * - Old programmes are pruned **by age**, only after at least one feed succeeds.
 * - A feed that is switched off keeps its data too, hidden, until it is pruned by age, which
 *   happens on every sync.
 * - A failed feed leaves that feed's previous data intact and records the reason on the
 *   feed row, where the settings screen shows it — no silent failure.
 */
class EpgRepository(
    private val programmeDao: ProgrammeDao,
    private val feedDao: EpgFeedDao,
    private val aliasDao: EpgChannelAliasDao,
    private val channelDao: ChannelDao,
    private val sourceDao: SourceDao,
    private val api: XtreamApi,
    private val http: OkHttpClient,
    private val settings: AppSettings,
    /** Asks a media server for the guide of its own channels between two times. */
    private val serverGuide: suspend (Source, feedId: Long, fromUtcMillis: Long, toUtcMillis: Long) -> List<Programme> =
        { _, _, _, _ -> emptyList() },
    /** Where the guide for a tuner's channels is. Asked every time, because the address holds a key that changes daily. */
    private val tunerGuide: suspend (Source) -> String = { error("No guide for tuners here.") },
    /** Table invalidations without Room executing a guide query for every imported batch. */
    private val programmeChanges: Flow<*>? = null,
) {

    /**
     * How much guide to keep, in milliseconds.
     *
     * The user's choice, because the cost of more is real: a bigger database on the box and
     * a longer download on every sync. It is a ceiling — a provider only serves what its
     * own archive holds.
     */
    private val retentionMillis: Long
        get() = settings.guideHistory.value.days * DAY_MILLIS

    data class SyncSummary(
        val feedsSucceeded: Int,
        val feedsFailed: Int,
        val programmesWritten: Int,
        val channelsMatched: Int,
        val channelsTotal: Int,
        /** How many of [feedsFailed] are guides of the user's own server or tuner. */
        val ownFeedsFailed: Int = 0,
    )

    private val refresh = GuideRefreshState(settings.guideCache)

    // ---- Reads -----------------------------------------------------------------------------

    fun observeFeeds(): Flow<List<EpgFeed>> = feedDao.observeAll()

    // Every read below goes through the viewer's per-guide time corrections (EpgOffsets). With
    // none set — nearly everyone — each read is exactly the query it always was.

    fun observeWindow(fromUtcMillis: Long, toUtcMillis: Long): Flow<List<Programme>> =
        withOffsets { offsets ->
            val spread = EpgOffsets.maxSpreadMillis(offsets)
            val from = fromUtcMillis - spread
            val to = toUtcMillis + spread
            val raw = programmeChanges?.coalescedReads { programmeDao.window(from, to) }
                ?: programmeDao.observeWindow(from, to)
            raw
                .map { EpgOffsets.shiftIntoWindow(it, offsets, fromUtcMillis, toUtcMillis) }
        }

    /**
     * The guide window for just these guide channel ids. Chunked under SQLite's 999 bound-variable
     * cap (older Android) and recombined; a huge id set (an "All channels" view of a big provider)
     * falls back to the plain time-only [observeWindow], which is cheaper than dozens of queries.
     */
    fun observeWindowFor(
        channelIds: Collection<String>,
        fromUtcMillis: Long,
        toUtcMillis: Long,
    ): Flow<List<Programme>> {
        if (channelIds.isEmpty()) return flowOf(emptyList())
        if (channelIds.size > MAX_IDS_FOR_SCOPED_WINDOW) return observeWindow(fromUtcMillis, toUtcMillis)
        return withOffsets { offsets ->
            val spread = EpgOffsets.maxSpreadMillis(offsets)
            val from = fromUtcMillis - spread
            val to = toUtcMillis + spread
            val chunks = channelIds.toList().chunked(ID_CHUNK)
            val raw = if (programmeChanges != null) {
                programmeChanges.coalescedReads {
                    chunks.flatMap { programmeDao.windowFor(it, from, to) }
                }
            } else if (chunks.size == 1) {
                programmeDao.observeWindowFor(chunks[0], from, to)
            } else {
                combine(chunks.map { programmeDao.observeWindowFor(it, from, to) }) { parts ->
                    parts.flatMap { it }
                }
            }
            raw.map { EpgOffsets.shiftIntoWindow(it, offsets, fromUtcMillis, toUtcMillis) }
        }
    }

    fun observeNow(nowUtcMillis: Long): Flow<List<Programme>> =
        withOffsets { offsets ->
            if (offsets.isEmpty()) {
                programmeChanges?.coalescedReads { programmeDao.now(nowUtcMillis) }
                    ?: programmeDao.observeNow(nowUtcMillis)
            } else {
                observeWindow(nowUtcMillis, nowUtcMillis + 1).map { list ->
                    list.filter { it.isLiveAt(nowUtcMillis) }
                }
            }
        }

    suspend fun upcoming(epgChannelId: String, nowUtcMillis: Long, limit: Int = 12): List<Programme> {
        val offsets = settings.epgOffsets.value
        val published = EpgOffsets.publishedTimeFor(offsets, epgChannelId, nowUtcMillis)
        return EpgOffsets.shiftAll(programmeDao.upcoming(epgChannelId, published, limit), offsets)
    }

    /** Re-runs [block] whenever the viewer changes a guide correction. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun withOffsets(block: (Map<String, Int>) -> Flow<List<Programme>>): Flow<List<Programme>> =
        settings.epgOffsets.flatMapLatest { block(it) }

    /**
     * What's on now and what's on next for one channel, resolved across its guide-id candidates.
     *
     * Takes the whole candidate list ([app.opentv.data.model.Channel.epgCandidates], and the same
     * for every quality variant) rather than a single id, and uses the first that actually returns
     * programmes. A provider-supplied id pointing at a guide the provider never ships must not
     * shadow a working name match — the guide grid resolves it this way too, and the player has to
     * agree with the guide or the same channel shows different programmes in each.
     */
    suspend fun nowNext(epgIds: List<String>, nowUtcMillis: Long): Pair<Programme?, Programme?> {
        for (id in epgIds) {
            // Four rows is enough for now + next even when a channel carries short back-to-back
            // programmes, and keeps this cheap enough to run on every zap.
            val list = upcoming(id, nowUtcMillis, limit = 4)
            if (list.isEmpty()) continue
            return list.firstOrNull { it.isLiveAt(nowUtcMillis) } to
                list.firstOrNull { it.startUtcMillis > nowUtcMillis }
        }
        return null to null
    }

    /**
     * The programmes a channel has already finished, most recent first — what catch-up plays.
     *
     * The guide grid starts at the current half-hour, so the past never reaches the screen
     * even though the rows are still in the table. The candidate ids are walked in the same
     * order the guide uses (override → provider → matched) and the first one that has
     * anything wins, so a channel whose override id never lights up still finds its
     * programmes.
     */
    suspend fun finished(
        epgChannelIds: List<String>,
        nowUtcMillis: Long,
        limit: Int = 12,
    ): List<Programme> {
        val since = nowUtcMillis - retentionMillis
        val offsets = settings.epgOffsets.value
        for (id in epgChannelIds) {
            val published = EpgOffsets.publishedTimeFor(offsets, id, nowUtcMillis)
            val past = programmeDao.finished(id, published, since, limit)
            if (past.isNotEmpty()) return EpgOffsets.shiftAll(past, offsets)
        }
        return emptyList()
    }

    // ---- Feed management -------------------------------------------------------------------

    /**
     * Adds a guide URL the user typed. With [providerSourceId] it is filed under that provider —
     * an extra guide for one provider's channels, listed with it in settings — but it is
     * downloaded and merged like any other feed: the guide is one guide, matched across the lot.
     *
     * Returns its id, or null if there is no address or it is in the list already.
     */
    suspend fun addCustomFeed(name: String, url: String, providerSourceId: Long? = null): Long? {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || feedDao.byUrl(trimmed) != null) return null
        return feedDao.insert(
            EpgFeed(
                name = name.trim().takeIf { it.isNotEmpty() && it != trimmed } ?: AddressLogin.withoutLogin(trimmed),
                url = trimmed,
                providerSourceId = providerSourceId,
                enabled = true,
            ),
        )
    }

    /**
     * Off, a guide's listings are kept but no longer shown (see GUIDE_ON in Daos.kt), so the channels
     * have to be matched again among the guides that are on. For the viewer, [GuideUpdates.switch]
     * does both.
     */
    suspend fun setFeedEnabled(id: Long, enabled: Boolean) = feedDao.setEnabled(id, enabled)

    /** Whether what is saved of [feed] is older than the viewer's refresh interval, or there is nothing. */
    suspend fun isDue(feed: EpgFeed, nowUtcMillis: Long): Boolean {
        val source = if (feed.url == null) feed.providerSourceId?.let { sourceDao.byId(it) } else null
        return isDue(feed, source?.kind, nowUtcMillis)
    }

    private fun isDue(feed: EpgFeed, providerKind: SourceKind?, nowUtcMillis: Long): Boolean {
        val interval = refreshIntervalMillis(settings.epgRefreshHours.value)
        // The maker of the tuners asks not to be bothered more than about once a day.
        val fresh = if (providerKind == SourceKind.HDHOMERUN) maxOf(interval, TUNER_GUIDE_MILLIS) else interval
        return nowUtcMillis - feed.lastSyncMillis >= fresh
    }

    /** Only the guide and its listings. For the viewer, [GuideUpdates.remove] stops its download first and matches after. */
    suspend fun removeFeed(feed: EpgFeed) {
        deleteGuideData(feed.id)
        feedDao.delete(feed.id)
        refresh.clearFailure(feed.id)
    }

    /**
     * A removed feed takes its guide data with it — orphaned programmes would otherwise
     * keep matching channels forever with content that never refreshes.
     */
    private suspend fun deleteGuideData(feedId: Long) {
        programmeDao.deleteForFeed(feedId)
        aliasDao.deleteForFeed(feedId)
    }

    /** The provider's own guide, and any extra guides filed under it. */
    suspend fun feedsForProvider(sourceId: Long): List<EpgFeed> = feedDao.allForProvider(sourceId)

    /**
     * A removed provider takes its guides with it: its own guide and any extra guide URLs filed
     * under it (issue #109). Left behind, they could only fail ("Provider for this guide no
     * longer exists.") and, being a provider's guide, offered no Remove button.
     */
    suspend fun removeFeedsForProvider(sourceId: Long) {
        feedDao.allForProvider(sourceId).forEach { removeFeed(it) }
    }

    /** Clears guides whose provider is gone — rows left by versions before the #109 fix. */
    suspend fun removeOrphanedFeeds() {
        feedDao.orphaned().forEach { removeFeed(it) }
    }

    /**
     * Makes sure the standing feed rows exist: one per provider source, plus the curated
     * built-in list. Insert-if-absent, so user toggles survive every call.
     *
     * A built-in whose file has been renamed upstream is *repointed* rather than duplicated:
     * the host that serves these guides renames files now and then (the US and Canadian
     * ones moved from 1 to 2), and a row pointing at a file that no longer exists is a dead
     * feed the user cannot fix from the settings screen. Repointing keeps the user's
     * on/off choice and the programmes already downloaded.
     */
    suspend fun ensureFeeds() {
        removeOrphanedFeeds()
        for (source in sourceDao.enabled()) {
            // A media server only has a guide if it has a tuner, and most have none.
            if (source.kind.isMediaServer && channelDao.countForSource(source.id) == 0) continue
            if (feedDao.forProvider(source.id) == null) {
                feedDao.insert(
                    EpgFeed(
                        name = "${source.name} (provider guide)",
                        providerSourceId = source.id,
                        enabled = true,
                    ),
                )
            }
        }
        for ((name, url) in BUILT_IN_FEEDS) {
            val existing = feedDao.builtInByName(name)
            if (existing != null) {
                if (existing.url != url) feedDao.setUrl(existing.id, url)
                continue
            }
            // The user added this URL themselves: do not create a second copy of it.
            if (feedDao.byUrl(url) == null) {
                // Off by default: shipping a switched-on 20 MB download for a country the
                // user may not live in would be rude. The EPG settings screen makes
                // enabling one a single click.
                feedDao.insert(EpgFeed(name = name, url = url, builtIn = true, enabled = false))
            }
        }
    }

    // ---- Sync ------------------------------------------------------------------------------

    /**
     * Downloads every enabled feed, merges, prunes, and re-runs the matcher, all in one go.
     *
     * The app itself goes through [GuideUpdates], which does the same steps for one guide at a time
     * and lets the viewer watch and cancel them.
     */
    suspend fun syncAll(nowUtcMillis: Long, force: Boolean = false): SyncSummary {
        val plan = planUpdate(nowUtcMillis, force)
        val updates = plan.due.mapNotNull { updateFeed(it, nowUtcMillis) }
        return finishUpdate(nowUtcMillis, updates, plan.fresh)
    }

    /** The ids of the guides to download, and how many others are recent enough to leave alone. */
    class UpdatePlan(val due: List<Long>, val fresh: Int)

    /** Every guide that is on, or without [force] only those that are out of date. */
    suspend fun planUpdate(nowUtcMillis: Long, force: Boolean): UpdatePlan = withContext(Dispatchers.IO) {
        ensureFeeds()
        maybeAutoEnableRegionalFeed()
        // Skip failures in their retry interval without counting them as successful refreshes.
        val eligible = feedDao.enabled().filterNot { !force && refresh.waiting(it, nowUtcMillis) }
        val (due, fresh) = eligible.partition { force || isDue(it, nowUtcMillis) }
        UpdatePlan(due.map { it.id }, fresh.size)
    }

    /** How far the download of a guide is. [fraction] is null when nobody knows how much there is. */
    data class Progress(val programmes: Int, val fraction: Float?)

    /** How the update of one guide went. [own] is for a guide of the user's own server or tuner. */
    data class FeedUpdate(val programmes: Int, val failed: Boolean, val own: Boolean)

    /**
     * Downloads one guide, however recent the saved copy is, and writes down how it went. Null if it
     * has been removed or switched off by now. Channels aren't matched yet: see [finishUpdate].
     */
    suspend fun updateFeed(
        id: Long,
        nowUtcMillis: Long,
        onProgress: (Progress) -> Unit = {},
    ): FeedUpdate? = withContext(Dispatchers.IO) {
        val feed = feedDao.byId(id)?.takeIf { it.enabled } ?: return@withContext null
        val own = feed.url == null && feed.providerSourceId?.let { sourceDao.byId(it) }?.kind?.isOwn == true
        val started = SystemClock.elapsedRealtime()
        val result = try {
            syncFeed(feed, nowUtcMillis, onProgress)
        } finally {
            // Removed meanwhile: what came in since would stay for good, with nothing left to remove it by.
            withContext(NonCancellable) { if (feedDao.byId(id) == null) deleteGuideData(id) }
        }
        val reason = when (result) {
            is FeedResult.Success -> {
                feedDao.markSynced(feed.id, nowUtcMillis, result.programmes, result.channels)
                refresh.clearFailure(id)
                return@withContext FeedUpdate(result.programmes, failed = false, own = own)
            }
            // Every window came back empty: the panel holds a guide for a window it was never
            // asked for, or holds none at all.
            is FeedResult.Empty -> result.reason
            is FeedResult.Failed -> result.reason
        }
        feedDao.markFailed(feed.id, reason)
        refresh.failed(id, nowUtcMillis + (SystemClock.elapsedRealtime() - started))
        Log.w(TAG, "Feed '${feed.name}' failed: $reason")
        FeedUpdate(0, failed = true, own = own)
    }

    /** What follows a round of [updates]: clears old programmes and matches the channels again. */
    suspend fun finishUpdate(nowUtcMillis: Long, updates: Collection<FeedUpdate>, fresh: Int): SyncSummary =
        withContext(Dispatchers.IO) {
            val succeeded = updates.count { !it.failed } + fresh
            if (succeeded > 0) {
                programmeDao.deleteEndedBefore(nowUtcMillis - retentionMillis)
            } else {
                // Nobody misses these, and with every guide off no update would ever clear them.
                programmeDao.deleteHiddenEndedBefore(nowUtcMillis - retentionMillis)
            }
            val (matched, total) = matching.withLock { matchChannels(reuse = updates.isEmpty()) }
            SyncSummary(
                feedsSucceeded = succeeded,
                feedsFailed = updates.count { it.failed },
                programmesWritten = updates.sumOf { it.programmes },
                channelsMatched = matched,
                channelsTotal = total,
                ownFeedsFailed = updates.count { it.failed && it.own },
            )
        }

    private sealed interface FeedResult {
        data class Success(val programmes: Int, val channels: Int) : FeedResult
        data class Failed(val reason: String) : FeedResult

        /**
         * The feed downloaded, but held no programmes.
         *
         * A panel serves the guide it generated ahead of time, for one window: asked for
         * another, it answers with an empty body and no error to notice. That is not a
         * failure — it is a window the panel does not have, and another one may.
         */
        data class Empty(val reason: String) : FeedResult
    }

    private suspend fun syncFeed(feed: EpgFeed, nowUtcMillis: Long, onProgress: (Progress) -> Unit): FeedResult {
        val provider = if (feed.url == null) feed.providerSourceId?.let { sourceDao.byId(it) } else null
        if (provider?.kind?.isMediaServer == true) return syncServerFeed(feed, provider, nowUtcMillis, onProgress)
        val windows = if (provider?.kind == SourceKind.HDHOMERUN) listOf(GuideWindow(null, null)) else guideWindows(feed)
        // Every row this refresh writes carries the next stamp, so once it lands the rows it
        // replaced can be told apart from the rows it wrote.
        val stamp = programmeDao.latestStamp(feed.id) + 1
        var empty: FeedResult.Empty? = null
        for (window in windows) {
            when (val result = syncFeedWindow(feed, nowUtcMillis, window, stamp, onProgress)) {
                is FeedResult.Success -> return result
                is FeedResult.Empty -> {
                    // An empty answer costs nothing to ask for — it is a zero-byte file —
                    // so the next window is worth a try.
                    empty = result
                }
                is FeedResult.Failed -> return result
            }
        }
        return empty ?: FeedResult.Failed("Download failed.")
    }

    /**
     * The guide of a media server's own channels. Asked for a day at a time, because a server with
     * hundreds of them takes its time over a week.
     */
    private suspend fun syncServerFeed(
        feed: EpgFeed,
        server: Source,
        nowUtcMillis: Long,
        onProgress: (Progress) -> Unit,
    ): FeedResult {
        val stamp = programmeDao.latestStamp(feed.id) + 1
        val named = HashSet<String>()
        var written = 0
        try {
            for (day in 0 until SERVER_GUIDE_DAYS) {
                val from = nowUtcMillis - SERVER_GUIDE_PAST_MILLIS + day * DAY_MILLIS
                val programmes = serverGuide(server, feed.id, from, from + DAY_MILLIS)
                // The end of what the server knows. It may have nothing for today and still have tomorrow.
                if (programmes.isEmpty() && written > 0) break
                programmes.chunked(BATCH_SIZE).forEach { rows -> programmeDao.upsertAll(rows.map { it.copy(syncStamp = stamp) }) }
                programmes.mapTo(named) { it.epgChannelId }
                written += programmes.size
                onProgress(Progress(written, fraction = null))
            }
            if (written == 0) return FeedResult.Empty("The server has no guide for its channels.")
            // So that the same channel from another provider can use this guide too.
            channelDao.forSource(server.id).mapNotNull { channel ->
                val id = channel.epgChannelId?.takeIf { it in named } ?: return@mapNotNull null
                EpgChannelAlias(
                    feedId = feed.id,
                    epgId = id,
                    displayName = channel.name,
                    normalizedKey = ChannelNameNormalizer.normalize(channel.name).groupKey,
                )
            }.chunked(BATCH_SIZE).forEach { aliasDao.upsertAll(it) }
            programmeDao.deleteSuperseded(feed.id, stamp)
            return FeedResult.Success(written, named.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A request that broke off because the viewer cancelled the update is no failure.
            currentCoroutineContext().ensureActive()
            return FeedResult.Failed(e.message ?: "Download failed.")
        }
    }

    /**
     * The windows to ask a panel for, in the order to try them.
     *
     * The first is the one the user asked for: how much guide the app is going to keep.
     * The rest are the windows panels are commonly generated with, because a panel cannot
     * be asked which one it has — it only ever answers for the one it made.
     */
    private fun guideWindows(feed: EpgFeed): List<GuideWindow> {
        // Only the panel's own xmltv.php takes a window; a URL is fetched as it is.
        if (feed.providerSourceId == null || feed.url != null) return listOf(GuideWindow(null, null))
        val asked = settings.guideHistory.value.days
        return listOf(
            GuideWindow(asked, 2),
            GuideWindow(3, 1),
            GuideWindow(1, 1),
            GuideWindow(7, 2),
        ).distinct()
    }

    /** How many days back and forward to ask a panel for. */
    private data class GuideWindow(val prevDays: Int?, val nextDays: Int?)

    private suspend fun syncFeedWindow(
        feed: EpgFeed,
        nowUtcMillis: Long,
        window: GuideWindow,
        stamp: Long,
        onProgress: (Progress) -> Unit,
    ): FeedResult {
        val batch = ArrayList<Programme>(BATCH_SIZE)
        val aliases = ArrayList<EpgChannelAlias>(256)
        var written = 0
        // A tuner and its guide agree on the numbers of the channels, but not always on the names.
        val tuner = if (feed.url == null) feed.providerSourceId?.let { sourceDao.byId(it) }?.takeIf { it.kind == SourceKind.HDHOMERUN } else null
        val byNumber = tuner?.let { source -> channelDao.forSource(source.id).associate { it.streamId to it.name } }.orEmpty()
        var numbered: Pair<String, String>? = null
        var fraction: Float? = null

        suspend fun writeBatch() {
            if (batch.isEmpty()) return
            programmeDao.upsertAll(batch)
            written += batch.size
            batch.clear()
            onProgress(Progress(written, fraction))
        }

        try {
            var programmeCount = 0
            var channelCount = 0
            // Usually one file; a playlist that names several guides gets each in turn, all
            // under the same refresh number, so together they replace the last refresh.
            val parts = feedParts(feed)
            for ((index, part) in parts.withIndex()) {
                val onBytes = { read: Long, size: Long? ->
                    val before = fraction
                    fraction = size?.let { (index + (read.toFloat() / it).coerceAtMost(1f)) / parts.size }
                    // Bytes come a few thousand at a time. A whole percent is worth telling.
                    if (percent(fraction) != percent(before)) onProgress(Progress(written, fraction))
                }
                guideDownload(feed, window, part).read(onBytes) { stream ->
                    val stats = XmltvParser.parse(
                        input = stream,
                        feedId = feed.id,
                        onChannelNumbers = { id, numbers -> numbered = numbers.firstNotNullOfOrNull { byNumber[it] }?.let { id to it } },
                        onChannelAlias = { id, displayNames ->
                            val names = numbered?.takeIf { it.first == id }?.let { listOf(it.second) } ?: displayNames.ifEmpty { listOf(id) }
                            aliases += EpgChannelAlias(
                                feedId = feed.id,
                                epgId = id,
                                displayName = names.joinToString("\n"),
                                normalizedKey = ChannelNameNormalizer.normalize(names.first()).groupKey,
                            )
                        },
                        onProgramme = { programme ->
                            // Skip anything that finished before the retention cut-off; no point
                            // writing rows we are about to prune.
                            if (programme.endUtcMillis >= nowUtcMillis - retentionMillis) {
                                batch += programme.copy(syncStamp = stamp)
                                if (batch.size >= BATCH_SIZE) writeBatch()
                            }
                        },
                    )
                    writeBatch()
                    if (aliases.isNotEmpty()) {
                        aliases.chunked(BATCH_SIZE).forEach { aliasDao.upsertAll(it) }
                        aliases.clear()
                    }
                    programmeCount += stats.programmeCount
                    channelCount += stats.channelCount
                }
            }

            if (written == 0 && programmeCount == 0) {
                return FeedResult.Empty("Downloaded, but contained no programmes.")
            }
            // Only now, with the whole guide read: a programme the provider moved or
            // dropped leaves its old row behind, overlapping the new one in the grid.
            // A download that failed part-way never gets here, so it removes nothing.
            if (written > 0) programmeDao.deleteSuperseded(feed.id, stamp)
            return FeedResult.Success(written, channelCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // As above, and as below when it comes to what has been written.
            currentCoroutineContext().ensureActive()
            // Deliberately no cleanup. Whatever was written is newer than what was there,
            // and what was there is still there.
            return FeedResult.Failed(e.message ?: "Download failed.")
        }
    }

    /**
     * The addresses one feed downloads, in order. A null entry means "the provider's own guide,
     * as the panel serves it". Several when the address field names more than one guide (#115).
     */
    private suspend fun feedParts(feed: EpgFeed): List<String?> {
        val listed = when {
            feed.url != null -> GuideAddresses.split(feed.url)
            feed.providerSourceId != null -> GuideAddresses.split(sourceDao.byId(feed.providerSourceId)?.epgUrl)
            else -> emptyList()
        }
        return listed.ifEmpty { listOf(feed.url) }
    }

    private suspend fun guideDownload(feed: EpgFeed, window: GuideWindow, address: String?): GuideDownload {
        // A URL wins: an extra guide filed under a provider is still a plain download.
        if (feed.url != null) return urlDownload(address ?: feed.url)
        checkNotNull(feed.providerSourceId) { "Feed has no URL and no provider." }
        val source = checkNotNull(sourceDao.byId(feed.providerSourceId)) { "Provider for this guide no longer exists." }
        if (source.kind == SourceKind.HDHOMERUN) return urlDownload(tunerGuide(source))
        // A guide that doesn't come is only asked for again hours later.
        if (address == null) api.servers.check(source)
        // The panel is asked for exactly as much guide as the app is going to keep:
        // asking for more would only be thrown away by the next prune.
        return api.guideDownload(source, prevDays = window.prevDays, nextDays = window.nextDays, address = address)
    }

    private fun urlDownload(url: String) = GuideDownload(http, Request.Builder().url(AddressLogin.parse(url)).build())

    private fun percent(fraction: Float?): Int? = fraction?.let { (it * 100).toInt() }

    // ---- Matching --------------------------------------------------------------------------

    /** One matching at a time: an older one finishing last would undo a newer one's answer. */
    private val matching = Mutex()

    /**
     * Joins every channel to the merged guide by normalised name.
     * Returns (channels with a working guide id, total channels).
     */
    suspend fun runMatcher(): Pair<Int, Int> = withContext(Dispatchers.IO) { matching.withLock { matchChannels() } }

    private suspend fun matchChannels(reuse: Boolean = false): Pair<Int, Int> {
        val startedAt = SystemClock.elapsedRealtime()
        val merged = copiesAreOne
        if (merged) channelDao.shareEpgOverrides()
        val aliases = aliasDao.allSwitchedOn()
        // The guide of a server or tuner at home names the same channels as a provider's does, and
        // two answers to one name count as none. So each of those is asked by itself, and last.
        val homes = sourceDao.observeAll().first().filter { it.kind.isOwn }.map { it.id }.toSet()
        val feeds = feedDao.all().associateBy { it.id }
        val homeOf = feeds.values.filter { it.url == null && it.providerSourceId in homes }.associate { it.id to it.providerSourceId }
        val (fromHome, others) = aliases.groupBy { it.feedId }.toList().partition { (feed, _) -> feed in homeOf }
        // Only ids that actually have programmes count as "working" — a match against a
        // channel the guide lists but never fills is a guide that looks broken.
        val populated = programmeDao.channelIdsWithProgrammes().toHashSet()
        val channels = channelDao.toMatch()
        // Check after pruning. A channel may have lost its last listing even without a download.
        val snapshot = GuideMatchSnapshot(merged, feeds.values, homes, aliases, populated, channels)
        if (reuse) {
            refresh.previous(snapshot)?.let { return it to channels.size }
        }
        // The viewer's own guides go first, then the providers', and the built-in ones last.
        val together = others
            .sortedWith(compareBy({ (feed, _) -> feeds[feed]?.builtIn == true }, { (feed, _) -> feeds[feed]?.url == null }, { it.first }))
            .map { (_, channels) -> channels }
        val inTurn = listOf(together) + fromHome.map { (_, channels) -> listOf(channels) }
        // By their first names, and then by whatever else they are called.
        val guides = listOf(false, true).flatMap { otherNames ->
            inTurn.map { guides ->
                val named = guides.map { channels ->
                    channels.flatMap { channel ->
                        (if (otherNames) channel.names.drop(1) else channel.names.take(1)).map { channel.epgId to it }
                    }
                }
                EpgMatcher.buildIndex(named, populated, otherNames)
            }
        }
        // What a tuner's guide has is filed under the tuner's own names, so those need no guessing.
        val filed = fromHome.flatMap { it.second }.associate { (homeOf[it.feedId] to it.name) to it.epgId }

        // Listings can arrive without any channel names, including after a partial download.
        // Still clear obsolete guesses and count working ids, but no name can match an empty guide.
        val byName = aliases.isNotEmpty()
        val listed = if (byName) channels.mapTo(HashSet()) { it.groupKey } else emptySet()
        // Copies that are one row in the list go by one guide, the one for the best of them.
        val best = HashMap<String, Int>()
        if (byName && merged) for (channel in channels) best.merge(channel.groupKey, channel.qualityRank, ::maxOf)
        var matched = 0
        val changed = ArrayList<Pair<Long, String?>>()

        for (channel in channels) {
            // By name, not the stored groupKey: see EpgMatcher.matchName.
            // A name-only antenna match must not silently opt the viewer into online listings.
            val newMatch = if (byName && channel.sourceId != app.opentv.data.antenna.ANTENNA_ID) {
                filed[channel.sourceId to channel.name]?.takeIf { channel.epgChannelId == null && it in populated }
                    ?: EpgMatcher.matchName(channel.name, guides, listed, best[channel.groupKey])
            } else null
            if (newMatch != channel.matchedEpgId) {
                changed += channel.id to newMatch
            }
            val works = channel.epgOverrideId in populated || channel.epgChannelId in populated || newMatch in populated
            if (works) matched++
        }
        // Batched, so the guide hears about the new matches a few times rather than per channel.
        changed.chunked(BATCH_SIZE).forEach { channelDao.setMatchedEpgIds(it) }
        refresh.remember(snapshot, changed.toMap(), matched)

        Log.i(
            TAG,
            "Matcher: $matched of ${channels.size} channels have a working guide " +
                "(${aliases.size} guide aliases, ${populated.size} populated guide channels) in ${SystemClock.elapsedRealtime() - startedAt} ms",
        )
        return matched to channels.size
    }

    /**
     * The viewer picks a guide for the channel, null for the automatic one. Which of its copies the
     * list shows and which one is played are two questions, so all of them get it.
     */
    suspend fun setManualOverride(channelId: Long, epgId: String?) =
        if (copiesAreOne) channelDao.setEpgOverrideForCopies(channelId, epgId) else channelDao.setEpgOverride(channelId, epgId)

    private val copiesAreOne: Boolean get() = settings.playlistMode.value == AppSettings.PlaylistMode.MERGED

    /** Guide channels to offer when the viewer picks a channel's guide by hand. */
    suspend fun searchGuideChannels(query: String, limit: Int = 60): List<EpgChannelAlias> =
        withContext(Dispatchers.IO) {
            val pattern = GuideSearch.likePattern(query) ?: return@withContext emptyList()
            // A guide channel listed by two feeds is one choice: the id is what gets stored.
            aliasDao.search(pattern, limit * 2).distinctBy { it.epgId }.take(limit)
        }

    /** The name of the guide that [epgId] is from if that is switched off, and so can't feed any channel. */
    suspend fun switchedOffGuideOf(epgId: String): String? = aliasDao.switchedOffGuideOf(epgId)

    /**
     * The guide channel that actually feeds [candidates] (a channel's epgCandidates): the first
     * with any programme still to come, as the guide grid resolves it, else the first named.
     */
    suspend fun activeGuideId(candidates: List<String>, nowUtcMillis: Long): String? =
        withContext(Dispatchers.IO) {
            candidates.firstOrNull { programmeDao.upcoming(it, nowUtcMillis - DAY_MILLIS, 1).isNotEmpty() }
                ?: candidates.firstOrNull()
        }

    /**
     * Programmes whose title or description mentions [query], not yet finished, each paired with
     * the channels it airs on, as far as [visible] has them. See [GuideSearch] for the ranking.
     * [includeHidden] also pairs them with channels hidden one by one or for their language, for Search's
     * "Include hidden".
     *
     * Those with the words in their title are there at once. The others follow, for a large guide has
     * a lot of descriptions to go through; they come last in the list anyway.
     */
    fun searchProgrammes(
        query: String,
        nowUtcMillis: Long,
        visible: VisibleChannels,
        limit: Int = GuideSearch.RESULT_LIMIT,
        includeHidden: Boolean = false,
        languages: HiddenLanguages? = null,
    ): Flow<List<GuideSearch.Hit>> = flow {
        // The guide belongs to Live TV: with that section switched off, Search finds no programmes.
        val pattern = if (settings.liveEnabled.value) GuideSearch.likePattern(query) else null
        if (pattern == null) {
            emit(emptyList())
            return@flow
        }
        val offsets = settings.epgOffsets.value
        val after = nowUtcMillis - EpgOffsets.maxSpreadMillis(offsets)
        suspend fun hits(programmes: List<Programme>): List<GuideSearch.Hit> {
            val found = programmes.map { EpgOffsets.shift(it, offsets) }.filter { it.endUtcMillis > nowUtcMillis }
            if (found.isEmpty()) return emptyList()
            val ids = found.map { it.epgChannelId }.distinct()
            val channels = ids.chunked(ID_CHUNK / 3).flatMap { channelDao.byEpgIds(it, includeHidden) }
                .filter { visible.lists(it) && (includeHidden || languages?.hides(it) != true) }
            return GuideSearch.rank(query, found, channels, nowUtcMillis, limit)
        }

        val titles = programmeDao.searchTitles(pattern, after, GuideSearch.SCAN_LIMIT)
        val first = hits(titles)
        if (first.isNotEmpty()) emit(first)
        // A list that the titles fill has no room for the others.
        if (first.size < limit) emit(hits(titles + programmeDao.searchDescriptions(pattern, after, GuideSearch.SCAN_LIMIT)))
    }.flowOn(Dispatchers.IO)

    /**
     * Turns on the free guide for the user's region, once, on a pristine install.
     *
     * The reasoning: a provider guide is usually empty, and "go and find Guide settings"
     * is a hurdle most people meet as a blank guide and give up on. The app already knows
     * the region — the normaliser reads it off the `UK|` prefixes the provider itself
     * ships — so when a clear majority of channels agree, enable that region's built-in.
     *
     * Guard rails: only when every built-in is untouched (never enabled, never synced)
     * and no custom feed exists. Switch it off and it stays off — a choice the user has
     * made is never overridden.
     */
    /**
     * Notices that a region's channels are clearly present and offers the matching free guide —
     * it does **not** switch it on.
     *
     * Enabling a feed downloads from a third-party host (`epgshare01.online`,
     * `raw.githubusercontent.com`), which is a network call the user never made. Guessing right
     * does not make it consent, so this records a suggestion in [AppSettings] and the TV guide
     * screen shows it with Accept / Not now. Accepting is the only path from here to a download.
     *
     * Guard rails unchanged: only when every built-in is untouched (never enabled, never synced)
     * and no custom feed exists. A choice the user made is never overridden.
     */
    private suspend fun maybeAutoEnableRegionalFeed() {
        val all = feedDao.all()
        val builtIns = all.filter { it.builtIn }
        if (builtIns.isEmpty()) return
        val pristine = builtIns.all { !it.enabled && it.lastSyncMillis == 0L } &&
            all.none { !it.builtIn && it.providerSourceId == null }
        if (!pristine) return

        val regionCounts = HashMap<String, Int>()
        for (channel in channelDao.toMatch()) {
            val region = ChannelNameNormalizer.normalize(channel.name).region ?: continue
            regionCounts.merge(region, 1, Int::plus)
        }
        val top = regionCounts.maxByOrNull { it.value } ?: return
        if (top.value < MIN_CHANNELS_FOR_AUTO_REGION) return

        val feedName = REGION_TO_FEED[top.key] ?: return
        if (builtIns.none { it.name == feedName }) return
        settings.setEpgSuggestion(feedName)
        Log.i(TAG, "Suggested '${feedName}' — ${top.value} channels tagged ${top.key}")
    }

    companion object {
        private const val TAG = "EpgRepository"

        /** Ids per scoped programme query — safely under SQLite's 999 bound-variable cap. */
        private const val ID_CHUNK = 900

        /** Beyond this many guide ids, one time-only window query beats many scoped ones. */
        private const val MAX_IDS_FOR_SCOPED_WINDOW = 9_000

        /** Writes per transaction. Large enough to be fast, small enough not to hold WAL open. */
        const val BATCH_SIZE = 500

        private const val DAY_MILLIS = 86_400_000L

        /** How much guide to ask a media server for: enough for a week's reminders and recordings. */
        private const val SERVER_GUIDE_DAYS = 7

        /** The maker of the tuners asks for 20 to 28 hours between two downloads. */
        private val TUNER_GUIDE_MILLIS = TimeUnit.HOURS.toMillis(20)

        /** What is on now began a while ago, and a server is asked for what ends after a time. */
        private const val SERVER_GUIDE_PAST_MILLIS = 2 * 3_600_000L

        /** How far ahead the guide window reaches — a day and a bit of the next. */
        private const val GUIDE_LOOKAHEAD_DAYS = 2

        /**
         * How fresh a feed has to be for a background sync to skip it, for the viewer's chosen
         * refresh interval. A little under the interval itself: WorkManager runs periodic work
         * a few minutes either side of its period, and a run that lands early would otherwise find
         * every feed "still fresh" and leave the guide a whole extra period old.
         */
        fun refreshIntervalMillis(hours: Int): Long =
            TimeUnit.HOURS.toMillis(hours.coerceAtLeast(1).toLong()) * 9 / 10

        /**
         * The curated built-in list. Criteria for being here: free, no key or signup,
         * openly licensed or explicitly public, and reachable as plain XMLTV(.gz).
         * All ship disabled; the user turns on the one for where they live.
         *
         * The UK Freeview entry is GPL-3.0 (same licence as OpenTV), regenerated every
         * 12 h, ~270 channels with logos — verified working before it earned this slot.
         *
         * The epgshare01 files are numbered per country, and the host renumbers them when
         * it regroups a feed: the US and Canadian ones moved from 1 to 2. A stale number
         * is a 404, and the settings screen can only say so — so the numbers here are
         * checked against the server's own index, which also lists the current date and
         * size of every file.
         */
        /** A region needs at least this many prefixed channels before we act on it. */
        const val MIN_CHANNELS_FOR_AUTO_REGION = 5

        /** Region tag (as providers write it) → built-in feed name to auto-enable. */
        val REGION_TO_FEED: Map<String, String> = mapOf(
            "UK" to "UK — Freeview (free-to-air)",
            "GB" to "UK — Freeview (free-to-air)",
            "US" to "USA — epgshare01",
            "USA" to "USA — epgshare01",
            "CA" to "Canada — epgshare01",
            "AU" to "Australia — epgshare01",
            "AUS" to "Australia — epgshare01",
        )

        val BUILT_IN_FEEDS: List<Pair<String, String>> = listOf(
            "UK — Freeview (free-to-air)" to
                "https://raw.githubusercontent.com/dp247/Freeview-EPG/master/epg.xml",
            "UK — epgshare01 (Sky lineup)" to
                "https://epgshare01.online/epgshare01/epg_ripper_UK1.xml.gz",
            "USA — epgshare01" to
                "https://epgshare01.online/epgshare01/epg_ripper_US2.xml.gz",
            "Canada — epgshare01" to
                "https://epgshare01.online/epgshare01/epg_ripper_CA2.xml.gz",
            "Australia — epgshare01" to
                "https://epgshare01.online/epgshare01/epg_ripper_AU1.xml.gz",
        )
    }
}
