/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class ChannelSound(
    val volumeDb: Int = 0,
    val delayMillis: Int = 0,
    val audio: ChannelDecoder? = null,
)

/** Per-device audio settings. An absent entry inherits the player's existing defaults. */
internal class ChannelSounds(context: Context) {
    private val prefs = context.getSharedPreferences("channel_sound", Context.MODE_PRIVATE)
    private val entries = MutableStateFlow(runCatching {
        Json.decodeFromString<Map<Long, ChannelSound>>(prefs.getString("channels", null) ?: "{}")
    }.getOrDefault(emptyMap()))
    val changes = entries.asStateFlow()

    fun station(id: Long) = entries.value[id] ?: ChannelSound()

    @Synchronized
    fun station(id: Long, change: (ChannelSound) -> ChannelSound) {
        if (id <= 0) return
        val raw = change(station(id))
        val sound = raw.copy(volumeDb = raw.volumeDb.coerceIn(-12, 6), delayMillis = raw.delayMillis.coerceIn(-10000, 10000))
        val next = if (sound == ChannelSound()) entries.value - id else entries.value + (id to sound)
        if (next == entries.value) return
        prefs.edit().putString("channels", Json.encodeToString(next)).apply()
        entries.value = next
    }
}
