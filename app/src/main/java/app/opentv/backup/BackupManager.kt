/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.backup

import android.content.Context
import android.util.Log
import app.opentv.BuildConfig
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Reminder
import app.opentv.data.model.SeriesRule
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.repo.EpgRepository
import app.opentv.multiview.MultiviewSnapshot
import app.opentv.multiview.MultiviewStore
import app.opentv.multiview.SavedMultiview
import app.opentv.reminders.Reminders
import app.opentv.sync.SyncEngine
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Writes a [BackupFile] from this install, and puts one back.
 *
 * ## Restoring onto an empty box
 *
 * Most of a backup is about channels, and on a new box there are none yet: they arrive when each
 * provider's list is downloaded, which can take minutes for a big one, and not at all for a
 * provider waiting for its login to be typed in. So a restore happens in two halves:
 *
 * 1. At once: providers, guides and settings are written, and each provider that can sign in has
 *    its channel list downloaded ([syncCatalogue]).
 * 2. Whenever channels exist: favourites, hidden and renamed channels, picked guides, the favourite
 *    order, reminders, recurring recordings, saved multiviews and film history are applied by
 *    matching provider and stream id. What
 *    cannot be matched yet is kept in a small pending file and tried again after every background
 *    sync, and when a login is typed in or films are loaded ([applyPending]), until its provider
 *    has loaded or it is clearly gone.
 *
 * The dependencies are passed in rather than looked up, so the round trip is tested against an
 * in-memory database.
 */
class BackupManager(
    private val db: OpenTvDatabase,
    private val settings: AppSettings,
    private val epg: EpgRepository,
    private val pendingFile: File,
    /** Downloads one provider's channel list. */
    private val syncCatalogue: suspend (Source) -> Unit,
    /**
     * Stores a playlist's channels from the backup's copy, as if they had just been downloaded. Used
     * for a restored playlist whose own download failed (#129).
     */
    private val restoreChannels: suspend (Source, List<Channel>) -> Unit = { _, _ -> },
    /** Arms a restored reminder's alarm. */
    private val armReminder: (Reminder) -> Unit,
    /** Film/episode favourites and history, via the device-sync bundle. Null leaves them out. */
    private val vodState: VodState? = null,
    /** Saved multiviews. Null leaves them out. */
    private val multiviews: MultiviewStore? = null,
    /** Books the airings of recurring recordings a restore has just added. */
    private val onRulesRestored: suspend () -> Unit = {},
    private val appVersion: String = "",
) {

    /** Film favourites and watch history, carried in the device-sync bundle's own format. */
    interface VodState {
        suspend fun gather(): String
        suspend fun apply(bundleJson: String)
    }

    data class RestoreReport(
        val providersAdded: Int,
        val providersReused: Int,
        val providersNeedingLogin: List<String>,
        val settingsRestored: Int,
        val channelChoicesApplied: Int,
        val remindersRestored: Int,
        val recordingRulesRestored: Int,
        val multiviewsRestored: Int,
        /** Channel choices waiting for a provider's channel list (applied by a later sync). */
        val waiting: Int,
        /** Playlists whose download failed here, so their channels came from the backup's copy. */
        val providersFromCopy: List<String> = emptyList(),
    )

    // ---- Export --------------------------------------------------------------------------------

    suspend fun export(includeCredentials: Boolean, nowMillis: Long = System.currentTimeMillis()): BackupFile =
        withContext(Dispatchers.IO) {
            val sources = db.sources().observeAll().first()
            val sourceIds = sources.map { it.id }.toSet()
            val channels = db.channels().withViewerChoices().filter { it.sourceId in sourceIds }
            val favouriteOrder = settings.favouriteOrder.value
            val ordered = if (favouriteOrder.isEmpty()) emptyList()
            else db.channels().byIds(favouriteOrder).associateBy { it.id }.let { byId ->
                favouriteOrder.mapNotNull { id -> byId[id]?.let { BackupChannelRef(it.sourceId, it.streamId) } }
            }
            val reminders = db.reminders().upcoming(nowMillis).mapNotNull { r ->
                val channel = db.channels().byIds(listOf(r.channelId)).firstOrNull() ?: return@mapNotNull null
                BackupReminder(
                    sourceRef = channel.sourceId, streamId = channel.streamId, channelName = r.channelName,
                    logoUrl = r.logoUrl, title = r.title, startUtcMillis = r.startUtcMillis,
                    endUtcMillis = r.endUtcMillis, autoTune = r.autoTune,
                )
            }
            val rules = db.seriesRules().observeAll().first().mapNotNull { rule ->
                val channel = db.channels().byIds(listOf(rule.channelId)).firstOrNull() ?: return@mapNotNull null
                if (channel.sourceId !in sourceIds) return@mapNotNull null
                BackupRecordingRule(
                    sourceRef = channel.sourceId, streamId = channel.streamId, channelName = rule.channelName,
                    titleKey = rule.titleKey, title = rule.title, createdAtMillis = rule.createdAtMillis,
                    enabled = rule.enabled, slotStartMinute = rule.slotStartMinute,
                    slotDurationMinutes = rule.slotDurationMinutes, slotDays = rule.slotDays,
                )
            }
            val savedMultiviews = multiviews?.saved?.value.orEmpty().mapNotNull { saved ->
                val ids = saved.snapshot.channelIds
                val byId = db.channels().byIds(ids).filter { it.sourceId in sourceIds }.associateBy { it.id }
                val refs = ids.mapNotNull { id -> byId[id]?.let { BackupChannelRef(it.sourceId, it.streamId) } }
                if (refs.isEmpty()) null
                else BackupMultiview(saved.name, saved.snapshot.layout, refs, saved.snapshot.focused, saved.snapshot.corner, saved.snapshot.position)
            }
            val feeds = db.epgFeeds().all().mapNotNull { feed ->
                when {
                    feed.builtIn -> BackupFeed(name = feed.name, builtIn = true, enabled = feed.enabled)
                    feed.url != null && !includeCredentials && BackupCodec.looksLikeItHasLogin(feed.url) -> null
                    feed.url != null -> BackupFeed(
                        name = feed.name,
                        url = feed.url,
                        enabled = feed.enabled,
                        providerRef = feed.providerSourceId?.takeIf { it in sourceIds },
                    )
                    // A provider's own guide is re-created with the provider.
                    else -> null
                }
            }
            BackupFile(
                createdAtMillis = nowMillis,
                appVersion = appVersion,
                includesCredentials = includeCredentials,
                sources = sources.map { source ->
                    val exported = BackupCodec.exportSource(source, includeCredentials)
                    if (!BackupCodec.mayCopyChannels(source, includeCredentials)) return@map exported
                    val channels = db.channels().forSource(source.id).sortedBy { it.sortIndex }
                    exported.copy(streams = (if (includeCredentials) channels else BackupCodec.withoutLogins(channels)).map(BackupCodec::exportStream))
                },
                feeds = feeds,
                preferences = BackupCodec.exportPreferences(settings.rawPreferences(), includeCredentials),
                channels = channels.map {
                    BackupChannel(it.sourceId, it.streamId, it.favourite, it.hidden, it.customName, it.epgOverrideId)
                },
                favouriteOrder = ordered,
                reminders = reminders,
                recordingRules = rules,
                multiviews = savedMultiviews,
                vodBundle = vodState?.let { runCatching { it.gather() }.getOrNull() },
            )
        }

    // ---- Restore -------------------------------------------------------------------------------

    suspend fun restore(file: BackupFile, nowMillis: Long = System.currentTimeMillis()): RestoreReport =
        withContext(Dispatchers.IO) {
            // 1. Providers: reuse one already here, otherwise add it.
            val existing = db.sources().observeAll().first()
            val idMap = HashMap<Long, Long>()
            var added = 0
            var reused = 0
            val needLogin = ArrayList<String>()
            val copies = HashMap<Long, List<BackupStream>>()
            for (backup in file.sources) {
                // Each of them once: two logins at one provider look the same in a backup without logins.
                val match = existing.firstOrNull { it.id !in idMap.values && BackupCodec.sameProvider(it, backup) }
                if (match != null) {
                    idMap[backup.ref] = match.id
                    reused++
                } else {
                    val id = db.sources().insert(BackupCodec.restoreSource(backup))
                    idMap[backup.ref] = id
                    if (backup.streams.isNotEmpty()) copies[id] = backup.streams
                    added++
                    if (backup.credentialsOmitted) {
                        needLogin += backup.name
                        // One that was off anyway stays off.
                        if (backup.enabled) settings.providersWithoutLogin += id
                    }
                }
            }

            // 2. Guides: the built-ins by name, the viewer's own URLs as they were.
            epg.ensureFeeds()
            val feedsHere = db.epgFeeds().all()
            for (feed in file.feeds) {
                if (feed.builtIn) {
                    feedsHere.firstOrNull { it.builtIn && it.name == feed.name }
                        ?.let { epg.setFeedEnabled(it.id, feed.enabled) }
                } else if (feed.url != null) {
                    epg.addCustomFeed(feed.name, feed.url, feed.providerRef?.let(idMap::get))
                    if (!feed.enabled) db.epgFeeds().byUrl(feed.url)?.let { epg.setFeedEnabled(it.id, false) }
                }
            }

            // 3. Settings.
            val prefs = BackupCodec.restorePreferences(file.preferences, idMap, here = settings.rawPreferences())
            settings.writeRawPreferences(prefs)

            // 4. Channel lists for every provider that can sign in, then everything keyed to them.
            //    A playlist that can't be downloaded here gets its channels from the backup's copy.
            val fromCopy = ArrayList<String>()
            for ((old, new) in idMap) {
                val source = db.sources().byId(new) ?: continue
                if (!source.enabled || source.lastCatalogSyncMillis > 0) continue
                runCatching { syncCatalogue(source) }
                    .onFailure { Log.w(TAG, "Channel list for restored provider ${source.name} failed: ${it.message}") }
                val copy = copies[new]
                if (copy != null && (db.sources().byId(new)?.lastCatalogSyncMillis ?: 1L) == 0L) {
                    runCatching {
                        restoreChannels(source, copy.mapIndexed { i, s -> BackupCodec.restoreStream(s, new, i) })
                        fromCopy += source.name
                    }.onFailure { Log.w(TAG, "Backup copy of ${source.name}'s channels failed: ${it.message}") }
                }
                Log.i(TAG, "Restored provider $old -> $new")
            }
            val pending = Pending(
                createdAtMillis = nowMillis,
                channels = file.channels.mapNotNull { c -> idMap[c.sourceRef]?.let { c.copy(sourceRef = it) } },
                favouriteOrder = file.favouriteOrder.mapNotNull { r -> idMap[r.sourceRef]?.let { r.copy(sourceRef = it) } },
                reminders = file.reminders.mapNotNull { r -> idMap[r.sourceRef]?.let { r.copy(sourceRef = it) } },
                recordingRules = file.recordingRules.mapNotNull { r -> idMap[r.sourceRef]?.let { r.copy(sourceRef = it) } },
                multiviews = file.multiviews.mapNotNull { m ->
                    // A tile whose provider was not restored is left out; the rest of the multiview comes back.
                    val refs = m.channels.mapNotNull { r -> idMap[r.sourceRef]?.let { r.copy(sourceRef = it) } }
                    if (refs.isEmpty()) null else m.copy(channels = refs)
                },
                vodBundle = file.vodBundle,
            )
            val outcome = apply(pending, nowMillis)
            // Nothing in the bundle says whose films it is about. If some are still to come, it goes in once more then.
            val filmsToCome = idMap.values.filter { id ->
                db.sources().byId(id)?.let { it.kind.hasVod && it.lastCatalogSyncMillis == 0L } ?: false
            }
            save(
                if (filmsToCome.isEmpty() || file.vodBundle == null) outcome.left
                else (outcome.left ?: Pending(nowMillis)).copy(vodBundle = file.vodBundle, vodWaitsFor = filmsToCome),
            )
            if (outcome.rulesApplied > 0) runCatching { onRulesRestored() }

            RestoreReport(
                providersAdded = added,
                providersReused = reused,
                providersNeedingLogin = needLogin,
                providersFromCopy = fromCopy,
                settingsRestored = prefs.size,
                channelChoicesApplied = outcome.channelsApplied,
                remindersRestored = outcome.remindersApplied,
                recordingRulesRestored = outcome.rulesApplied,
                multiviewsRestored = outcome.multiviewsApplied,
                waiting = outcome.left?.channels?.size ?: 0,
            )
        }

    /**
     * Applies whatever a restore could not yet, now that more channel lists may have loaded. Without [films],
     * film favourites and history go on waiting: where a provider's films aren't here yet, they would be lost.
     */
    suspend fun applyPending(nowMillis: Long = System.currentTimeMillis(), films: Boolean = true): Int =
        withContext(Dispatchers.IO) {
            // A refresh in the background may be at it as well.
            oneAtATime.withLock {
                val pending = load() ?: return@withContext 0
                if (nowMillis - pending.createdAtMillis > PENDING_LIFETIME_MILLIS) {
                    save(null)
                    return@withContext 0
                }
                val outcome = apply(pending, nowMillis, films)
                save(outcome.left)
                outcome.channelsApplied + outcome.remindersApplied + outcome.rulesApplied + outcome.multiviewsApplied
            }
        }

    fun hasPending(): Boolean = pendingFile.isFile

    private data class Outcome(
        val channelsApplied: Int,
        val remindersApplied: Int,
        val rulesApplied: Int,
        val multiviewsApplied: Int,
        val left: Pending?,
    )

    /**
     * One pass over [pending]. An entry whose channel is found is applied; one whose provider has
     * never loaded its list waits; one whose provider is gone, or loaded without that channel, is
     * dropped — it is not coming.
     */
    private suspend fun apply(pending: Pending, nowMillis: Long, films: Boolean = true): Outcome {
        val channelDao = db.channels()
        val sources = HashMap<Long, Source?>()
        suspend fun source(id: Long) = sources.getOrPut(id) { db.sources().byId(id) }
        suspend fun waits(sourceId: Long): Boolean = source(sourceId)?.let { it.lastCatalogSyncMillis == 0L } ?: false

        var applied = 0
        val waitingChannels = ArrayList<BackupChannel>()
        for (c in pending.channels) {
            val channel = channelDao.bySourceStream(c.sourceRef, c.streamId)
            if (channel == null) {
                if (waits(c.sourceRef)) waitingChannels += c
                continue
            }
            if (c.favourite && !channel.favourite) channelDao.setFavourite(channel.id, true)
            if (c.hidden && !channel.hidden) channelDao.setHidden(channel.id, true)
            if (c.customName != null && channel.customName == null) channelDao.setCustomName(channel.id, c.customName)
            if (c.epgOverrideId != null && channel.epgOverrideId == null) channelDao.setEpgOverride(channel.id, c.epgOverrideId)
            applied++
        }

        var reminders = 0
        val waitingReminders = ArrayList<BackupReminder>()
        for (r in pending.reminders) {
            if (r.startUtcMillis <= nowMillis) continue
            val channel = channelDao.bySourceStream(r.sourceRef, r.streamId)
            if (channel == null) {
                if (waits(r.sourceRef)) waitingReminders += r
                continue
            }
            if (db.reminders().forProgramme(channel.id, r.startUtcMillis) != null) continue
            val reminder = Reminder(
                channelId = channel.id, channelName = r.channelName, logoUrl = r.logoUrl, title = r.title,
                startUtcMillis = r.startUtcMillis, endUtcMillis = r.endUtcMillis, autoTune = r.autoTune,
                createdAtMillis = nowMillis,
            )
            val id = db.reminders().insert(reminder)
            armReminder(reminder.copy(id = id))
            reminders++
        }

        var rules = 0
        val waitingRules = ArrayList<BackupRecordingRule>()
        for (r in pending.recordingRules) {
            val channel = channelDao.bySourceStream(r.sourceRef, r.streamId)
            if (channel == null) {
                if (waits(r.sourceRef)) waitingRules += r
                continue
            }
            val ruleDao = db.seriesRules()
            val duplicate = if (r.slotStartMinute != null) {
                ruleDao.forChannelSlot(channel.id, r.slotStartMinute, r.slotDays)
            } else {
                ruleDao.forChannelTitle(channel.id, r.titleKey)
            }
            if (duplicate != null) continue
            ruleDao.insert(
                SeriesRule(
                    channelId = channel.id, channelName = r.channelName, titleKey = r.titleKey, title = r.title,
                    createdAtMillis = r.createdAtMillis, enabled = r.enabled, slotStartMinute = r.slotStartMinute,
                    slotDurationMinutes = r.slotDurationMinutes, slotDays = r.slotDays,
                ),
            )
            rules++
        }

        // A multiview is put back whole, so it waits until every one of its providers has loaded;
        // a tile whose channel is then missing is left out rather than holding the rest back.
        var multiviewsApplied = 0
        val waitingMultiviews = ArrayList<BackupMultiview>()
        for (m in pending.multiviews) {
            val store = multiviews ?: break
            if (m.channels.any { waits(it.sourceRef) }) {
                waitingMultiviews += m
                continue
            }
            val ids = m.channels.mapNotNull { channelDao.bySourceStream(it.sourceRef, it.streamId)?.id }.distinct()
            if (ids.isEmpty()) continue
            val snapshot = MultiviewSnapshot(m.layout, ids, m.focused.coerceIn(0, ids.size - 1), m.corner, m.position)
            if (store.addIfAbsent(SavedMultiview(m.name, snapshot))) multiviewsApplied++
        }

        // The favourite order and film history are applied once nothing is waiting, so the order
        // is not written half-resolved and the history is not merged into an empty catalogue.
        val everythingLoaded = waitingChannels.isEmpty() && waitingReminders.isEmpty() &&
            pending.favouriteOrder.none { waits(it.sourceRef) }
        var orderLeft = pending.favouriteOrder
        var vodLeft = pending.vodBundle
        if (everythingLoaded) {
            if (orderLeft.isNotEmpty() && settings.favouriteOrder.value.isEmpty()) {
                val ids = orderLeft.mapNotNull { channelDao.bySourceStream(it.sourceRef, it.streamId)?.id }
                if (ids.isNotEmpty()) settings.setFavouriteOrder(ids)
            }
            orderLeft = emptyList()
            if (films && pending.vodWaitsFor.none { waits(it) }) {
                vodLeft?.let { bundle -> vodState?.let { runCatching { it.apply(bundle) } } }
                vodLeft = null
            }
            // The next start sees which of them are listed. Until then the restored settings aren't in force.
            settings.favouritesMayBeDoubled = true
        }

        val left = Pending(
            pending.createdAtMillis, waitingChannels, orderLeft, waitingReminders, waitingRules,
            waitingMultiviews, vodLeft, pending.vodWaitsFor,
        )
        return Outcome(applied, reminders, rules, multiviewsApplied, left.takeUnless { it.isEmpty() })
    }

    @Serializable
    private data class Pending(
        val createdAtMillis: Long,
        val channels: List<BackupChannel> = emptyList(),
        val favouriteOrder: List<BackupChannelRef> = emptyList(),
        val reminders: List<BackupReminder> = emptyList(),
        val recordingRules: List<BackupRecordingRule> = emptyList(),
        val multiviews: List<BackupMultiview> = emptyList(),
        val vodBundle: String? = null,
        /** The providers that had not loaded when the backup came in, and that [vodBundle] may be about. */
        val vodWaitsFor: List<Long> = emptyList(),
    ) {
        fun isEmpty() = channels.isEmpty() && favouriteOrder.isEmpty() && reminders.isEmpty() &&
            recordingRules.isEmpty() && multiviews.isEmpty() && vodBundle == null
    }

    private fun load(): Pending? =
        runCatching { pendingJson.decodeFromString(Pending.serializer(), pendingFile.readText()) }.getOrNull()

    private fun save(pending: Pending?) {
        if (pending == null) {
            pendingFile.delete()
        } else {
            pendingFile.parentFile?.mkdirs()
            pendingFile.writeText(pendingJson.encodeToString(Pending.serializer(), pending))
        }
    }

    companion object {
        private const val TAG = "Backup"

        /** A provider whose login is never typed in should not keep a restore waiting for ever. */
        private const val PENDING_LIFETIME_MILLIS = 30L * 24 * 60 * 60 * 1000

        private val pendingJson = Json { ignoreUnknownKeys = true }

        private val oneAtATime = Mutex()

        /** The app's own wiring: the real database, catalogue sync, alarms and device sync. */
        fun from(context: Context): BackupManager {
            val graph = ServiceLocator.get(context)
            val app = context.applicationContext
            return BackupManager(
                db = graph.database,
                settings = graph.settings,
                epg = graph.epgRepository,
                pendingFile = File(app.noBackupFilesDir, "backup_pending.json"),
                syncCatalogue = { source -> graph.catalogRepository.sync(source, System.currentTimeMillis()) },
                restoreChannels = { source, channels ->
                    graph.catalogRepository.storePlaylistCopy(source, channels, System.currentTimeMillis())
                },
                armReminder = { reminder -> Reminders.arm(app, reminder) },
                vodState = object : VodState {
                    private val engine = SyncEngine(graph)
                    override suspend fun gather(): String = engine.encode(engine.gather().forBackup())
                    // Up to 0.16.2 the whole bundle went into the file.
                    override suspend fun apply(bundleJson: String) { engine.apply(engine.decode(bundleJson).forBackup()) }
                },
                multiviews = MultiviewStore.get(app),
                onRulesRestored = { graph.recordingEngine.rescanSeriesRules() },
                appVersion = BuildConfig.VERSION_NAME,
            )
        }
    }
}
