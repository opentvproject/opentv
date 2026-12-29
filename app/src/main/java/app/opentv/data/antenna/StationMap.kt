/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.antenna

import android.content.Context
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.os.Bundle
import app.opentv.data.model.ChannelNumber
import org.json.JSONArray
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/**
 * Optional receiver-local labels for tuners that publish programmes but omit channel rows.
 * A map is not a playlist. Only IDs independently present in the input's public EPG qualify.
 * Never probe numeric ranges, infer a simulcast from its title or substitute a visible row.
 */
internal object StationMap {
    private const val LIMIT = 256 * 1024
    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "antenna-map.json"))

    fun parse(text: String): List<TerrestrialChannel> {
        require(text.length <= LIMIT)
        val doc = JSONObject(text)
        require(doc.getInt("version") == 1)
        val input = doc.getString("input")
        require(input.length in 3..512 && input.indexOf('/') > 0)
        val rows = doc.getJSONArray("channels")
        require(rows.length() in 1..1000)
        val ids = mutableSetOf<Long>()
        val numbers = mutableSetOf<String>()
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val id = row.getLong("id")
            val number = row.getString("number").trim()
            val name = row.getString("name").trim()
            require(id > 0 && ids.add(id))
            require(number.isEmpty() || (validNumber(number) && numbers.add(ChannelNumber.parse(number).toString())))
            require(name.length in 1..120 && name.none { it.isISOControl() })
            // Early previews only saved country/channel. Keep those labels, but never bind a
            // station to a different feed just because it happens to publish the same ID.
            val feed = row.optLong("feedId", 0L)
            val xmlId = row.optString("guide")
            val guide = if (feed > 0 && xmlId.isNotBlank() && xmlId.none(Char::isISOControl)) {
                StationGuide.Link(feed, xmlId)
            } else null
            TerrestrialChannel(id, input, number, name, guide = guide)
        }
    }

    fun installed(context: Context) = file(context).baseFile.isFile

    @Synchronized
    fun remove(context: Context) = file(context).delete()

    private val numberPattern = Regex("[0-9]{1,5}([.-][0-9]{1,3})?")
    fun validNumber(value: String) = value.isEmpty() || numberPattern.matches(value)

    internal fun encode(rows: List<TerrestrialChannel>): String {
        val input = rows.first().input
        val channels = JSONArray()
        for (row in rows) {
            require(row.input == input)
            channels.put(JSONObject().put("id", row.id).put("name", row.name).put("number", row.number)
                .put("feedId", row.guide?.feedId).put("guide", row.guide?.channel))
        }
        return JSONObject().put("version", 1).put("input", input).put("channels", channels).toString()
    }

    @Synchronized
    fun save(context: Context, rows: List<TerrestrialChannel>): Boolean = runCatching {
        require(Antenna.allowed(context))
        val text = encode(rows)
        val verified = parse(text)
        val available = candidates(context, Antenna.tuners(context)).mapTo(hashSetOf()) { it.station.key }
        require(verified.all { it.key in available })
        val data = text.encodeToByteArray()
        require(data.size <= LIMIT)
        val store = file(context)
        val stream = store.startWrite()
        try {
            stream.write(data)
            store.finishWrite(stream)
        } catch (e: Exception) {
            store.failWrite(stream)
            throw e
        }
        true
    }.getOrDefault(false)

    internal data class Candidate(val station: TerrestrialChannel, val programme: String, val saved: Boolean)

    /** Only a tuner with no published channel rows can use programme-based discovery.
     * The public schedule identifies the publisher, never which of several inputs it used. */
    fun candidates(context: Context, inputs: Set<String>, only: TerrestrialChannel? = null): List<Candidate> {
        if (!Antenna.allowed(context) || inputs.isEmpty() ||
            context.getSystemService(TvInputManager::class.java)?.isParentalControlsEnabled != false) return emptyList()
        val owners = inputs.groupBy { it.substringBefore('/') }.mapNotNull { (owner, group) ->
            group.singleOrNull()?.let { owner to it }
        }.toMap().toMutableMap()
        val visible = mutableSetOf<Long>()
        context.contentResolver.query(TvContract.Channels.CONTENT_URI, arrayOf("_id", "input_id"), null, null, null)
            ?.use { cursor ->
                while (cursor.moveToNext()) {
                    visible += cursor.getLong(0)
                    val input = cursor.getString(1) ?: continue
                    if (input in inputs) owners.remove(input.substringBefore('/'))
                }
            } ?: return emptyList()
        if (owners.isEmpty() || (only != null && only.input !in owners.values)) return emptyList()
        val old = if (only == null) stored(context).associateBy { it.key } else emptyMap()
        val now = System.currentTimeMillis()
        val start = now - 86_400_000L
        val end = now + 7 * 86_400_000L
        val uri = if (only != null) TvContract.buildProgramsUriForChannel(only.id, start, end) else
            TvContract.Programs.CONTENT_URI.buildUpon().appendQueryParameter("start_time", start.toString())
                .appendQueryParameter("end_time", end.toString()).build()
        val found = linkedMapOf<Long, Candidate>()
        val best = mutableMapOf<Long, Long>()
        val fields = arrayOf("channel_id", "package_name", "start_time_utc_millis", "end_time_utc_millis", "title")
        context.contentResolver.query(uri, fields, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val input = owners[c.getString(1)] ?: continue
                val id = c.getLong(0)
                if (id <= 0 || id in visible || (only != null && (id != only.id || input != only.input))) continue
                val from = c.getLong(2)
                val until = c.getLong(3)
                if (until <= start || until <= from || from >= end) continue
                val rank = when {
                    until <= now -> end - until
                    from > now -> from - now
                    else -> 0L
                }
                if (rank >= (best[id] ?: Long.MAX_VALUE)) continue
                val station = TerrestrialChannel(id, input, "", "")
                val saved = old[station.key]
                // A recent past programme keeps an existing station eligible for idle refresh.
                if (until <= now && saved == null && only == null) continue
                best[id] = rank
                found[id] = Candidate(saved ?: station, if (until > now) c.getString(4).orEmpty() else "", saved != null)
            }
        }
        return found.values.sortedBy { it.station.id }.take(1000)
    }

    @Synchronized
    private fun stored(context: Context) = runCatching {
        parse(file(context).readFully().decodeToString())
    }.getOrDefault(emptyList())

    /** Track IDs and input-wide names cannot identify a station. Only suggest consistent
     * per-service values. The viewer can check or change them before saving. */
    internal fun hints(extras: List<Bundle>): Pair<String, String> {
        val names = mutableSetOf<String>()
        val numbers = mutableSetOf<String>()
        for (bundle in extras) runCatching {
            for (key in bundle.keySet()) {
                val field = key.substringAfterLast('.').lowercase().filter { it.isLetterOrDigit() }
                when (field) {
                    "channelname", "servicename" -> bundle.getString(key)?.trim()?.takeIf {
                        it.length in 1..120 && it.none(Char::isISOControl)
                    }?.let(names::add)
                    "channelnumber", "logicalchannelnumber", "lcn" -> {
                        @Suppress("DEPRECATION")
                        val value = bundle.get(key)?.toString()?.trim().orEmpty()
                        if (value.isNotEmpty() && validNumber(value)) numbers.add(value)
                    }
                }
            }
        }
        return names.singleOrNull().orEmpty() to numbers.singleOrNull().orEmpty()
    }

    @Synchronized
    fun read(context: Context, inputs: Set<String>, id: Long?, visible: Set<Long>): List<TerrestrialChannel> {
        if (!installed(context) || id in visible) return emptyList()
        val rows = stored(context)
        if (rows.isEmpty()) return emptyList()
        val only = if (id == null) null else rows.singleOrNull { it.id == id } ?: return emptyList()
        val evidence = candidates(context, inputs, only)
            .filter { it.station.input == rows.firstOrNull()?.input }.mapTo(mutableSetOf()) { it.station.id }
        return select(rows, inputs, visible, evidence, id)
    }

    internal fun select(rows: List<TerrestrialChannel>, inputs: Set<String>, visible: Set<Long>,
                        published: Set<Long>, id: Long?): List<TerrestrialChannel> {
        val input = rows.firstOrNull()?.input ?: return emptyList()
        val owner = input.substringBefore('/')
        // The programmes table has a package, not an input ID. Multiple tuners are ambiguous.
        if (inputs.singleOrNull { it.substringBefore('/') == owner } != input) return emptyList()
        return rows.filter { it.input == input && (id == null || id == it.id) && it.id !in visible && it.id in published }
    }
}
