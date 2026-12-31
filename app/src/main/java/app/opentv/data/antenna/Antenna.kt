/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.antenna

import android.content.Context
import android.content.pm.PackageManager
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.room.withTransaction
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.ChannelNumber
import app.opentv.data.model.Programme
import app.opentv.data.model.StreamKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Room generates positive IDs for network sources and guide feeds. The local input has no
// credentials, network sync, backup provider or editable playlist.
internal const val ANTENNA_ID = -2L

/**
 * The tuner's stations that Android doesn't have at the moment. They are in no list, but keep their row and with it what
 * the viewer has chosen for them: a scan takes every station away before it finds them again, a stick can be unplugged,
 * and a channel locked on the TV for an evening.
 */
internal const val ANTENNA_AWAY_ID = -3L

internal const val READ_LISTINGS = "android.permission.READ_TV_LISTINGS"
internal fun isTuner(sourceId: Long) = sourceId == ANTENNA_ID || sourceId == ANTENNA_AWAY_ID
internal val Channel.isAntenna get() = isTuner(sourceId)

internal data class TerrestrialChannel(
    val id: Long, val input: String, val number: String, val name: String,
    val network: Int = 0, val transport: Int = 0, val service: Int = 0,
    val guide: StationGuide.Link? = null,
    val serviceType: String? = null,
) {
    // Some tuners use vendor-specific radio labels instead of SERVICE_TYPE_AUDIO.
    val publishedTv get() = serviceType != null && serviceType != TvContract.Channels.SERVICE_TYPE_AUDIO &&
        serviceType != TvContract.Channels.SERVICE_TYPE_OTHER && !serviceType.contains("radio", ignoreCase = true)

    // A rescan may change Android's row ID. Prefer the DVB service triplet when supplied.
    val key get() = "$input/" + if (service > 0 && transport > 0) "$network/$transport/$service" else "row/$id"
    val uri get() = TvContract.buildChannelUri(id)
    fun channel(index: Int): Channel {
        val number = ChannelNumber.parse(this.number)
        return Channel(
            sourceId = ANTENNA_ID, streamId = key, name = name.ifBlank { this.number.ifBlank { "#$id" } },
            groupKey = "dvb:$key", categoryId = Antenna.CATEGORY, logoUrl = null, epgChannelId = "dvb:$key",
            number = number?.major, numberMinor = number?.minor, streamUrl = uri.toString(),
            // Together and first where everything is listed. A provider's own count begins at 0.
            sortIndex = FIRST_PLACE + index,
        )
    }
}

private const val FIRST_PLACE = -1_000_000

internal object Antenna {
    const val CATEGORY = "dvb"

    // Both built-in receivers and USB companion apps can publish Android TV inputs.
    // A USB device alone says nothing about supported standards or tuneable services.
    private val broadcastTypes = setOf(
        TvContract.Channels.TYPE_DVB_T, TvContract.Channels.TYPE_DVB_T2,
        TvContract.Channels.TYPE_DVB_C, TvContract.Channels.TYPE_DVB_C2,
        TvContract.Channels.TYPE_DVB_S, TvContract.Channels.TYPE_DVB_S2,
    )

    fun accepts(type: String?, input: String?, tuners: Set<String>): Boolean =
        input in tuners && type in broadcastTypes

    fun ordered(rows: List<TerrestrialChannel>) = rows.distinctBy { it.key }.sortedWith(
        compareBy<TerrestrialChannel> { it.number.substringBefore('.').toIntOrNull() ?: Int.MAX_VALUE }
            .thenBy { it.number.substringAfter('.', "0").toIntOrNull() ?: Int.MAX_VALUE }
            // Local labels end in " · 1", " · 2", …, " · 10". These are not logical channel numbers.
            .thenBy { it.name.substringBeforeLast(" · ") }
            .thenBy { it.name.substringAfterLast(" · ", "").toIntOrNull() ?: 0 }
            .thenBy { it.name }.thenBy { it.id },
    )

    /** Whether this device takes a tuner at all, built in or on USB. A phone and some boxes have no place for one. */
    fun possible(context: Context) = context.applicationContext.getSystemService(TvInputManager::class.java) != null

    fun allowed(context: Context) = context.checkSelfPermission(READ_LISTINGS) == PackageManager.PERMISSION_GRANTED

    internal fun tuners(context: Context) = context.getSystemService(TvInputManager::class.java)?.tvInputList.orEmpty()
        .filter { it.type == TvInputInfo.TYPE_TUNER }.mapTo(mutableSetOf()) { it.id }

    fun read(context: Context, inputs: Set<String> = tuners(context), uri: Uri = TvContract.Channels.CONTENT_URI): List<TerrestrialChannel> {
        if (inputs.isEmpty() || !allowed(context)) return emptyList()
        val rows = ArrayList<TerrestrialChannel>()
        val visible = mutableSetOf<Long>()
        val fields = arrayOf("_id", "input_id", "type", "display_number", "display_name", "locked",
            "original_network_id", "transport_stream_id", "service_id", "service_type")
        // Non-system callers cannot always supply a SQL selection. Never import locked services.
        context.contentResolver.query(uri, fields, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                visible += cursor.getLong(0)
                val input = cursor.getString(1) ?: continue
                if (!accepts(cursor.getString(2), input, inputs) || cursor.getInt(5) != 0) continue
                rows += TerrestrialChannel(cursor.getLong(0), input, cursor.getString(3).orEmpty(),
                    cursor.getString(4).orEmpty(), cursor.getInt(6), cursor.getInt(7), cursor.getInt(8),
                    serviceType = cursor.getString(9).orEmpty())
            }
        } ?: error("TV provider unavailable")
        val id = if (uri == TvContract.Channels.CONTENT_URI) null else
            uri.lastPathSegment?.toLongOrNull() ?: return ordered(rows)
        rows += StationMap.read(context, inputs, id, visible)
        return ordered(rows)
    }

    /** Recheck permission, input, station identity and lock at tune time, even after a rescan. */
    suspend fun resolve(context: Context, channel: Channel): TerrestrialChannel? = withContext(Dispatchers.IO) {
        if (!channel.isAntenna || !allowed(context)) return@withContext null
        val id = channel.streamUrl.substringAfterLast('/').toLongOrNull()
        id?.let { read(context, uri = TvContract.buildChannelUri(it)) }?.singleOrNull { it.key == channel.streamId && it.id == id }
            // A scan gives the same station a new number, and the channel that is on, or was on last, still has the old one.
            ?: read(context).singleOrNull { it.key == channel.streamId }
    }

    internal fun programmes(context: Context, station: TerrestrialChannel, now: Long): List<Programme> {
        val uri = TvContract.buildProgramsUriForChannel(station.id, now - 86_400_000L, now + 7 * 86_400_000L)
        val columns = arrayOf("start_time_utc_millis", "end_time_utc_millis", "title", "short_description", "long_description")
        val result = mutableListOf<Programme>()
        context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val start = cursor.getLong(0)
                val end = cursor.getLong(1)
                val title = cursor.getString(2)?.takeIf { it.isNotBlank() } ?: continue
                if (end <= start) continue
                result += Programme(feedId = ANTENNA_ID, epgChannelId = "dvb:${station.key}",
                    startUtcMillis = start, endUtcMillis = end, title = title,
                    description = cursor.getString(4)?.takeIf { it.isNotBlank() } ?: cursor.getString(3))
            }
        }
        return result.distinctBy { it.startUtcMillis }
    }

    internal fun continuousEnd(now: Long, spans: List<Pair<Long, Long>>): Long {
        var through = now
        for ((start, end) in spans.sortedBy { it.first }) {
            if (start > through + 60_000) break
            through = maxOf(through, end)
        }
        return through
    }

    internal fun coverage(context: Context, stations: List<TerrestrialChannel>, now: Long): Map<Long, Long> =
        stations.associate { station ->
            val uri = TvContract.buildProgramsUriForChannel(station.id, now, now + 86_400_000L)
            val spans = mutableListOf<Pair<Long, Long>>()
            context.contentResolver.query(uri, arrayOf("start_time_utc_millis", "end_time_utc_millis"), null, null, null)
                ?.use { c -> while (c.moveToNext()) spans += c.getLong(0) to c.getLong(1) }
            station.id to continuousEnd(now, spans)
        }

    /** Tells when a tuner is there that wasn't: a stick was plugged in, or a TV has only now got its own one ready. */
    fun arrivals(context: Context): Flow<Unit> = callbackFlow {
        val manager = context.applicationContext.getSystemService(TvInputManager::class.java)
        val callback = object : TvInputManager.TvInputCallback() {
            override fun onInputAdded(inputId: String) { trySend(Unit) }
        }
        manager?.registerCallback(callback, Handler(Looper.getMainLooper()))
        awaitClose { manager?.unregisterCallback(callback) }
    }.conflate()

    private val mutex = Mutex()

    /** Reads the stations and what is on from Android. Null if that went wrong. */
    suspend fun refresh(context: Context, db: OpenTvDatabase): List<TerrestrialChannel>? = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                if (!allowed(context)) {
                    putAway(db)
                    return@withLock emptyList()
                }
                val stations = read(context)
                // Not one: the stick is out, the TV hasn't got its tuner ready yet, or a scan has just begun. No reason to
                // take the channels off the list, or somebody who has no others out of Live TV. Whoever is done with the
                // tuner says so on its page.
                if (stations.isEmpty()) return@withLock stations
                val settings = AppSettings.get(context)
                val enabled = settings.delayedGuides.value
                val pairs = if (enabled.isEmpty()) emptyMap() else
                    DelayedGuide.pairings(stations).filter { it.target.key in enabled }.associateBy { it.target.key }
                val offsets = settings.epgOffsets.value
                val now = System.currentTimeMillis()
                replace(db, stations, context.getString(R.string.antenna_title)) { station ->
                    // Some inputs publish only the channel lineup. Keep those channels watchable.
                    val broadcast = try {
                        programmes(context, station, now)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: RuntimeException) {
                        emptyList()
                    }
                    val guide = StationGuide.supplement(db, listOf(station), broadcast, now, offsets)
                    DelayedGuide.supplement(db, listOfNotNull(pairs[station.key]), guide, now, offsets)
                }
                stations
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                android.util.Log.w("Antenna", "Cannot refresh TV listings: ${e.javaClass.simpleName}")
                null
            }
        }
    }

    /**
     * Makes [stations] the tuner's channels, in this order, with the [guide] for each. What has stayed the same isn't written
     * again: after every write Live TV reads its whole list anew, that of a large provider too.
     */
    internal suspend fun replace(
        db: OpenTvDatabase, stations: List<TerrestrialChannel>, label: String,
        guide: suspend (TerrestrialChannel) -> List<Programme>,
    ) {
        db.withTransaction {
            val known = listOf(ANTENNA_AWAY_ID, ANTENNA_ID).flatMap { db.channels().forSource(it) }.associateBy { it.streamId }
            val fresh = stations.mapIndexed { i, station ->
                val channel = station.channel(i)
                val old = known[channel.streamId] ?: return@mapIndexed channel
                channel.copy(
                    id = old.id, favourite = old.favourite, hidden = old.hidden, customName = old.customName,
                    epgOverrideId = old.epgOverrideId, matchedEpgId = old.matchedEpgId, lastSeenMillis = old.lastSeenMillis,
                )
            }
            val changed = fresh.filter { it != known[it.streamId] }
            if (changed.isNotEmpty()) db.channels().upsertAll(changed)
            val here = stations.mapTo(HashSet()) { it.key }
            putAway(db, known.values.filter { it.sourceId == ANTENNA_ID && it.streamId !in here })
            if (db.categories().liveNamesFor(ANTENNA_ID).none { it.name == label }) {
                db.categories().upsertAll(listOf(Category(CATEGORY, ANTENNA_ID, label, StreamKind.LIVE)))
            }
        }
        // Station by station. A dish brings in a thousand of them, and a week of all of those is more than a TV has room for.
        val gone = ArrayList<Long>()
        val new = ArrayList<Programme>()
        suspend fun write() {
            if (gone.isEmpty() && new.isEmpty()) return
            db.withTransaction {
                gone.chunked(500).forEach { db.programmes().deleteByIds(it) }
                new.chunked(500).forEach { db.programmes().upsertAll(it) }
            }
            gone.clear()
            new.clear()
        }
        for (station in stations) {
            currentCoroutineContext().ensureActive()
            val stored = db.programmes().stored(ANTENNA_ID, "dvb:${station.key}").associateBy { it.startUtcMillis }
            val current = guide(station).associateBy { it.startUtcMillis }
            stored.values.filter { it.startUtcMillis !in current }.mapTo(gone) { it.id }
            for ((start, programme) in current) {
                val old = stored[start]
                val row = programme.copy(id = old?.id ?: 0)
                if (row != old) new += row
            }
            if (gone.size + new.size >= 500) write()
        }
        write()
    }

    /** Takes the tuner's channels off every list, until Android has them again. */
    suspend fun putAway(db: OpenTvDatabase) = db.withTransaction {
        putAway(db, db.channels().forSource(ANTENNA_ID))
        db.categories().deleteForSource(ANTENNA_ID)
    }

    private suspend fun putAway(db: OpenTvDatabase, channels: List<Channel>) {
        for (some in channels.chunked(500)) {
            db.channels().moveTo(ANTENNA_AWAY_ID, some.map { it.id })
            db.programmes().deleteForChannels(ANTENNA_ID, some.mapNotNull { it.epgChannelId })
        }
    }
}
