/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

/** Stored by name. Available controls still come from the current stream and device. */
enum class LiveTool {
    REWIND, PLAY_PAUSE, FORWARD, LIVE, INFO, CHANNELS, LAST, NUMBER, FAVOURITE,
    SUBTITLES, AUDIO, QUALITY, ASPECT, STATS, RECORD, MULTIVIEW, CAST, POP_OUT;

    val canHide get() = this != PLAY_PAUSE && this != LIVE
}

data class LiveToolbarOrder private constructor(
    val order: List<LiveTool>,
    val hidden: Set<LiveTool>,
) {
    fun move(tool: LiveTool, to: Int): LiveToolbarOrder {
        val updated = order.toMutableList()
        updated.remove(tool)
        updated.add(to.coerceIn(0, updated.size), tool)
        return copy(order = updated)
    }

    fun toggle(tool: LiveTool): LiveToolbarOrder = when {
        !tool.canHide -> this
        tool in hidden -> copy(hidden = hidden - tool)
        else -> copy(hidden = hidden + tool)
    }

    /** An active recording always has a Stop button, even when Record is hidden. */
    fun <T : Any> arrange(available: Map<LiveTool, T>, recording: Boolean): List<T> =
        order.mapNotNull { tool ->
            if (tool !in hidden || (tool == LiveTool.RECORD && recording)) available[tool] else null
        }

    fun encode(): String = order.joinToString(",") { if (it in hidden) "-${it.name}" else it.name }

    companion object {
        val DEFAULT = LiveToolbarOrder(LiveTool.entries.toList(), emptySet())

        /** Ignore removed names and duplicates, append new actions in their original order. */
        fun decode(saved: String?): LiveToolbarOrder {
            if (saved.isNullOrBlank()) return DEFAULT
            val order = linkedSetOf<LiveTool>()
            val hidden = mutableSetOf<LiveTool>()
            for (token in saved.split(',')) {
                val tool = LiveTool.entries.find { it.name == token.removePrefix("-") } ?: continue
                if (order.add(tool) && tool.canHide && token.startsWith("-")) hidden.add(tool)
            }
            return LiveToolbarOrder((order + LiveTool.entries).toList(), hidden)
        }
    }
}
