/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.multiview

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import app.opentv.ui.COMPACT_WIDTH_DP

/**
 * How many channels this device can sensibly play at once.
 *
 * The limit is not the screen, it is the box: every tile is a decoder, a buffer and a connection.
 * A cheap stick with 1 GB of memory and one hardware H.264 decoder that will only open two
 * instances plays two tiles well and four tiles not at all, and "not at all" there means black
 * tiles, a crashed codec, or the app killed. So the cap is decided before a tile is opened, from
 * what the device says about itself, and the add button simply stops offering more.
 */
object MultiviewCapability {

    /** What the decision is made from. Plain values so the rule can be tested without a device. */
    data class Device(
        val isTelevision: Boolean,
        /** A phone-sized screen (smallest width under [COMPACT_WIDTH_DP]); held sideways for multiview. */
        val isPhone: Boolean,
        /** [ActivityManager.isLowRamDevice]: Android Go and the cheapest sticks. */
        val isLowRam: Boolean,
        val totalRamMb: Long,
        /**
         * How many H.264 decoders can be open at once, from the best hardware decoder's
         * `maxSupportedInstances`. Null when the device doesn't say.
         */
        val maxVideoDecoders: Int?,
    )

    /** Tiles allowed on [device]. Below 2 means multiview isn't offered. */
    fun maxTiles(device: Device): Int {
        var cap = MultiviewState.MAX_TILES
        // Phones used to stop at two. A recent phone plays four comfortably (#132), so a phone is
        // held to the same memory and decoder limits as anything else, and is told once what
        // more than [PHONE_COMFORT_TILES] costs (see the multiview screen).
        if (device.isLowRam || (device.totalRamMb in 1 until LOW_RAM_MB)) {
            cap = minOf(cap, 2)
        } else if (device.totalRamMb in 1 until MID_RAM_MB) {
            cap = minOf(cap, 3)
        }
        device.maxVideoDecoders?.takeIf { it > 0 }?.let { cap = minOf(cap, it) }
        return cap.coerceAtLeast(1)
    }

    /** Reads [Device] from the running system. */
    fun probe(context: Context): Device {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memory = ActivityManager.MemoryInfo().also { activityManager?.getMemoryInfo(it) }
        val config = context.resources.configuration
        return Device(
            isTelevision = app.opentv.isRunningOnTelevision(context),
            isPhone = config.smallestScreenWidthDp in 1 until COMPACT_WIDTH_DP,
            isLowRam = activityManager?.isLowRamDevice == true,
            totalRamMb = memory.totalMem / (1024L * 1024L),
            maxVideoDecoders = runCatching { maxAvcDecoderInstances() }.getOrNull(),
        )
    }

    fun maxTiles(context: Context): Int = maxTiles(probe(context))

    /** Tiles a phone plays without a word; past this it is told, once, what more will cost. */
    const val PHONE_COMFORT_TILES = 2

    /**
     * The most instances any hardware AVC decoder will open, or the software one's when there is
     * no hardware decoder (the emulator). Live IPTV is overwhelmingly H.264, so that is the codec
     * whose limit matters.
     */
    private fun maxAvcDecoderInstances(): Int? {
        val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(AVC, ignoreCase = true) } }
        if (infos.isEmpty()) return null
        val hardware = infos.filter { isHardware(it) }
        val pool = hardware.ifEmpty { infos }
        return pool.maxOfOrNull { info ->
            runCatching { info.getCapabilitiesForType(AVC).maxSupportedInstances }.getOrDefault(0)
        }?.takeIf { it > 0 }
    }

    private fun isHardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated
        } else {
            val name = info.name.lowercase()
            !name.startsWith("omx.google.") && !name.startsWith("c2.android.")
        }

    private const val AVC = "video/avc"
    private const val LOW_RAM_MB = 1_600L
    private const val MID_RAM_MB = 2_600L
}

/**
 * Explaining a tile that won't play.
 *
 * The usual reason a second, third or fourth channel fails when the first plays fine is the
 * provider's connection limit: many accounts allow one or two streams at once and refuse the
 * next with a 403, a 429, or a custom code. The viewer should hear that, on the tile that failed,
 * rather than a generic "this channel didn't start" that sends them hunting for a broken channel.
 */
object MultiviewErrors {
    /** HTTP answers panels give a client over its stream allowance. */
    private val LIMIT_CODES = setOf(401, 403, 429, 456, 458, 503, 509)

    /**
     * True when a tile's failure is most likely the account's connection limit: a refusal of the
     * kind panels use for that, while other tiles from the same provider are already playing.
     */
    fun likelyConnectionLimit(httpCode: Int?, otherTilesPlayingFromSameSource: Int): Boolean =
        otherTilesPlayingFromSameSource > 0 && (httpCode == null || httpCode in LIMIT_CODES)
}
