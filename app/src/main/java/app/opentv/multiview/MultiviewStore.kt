/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.multiview

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A multiview screen as stored: the shape and the channels in tile order. */
@Serializable
data class MultiviewSnapshot(
    val layout: String? = null,
    val channelIds: List<Long> = emptyList(),
    val focused: Int = 0,
    val corner: String? = null,
    val position: InsetPosition? = null,
    val pair: String? = null,
) {
    fun toState(): MultiviewState {
        val state = MultiviewState(
            channelIds, MultiviewLayout.parse(layout), focused,
            position?.bounded()?.nearestCorner() ?: InsetCorner.entries.firstOrNull { it.name == corner } ?: InsetCorner.TOP_RIGHT,
            position?.bounded(),
        )
        return MultiviewLayout.parse(pair)?.takeIf { it.capacity == 2 }?.let { state.copy(pair = it) } ?: state
    }

    companion object {
        fun of(state: MultiviewState) = MultiviewSnapshot(
            state.layout?.name, state.channelIds, state.focused,
            state.corner.takeUnless { it == InsetCorner.TOP_RIGHT }?.name,
            state.position,
            state.pair.takeUnless { it == MultiviewLayout.SIDE_BY_SIDE || it == state.layout }?.name,
        )
    }
}

/** A multiview the viewer saved under a name, to bring back in one press ("Football", "News"). */
@Serializable
data class SavedMultiview(val name: String, val snapshot: MultiviewSnapshot)

/**
 * The last multiview and the named ones, kept on this device.
 *
 * A file of its own rather than more keys in the main settings: it is a list that changes as the
 * viewer swaps channels, and it has nothing to do with how the app behaves. Channel ids are the
 * catalogue's own, so a channel that a resync drops simply doesn't come back in its tile.
 */
class MultiviewStore private constructor(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _saved = MutableStateFlow(readSaved())
    val saved: StateFlow<List<SavedMultiview>> = _saved.asStateFlow()

    fun last(): MultiviewState =
        prefs.getString(KEY_LAST, null)
            ?.let { runCatching { json.decodeFromString(MultiviewSnapshot.serializer(), it) }.getOrNull() }
            ?.toState()
            ?: MultiviewState.EMPTY

    val preferSeventy: Boolean get() = prefs.getBoolean(KEY_SEVENTY, false)

    fun saveLast(state: MultiviewState) {
        val edit = prefs.edit()
        when (state.layout) {
            MultiviewLayout.LEFT_70, MultiviewLayout.RIGHT_70 -> edit.putBoolean(KEY_SEVENTY, true)
            MultiviewLayout.LEFT_60, MultiviewLayout.RIGHT_60 -> edit.putBoolean(KEY_SEVENTY, false)
            else -> Unit
        }
        edit
            .putString(KEY_LAST, json.encodeToString(MultiviewSnapshot.serializer(), MultiviewSnapshot.of(state)))
            .apply()
    }

    /** Saves [state] as [name], replacing one of the same name. Blank names are ignored. */
    fun save(name: String, state: MultiviewState) {
        val trimmed = name.trim().take(MAX_NAME)
        if (trimmed.isEmpty() || state.count == 0) return
        val next = listOf(SavedMultiview(trimmed, MultiviewSnapshot.of(state))) +
            _saved.value.filterNot { it.name.equals(trimmed, ignoreCase = true) }
        writeSaved(next.take(MAX_SAVED))
    }

    fun delete(name: String) = writeSaved(_saved.value.filterNot { it.name == name })

    /**
     * Adds [saved] unless a multiview of that name is already here, which a restore leaves as the
     * viewer has it. False when it was not added.
     */
    fun addIfAbsent(saved: SavedMultiview): Boolean {
        val name = saved.name.trim().take(MAX_NAME)
        if (name.isEmpty() || saved.snapshot.channelIds.isEmpty()) return false
        if (_saved.value.any { it.name.equals(name, ignoreCase = true) }) return false
        if (_saved.value.size >= MAX_SAVED) return false
        writeSaved(_saved.value + saved.copy(name = name))
        return true
    }

    /** A name not yet used, for the save dialog to start from: "Multiview 1", "Multiview 2"… */
    fun suggestName(prefix: String): String {
        val taken = _saved.value.map { it.name.lowercase() }.toSet()
        return (1..MAX_SAVED + 1).map { "$prefix $it" }.first { it.lowercase() !in taken }
    }

    private fun readSaved(): List<SavedMultiview> =
        prefs.getString(KEY_SAVED, null)
            ?.let {
                runCatching {
                    json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(SavedMultiview.serializer()), it)
                }.getOrNull()
            }
            .orEmpty()

    private fun writeSaved(list: List<SavedMultiview>) {
        prefs.edit()
            .putString(
                KEY_SAVED,
                json.encodeToString(kotlinx.serialization.builtins.ListSerializer(SavedMultiview.serializer()), list),
            )
            .apply()
        _saved.value = list
    }

    companion object {
        private const val PREFS = "opentv_multiview"
        private const val KEY_SEVENTY = "prefer_seventy"
        private const val KEY_LAST = "last"
        private const val KEY_SAVED = "saved"
        private const val MAX_SAVED = 20
        private const val MAX_NAME = 40

        @Volatile
        private var instance: MultiviewStore? = null

        fun get(context: Context): MultiviewStore =
            instance ?: synchronized(this) { instance ?: MultiviewStore(context).also { instance = it } }
    }
}

/**
 * "Add this channel to multiview", from anywhere outside the multiview screen (the guide's channel
 * menu, the player's bar). The channel is added to the last multiview straight away, so it is
 * there however the screen is reached; [open] asks the nav graph to show it, the same one-shot
 * hand-off as [app.opentv.core.PlayRequests].
 */
object MultiviewRequests {
    private val _open = MutableStateFlow(false)
    val open: StateFlow<Boolean> = _open.asStateFlow()

    /**
     * Adds [channelIds] (in order, skipping ones already on screen) to the last multiview and asks
     * for it to open. When it is full the oldest non-main tile makes room — the viewer asked for
     * this channel, so it must appear.
     */
    fun add(context: Context, vararg channelIds: Long) {
        val store = MultiviewStore.get(context)
        val max = MultiviewCapability.maxTiles(context)
        var state = store.last().fittedTo(max)
        for (id in channelIds) {
            if (id == 0L || id in state.channelIds) continue
            if (!state.canAdd(max) && state.count > 1) state = state.remove(state.count - 1)
            state = state.add(id, max)
        }
        store.saveLast(state)
        _open.value = true
    }

    fun consume() {
        _open.value = false
    }
}
