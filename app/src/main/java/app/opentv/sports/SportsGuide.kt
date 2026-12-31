/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

import app.opentv.core.AppSettings
import app.opentv.data.db.AiringRow
import app.opentv.data.db.ChannelDao
import app.opentv.data.db.GuideLinkRow
import app.opentv.data.db.ProgrammeDao
import app.opentv.data.model.Channel
import app.opentv.data.model.StreamKind
import app.opentv.data.parser.XmltvParser
import app.opentv.data.repo.CatalogRepository
import app.opentv.data.repo.EpgOffsets
import app.opentv.data.repo.ViewerRules
import app.opentv.data.repo.HiddenLanguages
import app.opentv.data.repo.VisibleChannels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/**
 * What the Sports page has to show.
 *
 * @property complete false while only the nearest days have been read.
 */
class SportsSchedule internal constructor(internal val mark: String, val events: List<SportEvent>, val complete: Boolean)

/**
 * The sport in the guide, on the channels the viewer may see.
 *
 * Everything comes from the guide on disk. That can be half a million programmes, so it is read through
 * in the background, today and tomorrow first, and only when there is a reason to: the page is open, or
 * the guide is another than the one that was last looked through.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class SportsGuide(
    private val programmes: ProgrammeDao,
    private val channels: ChannelDao,
    catalog: CatalogRepository,
    private val settings: AppSettings,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    /** How long the guide has to be left alone before it is worth reading again. */
    private val settledMillis: Long = 5_000,
) {
    /**
     * Everything the answer depends on, apart from the time.
     *
     * @property mark the same for the same guide, channels and rules, also after a restart.
     */
    private class Question(val mark: String, val visible: Shown, val offsets: Map<String, Int>, val merged: Boolean)

    /** What the viewer hasn't closed off or hidden. The same [mark] stands for the same rules. */
    private class Shown(val mark: Int, private val channels: VisibleChannels, private val languages: HiddenLanguages?) {
        /** As far as can be told without a channel's name. */
        fun mayShow(link: GuideLinkRow) = channels.shows(link.sourceId, link.categoryId, link.streamId)
        fun shows(channel: Channel) = channels.shows(channel) && languages?.hides(channel) != true
    }

    private val visible: Flow<Shown> =
        combine(ViewerRules.observe(settings), catalog.observeCategories(StreamKind.LIVE), catalog.observeHiddenLanguages(StreamKind.LIVE)) { rules, categories, languages ->
            Shown(rules.hashCode() + (languages?.hashCode() ?: 0), rules.over(categories), languages)
        }

    /** Null while Live TV is switched off. Asked again whenever the guide or a channel changes in any way. */
    private val questions: Flow<Question?> = settings.liveEnabled.flatMapLatest { on ->
        if (!on) return@flatMapLatest flowOf(null)
        combine(
            programmes.observeGuideVersion(),
            channels.observeGuideLinkCount(),
            visible,
            settings.epgOffsets,
            settings.playlistMode,
        ) { guide, links, visible, offsets, mode ->
            Question("$guide/$links/${visible.mark}/${offsets.hashCode()}", visible, offsets, mode == AppSettings.PlaylistMode.MERGED)
        }
    }

    /** Null until the guide has been read. The last answer is kept for a while after the page is closed. */
    val schedule: StateFlow<SportsSchedule?> = combine(
        flow {
            var asked = false
            // A guide is written in hundreds of steps: the first question is answered at once, the next
            // when the writing has stopped.
            emitAll(questions.debounce { if (asked) settledMillis else 0L.also { asked = true } })
        }.flatMapLatest { question ->
            if (question == null) flowOf(SportsSchedule("", emptyList(), complete = true)) else read(question)
        },
        // What has just been locked has to go at once, not when the guide has been read again.
        visible,
    ) { schedule, visible ->
        SportsSchedule(schedule.mark, schedule.events.mapNotNull { it.on(visible::shows) }, schedule.complete)
    }.stateIn(scope, SharingStarted.WhileSubscribed(STOP_AFTER_MILLIS, FORGET_AFTER_MILLIS), null)

    /** Whether there is any sport to show, which decides whether Live TV has an entry for it. */
    val offered: StateFlow<Boolean> = questions.distinctUntilChanged { old, new -> old?.mark == new?.mark }.transformLatest { question ->
        // Until there is a new answer the last one stands: the entry shouldn't come and go with every start.
        emit(question != null && lastKnown())
        if (question == null) return@transformLatest
        if (question.mark != settings.sportsGuideMark) {
            delay(settledMillis)
        } else if (lastKnown() || settings.sportsUntilMillis == 0L) {
            return@transformLatest
        }
        settings.sportsUntilMillis = lookForSport(question)
        settings.sportsGuideMark = question.mark
        emit(lastKnown())
    }.flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(STOP_AFTER_MILLIS), settings.liveEnabled.value && lastKnown())

    private fun lastKnown(): Boolean = clock() < settings.sportsUntilMillis

    /**
     * Until when the guide has sport, going by the first of it that turns up: there may be more after that.
     * 0 if there is none. This is asked after every update of the guide, also for viewers who never open the page.
     */
    private suspend fun lookForSport(question: Question): Long {
        val links = linksFor(question)
        val airings = airingsOn(links, question)
        var until = 0L
        airings.readUntil(DAYS_AHEAD) {
            // What is only in a guide that no channel goes by isn't on the page either.
            until = eventsOf(airings, links, question).maxOfOrNull { it.endMillis } ?: 0
            until > 0
        }
        return until
    }

    private suspend fun linksFor(question: Question): List<GuideLinkRow> =
        channels.guideLinks().filter(question.visible::mayShow)

    private fun airingsOn(links: List<GuideLinkRow>, question: Question) =
        Airings(wanted = links.flatMapTo(HashSet()) { it.epgCandidates }, question.offsets)

    private fun read(question: Question): Flow<SportsSchedule> = flow {
        val links = linksFor(question)
        val airings = airingsOn(links, question)
        airings.readUntil(NEAR_DAYS)
        // An older answer stands until the new one is whole, or the later days would go and come back.
        if (schedule.value == null) {
            emit(SportsSchedule(question.mark, eventsOf(airings, links, question), complete = false))
        }
        airings.readUntil(DAYS_AHEAD)
        emit(SportsSchedule(question.mark, eventsOf(airings, links, question), complete = true))
    }.flowOn(Dispatchers.Default)

    private suspend fun eventsOf(airings: Airings, links: List<GuideLinkRow>, question: Question): List<SportEvent> {
        val merged = question.merged
        val sporting = airings.found.mapTo(HashSet()) { it.guideId }
        val showing = links.filter { link -> link.epgCandidates.any { it in sporting } }
        // The best copy of a channel often has no guide of its own and goes by another copy's.
        val keys = if (merged) showing.mapTo(HashSet()) { it.groupKey }.apply { remove("") } else emptySet()
        val all = (showing + links.filter { it.groupKey in keys }).distinctBy { it.id }
        // A channel goes by the first of its guides that has anything on, sport or not.
        val others = all.flatMapTo(HashSet()) { it.epgCandidates } - sporting
        val withProgrammes = HashSet(sporting)
        // Whether it is over goes by the corrected times, as in the guide itself.
        for ((shift, guides) in others.groupBy { EpgOffsets.millisFor(airings.offsets, it) }) {
            for (some in guides.chunked(VALUES_AT_ONCE)) withProgrammes += programmes.withProgrammes(some, clock() - shift)
        }
        val rows = all.map { it.id }.chunked(VALUES_AT_ONCE).flatMap { channels.byIds(it) }.filter(question.visible::shows)
        return sportEvents(airings.found, carriersOf(rows, withProgrammes, merged), rawNames = !merged)
    }

    /** One reading of the guide for the sport on the [wanted] guide channels. */
    private inner class Airings(private val wanted: Set<String>, val offsets: Map<String, Int>) {
        var found = ArrayList<SportAiring>()
            private set

        private val now = clock()

        // Corrected times can be hours away from the ones on disk.
        private val spread = EpgOffsets.maxSpreadMillis(offsets)
        private var readUntil = Long.MIN_VALUE

        /** Reads on from where it got to, to [days] from now, unless what has been [found] so far [isEnough]. */
        suspend fun readUntil(days: Int, isEnough: suspend () -> Boolean = { false }) {
            val from = readUntil
            var until = now + days * DAY_MILLIS + spread
            readUntil = until
            var next = 0L
            while (wanted.isNotEmpty()) {
                val start = programmes.nextId(next - 1) ?: break
                next = start + ROWS_AT_ONCE
                val before = found.size
                readPart(start, next - 1, from, until)
                if (found.size > before && isEnough()) return
                if (found.size > MOST_AIRINGS * 3 / 2) until = minOf(until, keepSoonest())
            }
            keepSoonest()
        }

        private suspend fun readPart(first: Long, last: Long, from: Long, until: Long) {
            // Which categories are sport shows as they turn up. From then on the others stay on the disk.
            for (row in programmes.airingsNotFiledUnder(notSport, first, last, now - spread, from, until, ABOUT_LENGTH)) {
                val filing = filingOf(row.category)
                if (filing.kind == Filing.Kind.SPORT) add(row, filing)
            }
            val ids = programmes.unfiledTitles(sayNothing, first, last, now - spread, from, until)
                .filter { SportsDetector.spot(Filing.UNFILED, it.title) != null }.map { it.id }
            for (some in ids.chunked(VALUES_AT_ONCE)) programmes.airings(some, ABOUT_LENGTH).forEach { add(it, Filing.UNFILED) }
        }

        private val filings = HashMap<String?, Filing>()
        private val notSport = ArrayList<String>()
        private val sayNothing = ArrayList<String>()

        private fun filingOf(category: String?): Filing = filings.getOrPut(category) {
            SportsDetector.fileUnder(category).also { filing ->
                if (category == null || filing.kind == Filing.Kind.SPORT) return@also
                if (notSport.size < VALUES_AT_ONCE) notSport += category
                if (filing.kind == Filing.Kind.UNFILED && sayNothing.size < VALUES_AT_ONCE) sayNothing += category
            }
        }

        private fun add(row: AiringRow, filing: Filing) {
            if (row.epgChannelId !in wanted || row.title == XmltvParser.UNTITLED) return
            val shift = EpgOffsets.millisFor(offsets, row.epgChannelId)
            val end = row.endUtcMillis + shift
            if (end <= now || end <= row.startUtcMillis + shift) return
            val told = SportsDetector.spot(filing, row.title) ?: return
            val about = row.about?.trim()?.takeIf { it.isNotEmpty() && told.precision != Precision.SIDES }
            val sides = if (about != null && told.precision == Precision.VAGUE) SportsDetector.sidesIn(about) else null
            found += SportAiring(
                guideId = row.epgChannelId,
                startMillis = row.startUtcMillis + shift,
                endMillis = end,
                title = row.title,
                about = about,
                sighting = if (sides != null) told.copy(subject = sides, precision = Precision.SIDES) else told,
            )
        }

        /**
         * Two guides can have the same channel, and a guide more sport than anyone will scroll through.
         * Returns how far ahead it is still worth looking.
         */
        private fun keepSoonest(): Long {
            found.sortBy { it.startMillis }
            val seen = HashSet<Pair<String, Long>>()
            found.removeAll { !seen.add(it.guideId to it.startMillis) }
            if (found.size <= MOST_AIRINGS) return Long.MAX_VALUE
            found = ArrayList(found.subList(0, MOST_AIRINGS))
            return found.last().startMillis + spread
        }
    }

    companion object {
        private const val DAY_MILLIS = 24 * 60 * 60_000L

        /** Today and tomorrow, whatever the hour. */
        private const val NEAR_DAYS = 2

        /** As far as guides go. Beyond it there are only mistakes. */
        private const val DAYS_AHEAD = 14

        private const val ROWS_AT_ONCE = 10_000

        /** SQLite on older Android takes 999 values in a query. */
        private const val VALUES_AT_ONCE = 900

        /** Several days of every sports channel in the world, and a few megabytes. */
        internal const val MOST_AIRINGS = 20_000

        /** Two lines on a wide screen. */
        private const val ABOUT_LENGTH = 160

        private const val STOP_AFTER_MILLIS = 60_000L
        private const val FORGET_AFTER_MILLIS = 30 * 60_000L
    }
}
