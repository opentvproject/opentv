/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.testing

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.net.Uri
import app.opentv.data.antenna.READ_LISTINGS
import java.lang.reflect.Proxy
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * A TV tuner as Android shows it to the apps: whether it is plugged in, the stations it has found and what is on them.
 * There is never a picture: whoever asks for one waits for it.
 */
class FakeTvTuner(private val app: Application) {
    /** [row] is Android's number for it, a new one after every scan. [service] stays the same: it comes from the station. */
    data class Station(
        val row: Long, val number: String, val name: String, val service: Int = row.toInt(), val locked: Boolean = false,
        /** Titles, an hour each, the first of which is on now. */
        val programmes: List<String> = emptyList(),
    )

    var stations: List<Station>
        get() = listings.stations
        set(value) { listings.stations = value }

    private val listings = Robolectric.buildContentProvider(Listings::class.java).create(TvContract.AUTHORITY).get()
    private var pluggedIn = true
    private var onChange: Any? = null

    init {
        val service = Class.forName("android.media.tv.ITvInputManager")
        val android = Proxy.newProxyInstance(service.classLoader, arrayOf(service)) { _, method, given ->
            when {
                method.name == "getTvInputList" -> if (pluggedIn) listOf(input()) else emptyList<TvInputInfo>()
                method.name == "registerCallback" -> { onChange = given[0]; null }
                method.returnType == Boolean::class.javaPrimitiveType -> false
                method.returnType == Int::class.javaPrimitiveType -> 0
                else -> null
            }
        }
        val manager = ReflectionHelpers.callConstructor(
            TvInputManager::class.java,
            ClassParameter(service, android), ClassParameter(Int::class.javaPrimitiveType, 0),
        )
        shadowOf(app).setSystemService(Context.TV_INPUT_SERVICE, manager)
        allow(true)
    }

    private fun input() = Shadow.newInstanceOf(TvInputInfo::class.java).also {
        ReflectionHelpers.setField(it, "mId", INPUT)
        ReflectionHelpers.setField(it, "mType", TvInputInfo.TYPE_TUNER)
        ReflectionHelpers.setField(it, "mLabel", "Example stick")
    }

    /** What the viewer answered when OpenTV asked whether it may read the TV's listings. */
    fun allow(allowed: Boolean) =
        if (allowed) shadowOf(app).grantPermissions(READ_LISTINGS) else shadowOf(app).denyPermissions(READ_LISTINGS)

    /** The stick is put in or pulled out. The stations it has found stay with Android. */
    fun plug(isIn: Boolean) {
        pluggedIn = isIn
        val listener = onChange ?: return
        listener.javaClass.getMethod(if (isIn) "onInputAdded" else "onInputRemoved", String::class.java).invoke(listener, INPUT)
    }

    class Listings : ContentProvider() {
        var stations = listOf<Station>()

        override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, order: String?): Cursor {
            val rows = if (uri.pathSegments.first() == "program") {
                val station = stations.firstOrNull { "${it.row}" == uri.getQueryParameter("channel") }
                val now = System.currentTimeMillis().let { it - it % HOUR }
                station?.programmes.orEmpty().mapIndexed { at, title ->
                    mapOf("start_time_utc_millis" to now + at * HOUR, "end_time_utc_millis" to now + (at + 1) * HOUR, "title" to title)
                }
            } else {
                stations.filter { uri.pathSegments.size == 1 || "${it.row}" == uri.lastPathSegment }.map {
                    mapOf(
                        "_id" to it.row, "input_id" to INPUT, "type" to TvContract.Channels.TYPE_DVB_T, "display_number" to it.number,
                        "display_name" to it.name, "locked" to if (it.locked) 1 else 0, "original_network_id" to 1,
                        "transport_stream_id" to 1, "service_id" to it.service,
                        "service_type" to TvContract.Channels.SERVICE_TYPE_AUDIO_VIDEO,
                    )
                }
            }
            return MatrixCursor(columns!!).apply { rows.forEach { row -> addRow(columns.map { row[it] }) } }
        }

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, values: Array<String>?) = 0
        override fun update(uri: Uri, new: ContentValues?, where: String?, values: Array<String>?) = 0
    }

    companion object {
        const val INPUT = "app.example.stick/.TunerService"
        private const val HOUR = 3_600_000L
    }
}
