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
import androidx.room.withTransaction
import app.opentv.R
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.ChannelNumber
import app.opentv.data.model.Programme
import app.opentv.data.model.StreamKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Room generates positive IDs for network sources and guide feeds. The local input has no
// credentials, network sync, backup provider or editable playlist.
internal const val ANTENNA_ID = -2L
internal const val READ_LISTINGS = "android.permission.READ_TV_LISTINGS"
internal val Channel.isAntenna get() = sourceId == ANTENNA_ID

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
            number = number?.major, numberMinor = number?.minor, streamUrl = uri.toString(), sortIndex = index,
        )
    }
}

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
        val id = channel.streamUrl.substringAfterLast('/').toLongOrNull() ?: return@withContext null
        read(context, uri = TvContract.buildChannelUri(id)).singleOrNull { it.key == channel.streamId && it.id == id }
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

    private val mutex = Mutex()

    suspend fun refresh(context: Context, db: OpenTvDatabase): List<TerrestrialChannel>? = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val stations = if (allowed(context)) read(context) else emptyList()
                val now = System.currentTimeMillis()
                val listings = stations.flatMap { station ->
                    ensureActive()
                    // Some inputs publish only the channel lineup. Keep those channels watchable.
                    try {
                        programmes(context, station, now)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: RuntimeException) {
                        emptyList()
                    }
                }
                ensureActive()
                if (stations.isNotEmpty() || db.channels().countForSource(ANTENNA_ID) != 0) {
                    val guide = if (stations.any { it.guide != null }) {
                        val offsets = app.opentv.core.ServiceLocator.get(context).settings.epgOffsets.value
                        StationGuide.supplement(db, stations, listings, now, offsets)
                    } else listings
                    val settings = app.opentv.core.AppSettings.get(context)
                    val enabled = settings.delayedGuides.value
                    val pairs = if (enabled.isEmpty()) emptyList() else
                        DelayedGuide.pairings(stations).filter { it.target.key in enabled }
                    val schedules = DelayedGuide.supplement(db, pairs, guide, now, settings.epgOffsets.value)
                    replace(db, stations, schedules, context.getString(R.string.antenna_title))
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

    internal suspend fun replace(db: OpenTvDatabase, stations: List<TerrestrialChannel>, listings: List<Programme>, label: String) {
        db.withTransaction {
            db.programmes().deleteForFeed(ANTENNA_ID)
            if (stations.isEmpty()) {
                db.channels().deleteForSource(ANTENNA_ID)
                db.categories().deleteForSource(ANTENNA_ID)
            } else {
                db.categories().upsertAll(listOf(Category(CATEGORY, ANTENNA_ID, label, StreamKind.LIVE)))
                // Avoid invalidating the large IPTV channel list when only the schedule changed.
                val existing = db.channels().forSource(ANTENNA_ID).associateBy { it.streamId }
                val channels = stations.mapIndexed { i, station -> station.channel(i) }
                // Upgrade the original alphabetical default only for an unchanged unnumbered
                // lineup. The catalogue merge intentionally keeps any user-defined order.
                if (existing.size == channels.size && channels.all { it.number == null } &&
                    channels.any { existing[it.streamId]?.sortIndex != it.sortIndex } &&
                    stations.sortedWith(compareBy<TerrestrialChannel> { it.name }.thenBy { it.id })
                        .withIndex().all { (i, station) ->
                            val old = existing[station.key]
                            old != null && old.name == station.name && old.number == null && old.sortIndex == i
                        }) {
                    channels.forEach { channel ->
                        val old = existing.getValue(channel.streamId)
                        if (old.sortIndex != channel.sortIndex) db.channels().setSortIndex(old.id, channel.sortIndex)
                    }
                }
                if (channels.size != existing.size || channels.any { fresh ->
                        val old = existing[fresh.streamId]
                        old == null || old.streamUrl != fresh.streamUrl || old.name != fresh.name ||
                            old.channelNumber != fresh.channelNumber
                    }) {
                    val stamp = (existing.values.maxOfOrNull { it.lastSeenMillis } ?: 0L) + 1
                    db.channels().replaceCatalogue(ANTENNA_ID, channels, stamp)
                }
                listings.chunked(500).forEach { db.programmes().upsertAll(it) }
            }
        }
    }
}
