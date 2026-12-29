/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import app.opentv.data.antenna.isAntenna
import android.content.Context
import app.opentv.core.AppSettings
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.SeriesRule
import app.opentv.data.db.ChannelDao
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.repo.EpgRepository
import app.opentv.data.repo.RecordingRepository
import app.opentv.data.repo.SourceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Turns "record this" into a running capture: it creates the [Recording] row, works out where the
 * file goes and which URL to pull, then hands off to [RecordingService] to do the actual byte
 * copy in the foreground so it survives the user leaving the player or the screen going dark.
 */
class RecordingEngine(
    private val appContext: Context,
    private val repo: RecordingRepository,
    private val sources: SourceRepository,
    private val settings: AppSettings,
    private val channelDao: ChannelDao,
    private val epgRepository: EpgRepository,
) {

    /**
     * Held while alarms are brought in line with the recording switch, and while series links
     * book: each of them reads the switch and acts on it, and two of them interleaved could arm a
     * booking just after the other disarmed everything.
     */
    private val switchLock = Mutex()

    /**
     * Switch presses, applied one at a time in the order they were made, so a quick off-on-off
     * ends with the alarms matching the last press. Never closed: the engine lives as long as the
     * process.
     */
    private val switches = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (press in switches) runCatching { applySwitch() }
        }
    }

    /** Start recording [channel] now. [programme], when given, names and time-bounds the capture. */
    suspend fun startChannel(
        channel: Channel,
        programme: Programme? = null,
        ruleId: Long? = null,
        profileId: Long = settings.activeProfileId.value,
    ): Long {
        // A Record press that was already on its way when recording was switched off.
        if (channel.isAntenna || !settings.recordingEnabled.value) return -1L
        val source = sources.byId(channel.sourceId)
        val ua = source?.userAgent ?: Source.DEFAULT_USER_AGENT
        val now = System.currentTimeMillis()
        val title = programme?.title?.takeIf { it.isNotBlank() } ?: channel.displayName
        val filename = RecordingStorage.fileNameFor(channel.displayName, title, now)
        val locator = RecordingStorage.plannedLocator(appContext, settings, filename)

        val recording = Recording(
            channelId = channel.id,
            sourceId = channel.sourceId,
            channelName = channel.displayName,
            logoUrl = channel.logoUrl,
            title = title,
            description = programme?.description,
            filePath = locator,
            streamUrl = recordUrlFor(channel.streamUrl, source),
            userAgent = ua,
            scheduledStartMillis = programme?.startUtcMillis ?: 0,
            // Keep going past the listed end by the padding, so an overrun isn't cut off.
            scheduledEndMillis = programme?.endUtcMillis
                ?.let { it + settings.recordPadEndMinutes.value.coerceAtLeast(0) * 60_000L } ?: 0,
            startedAtMillis = now,
            status = RecordingStatus.RECORDING,
            seriesRuleId = ruleId,
            profileId = profileId,
        )
        val id = repo.insert(recording)
        RecordingService.start(appContext, id)
        return id
    }

    /**
     * Stop an in-progress recording. If nothing is actually capturing it (the row is a leftover),
     * the service closes the row instead, so "stop" always ends the "recording in progress" state.
     */
    fun stop(recordingId: Long) = RecordingService.stop(appContext, recordingId)

    /**
     * Close every recording that still says "recording" but has no capture behind it, and return
     * how many were closed.
     *
     * While any row is marked RECORDING the guide switches the channel preview off and asks before
     * opening a live channel, to protect a single-connection account. A leftover row therefore
     * makes the app act as if it were recording until the user deletes it. This runs on every app
     * start (a capture never survives its process, so anything unclaimed then is a leftover) and
     * whenever the user stops a recording the capture service knows nothing about.
     *
     * The file is never touched: a recording that saved something becomes a finished recording
     * the user can play, and only one that saved nothing is marked failed.
     */
    suspend fun reconcileOrphans(nowMillis: Long = System.currentTimeMillis()): Int {
        val orphans = RecordingReconciler.orphans(repo.active(), RecordingLiveState::isClaimed)
        var closed = 0
        for (rec in orphans) {
            // Only a file on the box itself can be measured cheaply; NAS and USB report -1.
            val bytesOnDisk = runCatching { RecordingStorage.sizeOf(rec.filePath) }.getOrDefault(-1L)
            val lastWrite = if (bytesOnDisk > 0) {
                runCatching { java.io.File(rec.filePath).lastModified() }.getOrDefault(0L)
            } else {
                0L
            }
            val resolution = RecordingReconciler.resolve(
                recording = rec,
                bytesOnDisk = bytesOnDisk,
                lastWriteMillis = lastWrite,
                nowMillis = nowMillis,
                interruptedMessage = appContext.getString(app.opentv.R.string.rec_error_interrupted),
            )
            // Re-check right before writing: a capture may have claimed this row since it was read.
            if (RecordingLiveState.isClaimed(rec.id)) continue
            if (repo.closeOrphan(rec.id, resolution.status, resolution.endedAtMillis, resolution.bytes, resolution.error)) {
                closed++
            }
        }
        return closed
    }

    /**
     * Record a specific programme: if it's already on, start capturing now (bounded to its end);
     * if it's in the future, book an exact alarm to start it at broadcast time.
     */
    suspend fun recordProgramme(
        channel: Channel,
        programme: Programme,
        ruleId: Long? = null,
        profileId: Long = settings.activeProfileId.value,
    ): Long {
        val now = System.currentTimeMillis()
        return if (programme.startUtcMillis > now + LEAD_MILLIS) {
            scheduleProgramme(channel, programme, ruleId, profileId)
        } else {
            startChannel(channel, programme, ruleId, profileId)
        }
    }

    /** Book a future programme. Creates a SCHEDULED row and arms the alarm. */
    suspend fun scheduleProgramme(
        channel: Channel,
        programme: Programme,
        ruleId: Long? = null,
        profileId: Long = settings.activeProfileId.value,
    ): Long {
        if (channel.isAntenna || !settings.recordingEnabled.value) return -1L
        // Padding: start early and keep going past the listed end, so a late start or an overrun
        // (sport, news) isn't clipped — the Sky-Q behaviour.
        val padStart = settings.recordPadStartMinutes.value.coerceAtLeast(0) * 60_000L
        val padEnd = settings.recordPadEndMinutes.value.coerceAtLeast(0) * 60_000L
        val scheduledStart = programme.startUtcMillis - padStart
        val scheduledEnd = programme.endUtcMillis + padEnd
        // De-dup on the (padded) start, deterministic per airing: a series rule that re-scans, or a
        // double-press of Schedule, mustn't stack a second identical booking. Different quality
        // variants have different channel ids, so recording HD *and* SD of the same show is allowed.
        if (ruleId != null && repo.alreadyBooked(ruleId, channel.id, scheduledStart)) return -1L
        repo.bookingAt(channel.id, scheduledStart)?.let { return it.id }

        // Multi-provider clash fallback: if another recording already owns this window on this
        // channel's provider, record from a *different* provider that has the same channel — two
        // connections, no cut. Falls back to the original channel when there's no free alternate.
        val recordFrom = alternateProviderForClash(channel, scheduledStart, scheduledEnd)
        val source = sources.byId(recordFrom.sourceId)
        val ua = source?.userAgent ?: Source.DEFAULT_USER_AGENT
        val filename = RecordingStorage.fileNameFor(channel.displayName, programme.title, programme.startUtcMillis)
        val locator = RecordingStorage.plannedLocator(appContext, settings, filename)

        val recording = Recording(
            // channelId stays the channel the user picked (keeps de-dup/booking stable); only the
            // provider we pull bytes from may differ.
            channelId = channel.id,
            sourceId = recordFrom.sourceId,
            channelName = channel.displayName,
            logoUrl = channel.logoUrl,
            title = programme.title,
            description = programme.description,
            filePath = locator,
            streamUrl = recordUrlFor(recordFrom.streamUrl, source),
            userAgent = ua,
            scheduledStartMillis = scheduledStart,
            scheduledEndMillis = scheduledEnd,
            status = RecordingStatus.SCHEDULED,
            seriesRuleId = ruleId,
            profileId = profileId,
        )
        val id = repo.insert(recording)
        val armAt = scheduledStart.coerceAtLeast(System.currentTimeMillis() + 1_000L)
        RecordingScheduler.set(appContext, id, armAt)
        // Warn the viewer just before we switch their screen to the recording (single-connection
        // auto-switch); only meaningful when auto-switch is on.
        if (settings.recordAutoSwitch.value) RecordingScheduler.setWarning(appContext, id, armAt)
        return id
    }

    /**
     * Re-attempt a recording the user tapped Retry on. A booking still in the future is simply
     * re-armed; one whose window is on now (or unbounded) starts capturing immediately for what is
     * left; one whose window is entirely in the past cannot be recovered — the broadcast is gone —
     * and stays failed. Returns true when a retry was actually kicked off.
     */
    suspend fun retry(recording: Recording): Boolean {
        val start = recording.scheduledStartMillis
        val decision = RearmPolicy.retry(
            recordingEnabled = settings.recordingEnabled.value,
            startMillis = start,
            endMillis = recording.scheduledEndMillis,
            nowMillis = System.currentTimeMillis(),
            leadMillis = LEAD_MILLIS,
        )
        // What there was of it would be in the way, except on a USB drive, where it is written over.
        if (decision != RearmPolicy.Retry.NONE && !RecordingStorage.isContent(recording.filePath)) {
            withContext(Dispatchers.IO) { RecordingStorage.delete(appContext, settings, recording.filePath) }
        }
        return when (decision) {
            RearmPolicy.Retry.REARM -> {
                repo.setStatus(recording.id, RecordingStatus.SCHEDULED, null)
                RecordingScheduler.set(appContext, recording.id, start)
                true
            }
            RearmPolicy.Retry.START_NOW -> {
                repo.setStatus(recording.id, RecordingStatus.SCHEDULED, null)
                RecordingService.start(appContext, recording.id)
                true
            }
            RearmPolicy.Retry.NONE -> false
        }
    }

    /**
     * Re-arm the exact alarm for every scheduled recording. Alarms are dropped on a force-stop or
     * app update — which the boot receiver does not see — so [app.opentv.OpenTvApp] calls this on
     * each launch. A booking whose start slipped past while the app was dead fires almost at once;
     * one whose whole slot went by is closed as missed rather than fired into an empty file (see
     * [RearmPolicy]). Re-setting an existing alarm is idempotent, so this is safe to run every time.
     */
    suspend fun rearmScheduled() = switchLock.withLock {
        val enabled = settings.recordingEnabled.value
        rearmLocked(
            missedError = appContext.getString(
                if (enabled) app.opentv.R.string.rec_error_missed else app.opentv.R.string.rec_error_missed_off,
            ),
        )
    }

    /** [rearmScheduled] for a caller already holding [switchLock]. */
    private suspend fun rearmLocked(missedError: String) {
        val now = System.currentTimeMillis()
        val scheduled = repo.scheduled()
        val plan = RearmPolicy.plan(scheduled, now)
        val endOf = scheduled.associate { it.id to it.scheduledEndMillis }
        for (id in plan.missed) {
            RecordingScheduler.cancel(appContext, id)
            RecordingScheduler.cancelWarning(appContext, id)
            repo.closeMissed(id, endOf[id] ?: now, missedError)
        }
        // Switched off: the bookings wait, but nothing of theirs may be armed.
        if (!settings.recordingEnabled.value) {
            RecordingScheduler.cancelAll(appContext, plan.arm.map { it.first })
            return
        }
        val autoSwitch = settings.recordAutoSwitch.value
        for ((id, at) in plan.arm) {
            RecordingScheduler.set(appContext, id, at)
            if (autoSwitch) RecordingScheduler.setWarning(appContext, id, at)
        }
    }

    /**
     * Switch the recording feature on or off. The setting changes at once; bringing the captures
     * and alarms in line follows in the background, one press at a time.
     *
     * Off stops whatever is capturing — its file is kept and becomes a finished recording — and
     * disarms every booking without deleting it. On re-arms those bookings and lets the series
     * links book what the guide has revealed since. Either way a booking whose slot went by while
     * recording was off is closed as missed, not fired.
     */
    fun setEnabled(enabled: Boolean) {
        settings.setRecordingEnabled(enabled)
        switches.trySend(Unit)
    }

    /**
     * Bring captures and alarms in line with the switch as it is now. Reads the setting rather
     * than the press that queued this, so a run left behind by a later press does no harm.
     */
    private suspend fun applySwitch() = switchLock.withLock {
        val enabled = settings.recordingEnabled.value
        if (!enabled) {
            repo.active().forEach { stop(it.id) }
            // A capture an alarm has asked for but that has not marked itself started yet is not
            // in the database as recording; the service still has it queued.
            if (RecordingLiveState.anyClaimed()) runCatching { RecordingService.stopAll(appContext) }
            // Nothing left to switch to: drop a pending banner and a pending switch-over.
            app.opentv.core.RecordingSignals.clearImminent()
            app.opentv.core.RecordingSignals.consumeWatch()
        }
        // Whatever ended while this was off was missed because of it.
        rearmLocked(appContext.getString(app.opentv.R.string.rec_error_missed_off))
        if (enabled) rescanLocked()
    }

    /** Cancel a scheduled recording: disarm the alarm (and its pre-warning) and drop the row. */
    suspend fun cancelScheduled(recordingId: Long) {
        RecordingScheduler.cancel(appContext, recordingId)
        RecordingScheduler.cancelWarning(appContext, recordingId)
        repo.delete(recordingId)
    }

    /**
     * Create (or reuse) a series-link rule for this programme's title on this channel, and book
     * every matching future airing already in the guide. Airings beyond the loaded window get
     * picked up by [scheduleMatching] on the next guide refresh.
     */
    suspend fun recordSeries(channel: Channel, programme: Programme, windowProgrammes: List<Programme>): Long {
        if (channel.isAntenna || !settings.recordingEnabled.value) return -1L
        val key = titleKeyOf(programme.title)
        // A title with no letters or digits would match every such title on the channel.
        if (key.isEmpty()) return -1L
        val existing = repo.ruleForChannelTitle(channel.id, key)
        val ruleId = existing?.id ?: repo.addRule(
            SeriesRule(
                channelId = channel.id,
                channelName = channel.displayName,
                titleKey = key,
                title = programme.title,
                createdAtMillis = System.currentTimeMillis(),
            ),
        )
        scheduleMatching(channel, key, ruleId, windowProgrammes, askedFor = programme)
        return ruleId
    }

    /**
     * Remove a series-link rule and cancel every still-scheduled (not-yet-started) airing it booked.
     * Recordings already running or finished are left untouched — only the rule and its future
     * bookings go, so the series simply stops recording from here on (Sky Q "delete series link").
     */
    suspend fun removeSeriesRule(ruleId: Long) {
        repo.scheduled()
            .filter { it.seriesRuleId == ruleId }
            .forEach { cancelScheduled(it.id) }
        repo.deleteRule(ruleId)
    }

    /**
     * Book every airing in [programmes] whose title matches the rule, and each of them once. Where several
     * guides have it, one after the other in [programmes], the first decides on the time. What the rule has
     * of it already is enough, booked, under way or over: a guide that is refreshed in the middle of an
     * episode must not record that a second time. Only a booking for a time that the guide has changed since
     * makes way for one at the new time.
     *
     * @param askedFor the airing that somebody wants right now. If its recording was stopped, it begins again.
     */
    suspend fun scheduleMatching(
        channel: Channel,
        titleKey: String,
        ruleId: Long,
        programmes: List<Programme>,
        askedFor: Programme? = null,
    ) {
        if (titleKey.isEmpty()) return
        val now = System.currentTimeMillis()
        val airings = RecurringRules.once(
            programmes.filter {
                it.endUtcMillis > now &&
                    (RecurringRules.titleKey(it.title) == titleKey || RecurringRules.legacyTitleKey(it.title) == titleKey)
            },
        )
        val padding = RecurringRules.Padding(
            earlyMillis = settings.recordPadStartMinutes.value.coerceAtLeast(0) * 60_000L,
            lateMillis = settings.recordPadEndMinutes.value.coerceAtLeast(0) * 60_000L,
        )
        // One that failed is no reason not to try the rest of it.
        val made = repo.ofRule(ruleId, channel.id).filter { it.status != RecordingStatus.FAILED }
        for (airing in airings) {
            val its = RecurringRules.recordingsOf(airing, airings, made, padding)
            val moved = its.filter { it.status == RecordingStatus.SCHEDULED && !padding.fits(it, airing) }
            val again = airing.startUtcMillis == askedFor?.startUtcMillis
            if ((its - moved.toSet()).any { !again || it.status != RecordingStatus.COMPLETED }) continue
            moved.forEach { cancelScheduled(it.id) }
            recordProgramme(channel, airing, ruleId)
        }
    }

    /**
     * Record [channel] at [programme]'s time every day — or every week on its day, with [weekly] —
     * whatever the guide says is on. Books the next week of slots now; later ones are booked by
     * the rescan after each guide refresh. One already on when the rule is made starts at once.
     */
    suspend fun recordSlot(
        channel: Channel,
        programme: Programme,
        weekly: Boolean,
        windowProgrammes: List<Programme>,
    ): Long {
        if (channel.isAntenna || !settings.recordingEnabled.value) return -1L
        val slot = RecurringRules.slotFor(programme, java.time.ZoneId.systemDefault(), weekly)
        val rule = repo.ruleForChannelSlot(channel.id, slot.startMinute, slot.days) ?: SeriesRule(
            channelId = channel.id,
            channelName = channel.displayName,
            titleKey = "",
            title = programme.title,
            createdAtMillis = System.currentTimeMillis(),
            slotStartMinute = slot.startMinute,
            slotDurationMinutes = slot.durationMinutes,
            slotDays = slot.days,
        ).let { it.copy(id = repo.addRule(it)) }
        scheduleSlots(channel, rule, windowProgrammes, allowStartNow = true)
        return rule.id
    }

    /**
     * Book [rule]'s slots over the coming week. Each booking is named after what the guide has on
     * at that time when it knows, else the rule's own title. A slot already under way is only
     * started when [allowStartNow] (the rule was just made): a rescan mid-slot must not start a
     * second copy of a recording that is already running or was stopped on purpose.
     */
    private suspend fun scheduleSlots(
        channel: Channel,
        rule: SeriesRule,
        programmes: List<Programme>,
        allowStartNow: Boolean,
    ) {
        val now = System.currentTimeMillis()
        val occurrences = RecurringRules.occurrences(rule, now, now + SLOT_HORIZON_MILLIS, java.time.ZoneId.systemDefault())
        for (slot in occurrences) {
            if (slot.startMillis <= now + LEAD_MILLIS && !allowStartNow) continue
            val guide = RecurringRules.programmeAt(programmes, slot.startMillis)
            val airing = Programme(
                feedId = 0,
                epgChannelId = "",
                startUtcMillis = slot.startMillis,
                endUtcMillis = slot.endMillis,
                title = guide?.title?.takeIf { it.isNotBlank() } ?: rule.title,
                description = guide?.description,
            )
            recordProgramme(channel, airing, rule.id)
        }
    }

    /**
     * If [channel]'s own provider is already busy recording during [startMillis]..[endMillis],
     * return a copy of the same channel on a *free* provider so the two recordings don't fight over
     * one connection. Returns [channel] unchanged when its provider is free, when there's only one
     * provider, or when no alternate is directly recordable (a Stalker cmd can't be recorded as-is).
     */
    private suspend fun alternateProviderForClash(channel: Channel, startMillis: Long, endMillis: Long): Channel {
        val busy = busyProviderIds(startMillis, endMillis)
        // Our provider is free this window, or nothing else is booked — no need to move.
        if (channel.sourceId !in busy) return channel
        if (channel.groupKey.isEmpty()) return channel

        val variants = channelDao.variantsInGroup(channel.groupKey)
            .groupBy { it.sourceId }
            .mapNotNull { (_, chans) -> chans.maxByOrNull { it.qualityRank } }

        for (variant in variants) {
            if (variant.sourceId == channel.sourceId || variant.sourceId in busy) continue
            if (variant.streamUrl.isBlank()) continue
            // Only a provider whose stream URL is directly fetchable is usable for a background
            // capture; a Stalker portal needs a per-play create_link the recorder can't do here.
            if (sources.byId(variant.sourceId)?.kind == app.opentv.data.model.SourceKind.STALKER) continue
            return variant
        }
        return channel
    }

    /** Provider ids with a recording scheduled or running that overlaps [startMillis]..[endMillis]. */
    private suspend fun busyProviderIds(startMillis: Long, endMillis: Long): Set<Long> =
        (repo.scheduled() + repo.active())
            .filter { rec ->
                val recEnd = if (rec.scheduledEndMillis > 0) rec.scheduledEndMillis else Long.MAX_VALUE
                rec.scheduledStartMillis < endMillis && startMillis < recEnd
            }
            .map { it.sourceId }
            .toSet()

    /** Loose title match key — case- and punctuation-insensitive, so "Countryfile" == "countryfile". */
    fun titleKeyOf(title: String): String = RecurringRules.titleKey(title)

    /**
     * Re-scan every series-link rule against the freshly-synced guide and book any new matching
     * airings. Run after each EPG refresh, so a weekly show gets its next episode booked as soon
     * as the guide reveals it — not just the airings that happened to be in the window when you
     * first set the rule.
     */
    suspend fun rescanSeriesRules() = switchLock.withLock {
        // Off, the rules are kept but book nothing: bookings made now would only pile up unfired.
        // Checked under the lock, so a switch-off cannot land between the check and the booking.
        if (settings.recordingEnabled.value) rescanLocked()
    }

    /** [rescanSeriesRules] for a caller already holding [switchLock]. */
    private suspend fun rescanLocked() {
        val rules = repo.enabledRules()
        if (rules.isEmpty()) return
        val now = System.currentTimeMillis()
        for (rule in rules) {
            val channel = channelDao.byId(rule.channelId) ?: continue
            // The most trustworthy guide first: it decides what a slot is called, and when an episode begins.
            val upcoming = channel.epgCandidates.distinct().flatMap { epgId -> epgRepository.upcoming(epgId, now, 200) }
            if (rule.isSlot) {
                scheduleSlots(channel, rule, upcoming, allowStartNow = false)
            } else {
                scheduleMatching(channel, rule.titleKey, rule.id, upcoming)
            }
        }
    }

    /**
     * Live Xtream URLs are cached as `.m3u8` (HLS) for playback, but the raw `.ts` MPEG-TS variant
     * is a single continuous body that captures to a directly-playable file with no segment
     * stitching. Any other `.m3u8` is a stream that only exists as HLS — asking its server for a
     * `.ts` gets a 404 — so it is recorded verbatim and the recorder follows the playlist.
     */
    private fun recordUrlFor(streamUrl: String, source: Source?): String {
        val spec = app.opentv.player.StreamSpec.parse(streamUrl)
        if (!spec.url.endsWith(".m3u8")) return streamUrl
        if (source?.kind != SourceKind.XTREAM && !XTREAM_LIVE_URL.matches(spec.url)) return streamUrl
        return spec.copy(url = spec.url.removeSuffix(".m3u8") + ".ts").encode()
    }

    private companion object {
        /** A programme starting within this window counts as "on now" and records immediately. */
        const val LEAD_MILLIS = 20_000L

        /** How far ahead a time-slot rule is booked: a week, so a weekly slot always has its next one. */
        const val SLOT_HORIZON_MILLIS = 7L * 24 * 60 * 60_000L

        /** An M3U playlist exported from an Xtream panel: `host/[live/]user/pass/<number>.m3u8`. */
        val XTREAM_LIVE_URL = Regex("""^https?://[^/]+/(?:live/)?[^/]+/[^/]+/\d+\.m3u8$""")
    }
}
