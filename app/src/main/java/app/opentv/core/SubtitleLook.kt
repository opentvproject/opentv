/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * How subtitles are drawn.
 *
 * With [custom] off they follow the device's own caption settings, which is how OpenTV has always
 * drawn them and what someone who set those up for their eyesight expects. Changing anything here
 * switches it on.
 */
@Serializable
data class SubtitleLook(
    val custom: Boolean = false,
    val sizePercent: Int = DEFAULT_SIZE,
    val colour: Colour = Colour.AS_SENT,
    val background: Background = Background.NONE,
    val edge: Edge = Edge.OUTLINE,
    /** How far up from the bottom of the picture, in hundredths of its height. */
    val heightPercent: Int = DEFAULT_HEIGHT,
) {
    /**
     * [AS_SENT] keeps the colours in the stream. British and Irish channels give each speaker a
     * colour, so choosing one is a decision to lose that, not the default.
     */
    @Serializable
    enum class Colour(val argb: Int) {
        AS_SENT(0xFFFFFFFF.toInt()),
        WHITE(0xFFFFFFFF.toInt()),
        YELLOW(0xFFFFEB3B.toInt()),
        CYAN(0xFF4DD0E1.toInt()),
        GREEN(0xFF81C784.toInt()),
        /** For a dark room and a bright screen, where white glares. */
        GREY(0xFFB0B0B0.toInt()),
    }

    @Serializable
    enum class Background(val argb: Int) {
        NONE(0x00000000),
        SHADE(0x99000000.toInt()),
        SOLID(0xFF000000.toInt()),
    }

    @Serializable
    enum class Edge { NONE, OUTLINE, SHADOW }

    fun resized(steps: Int) = copy(
        custom = true,
        sizePercent = (sizePercent + steps * SIZE_STEP).coerceIn(MIN_SIZE, MAX_SIZE),
    )

    fun moved(steps: Int) = copy(
        custom = true,
        heightPercent = (heightPercent + steps * HEIGHT_STEP).coerceIn(MIN_HEIGHT, MAX_HEIGHT),
    )

    fun recoloured(steps: Int) = copy(custom = true, colour = colour.stepped(steps, Colour.entries))

    fun backed(steps: Int) = copy(custom = true, background = background.stepped(steps, Background.entries))

    fun edged(steps: Int) = copy(custom = true, edge = edge.stepped(steps, Edge.entries))

    fun encoded(): String = json.encodeToString(this)

    companion object {
        const val DEFAULT_SIZE = 100
        const val MIN_SIZE = 50
        const val MAX_SIZE = 250
        const val SIZE_STEP = 10

        /** Media3's own distance from the bottom. */
        const val DEFAULT_HEIGHT = 8
        const val MIN_HEIGHT = 0
        const val MAX_HEIGHT = 40
        const val HEIGHT_STEP = 2

        private val json = Json {
            ignoreUnknownKeys = true
            // A value from a newer version falls back to the default for that one thing.
            coerceInputValues = true
            encodeDefaults = true
        }

        fun decoded(text: String?): SubtitleLook = runCatching {
            if (text.isNullOrBlank()) SubtitleLook() else json.decodeFromString(serializer(), text).run {
                copy(
                    sizePercent = sizePercent.coerceIn(MIN_SIZE, MAX_SIZE),
                    heightPercent = heightPercent.coerceIn(MIN_HEIGHT, MAX_HEIGHT),
                )
            }
        }.getOrDefault(SubtitleLook())

        /** The next choice along, going round at either end so a remote needs only one direction. */
        private fun <T : Enum<T>> T.stepped(steps: Int, all: List<T>): T =
            all[Math.floorMod(ordinal + steps, all.size)]
    }
}
