/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import android.content.SharedPreferences
import app.opentv.BuildConfig
import app.opentv.data.db.ChannelToMatch
import app.opentv.data.model.EpgChannelAlias
import app.opentv.data.model.EpgFeed
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Written on IO before the round finishes, so an immediate process restart sees the result. */
internal class GuideRefreshState(private val cache: SharedPreferences) {
    fun failed(id: Long, now: Long) {
        cache.edit().putLong("failed_$id", now).commit()
    }

    fun clearFailure(id: Long) {
        cache.edit().remove("failed_$id").apply()
    }

    fun waiting(feed: EpgFeed, now: Long): Boolean {
        if (!feed.lastFailed) return false
        val last = cache.getLong("failed_${feed.id}", 0L)
        // A clock correction must not suppress the guide indefinitely.
        return last > 0 && now - last in 0 until TimeUnit.MINUTES.toMillis(15)
    }

    fun previous(snapshot: GuideMatchSnapshot): Int? =
        if (cache.getString("inputs", null) == snapshot.key()) cache.getInt("matched", 0) else null

    fun remember(snapshot: GuideMatchSnapshot, changed: Map<Long, String?>, matched: Int) {
        cache.edit().putString("inputs", snapshot.key(changed)).putInt("matched", matched).commit()
    }
}

/**
 * Include the actual inputs to name matching. Counts and timestamps alone miss renames, edited
 * mappings and a guide that gained programmes before a transfer failed. A different row order
 * costs one extra match. Only a digest and a count are saved.
 */
internal class GuideMatchSnapshot(
    private val merged: Boolean,
    private val feeds: Collection<EpgFeed>,
    private val homes: Set<Long>,
    private val aliases: List<EpgChannelAlias>,
    private val populated: Set<String>,
    private val channels: List<ChannelToMatch>,
) {
    fun key(changed: Map<Long, String?> = emptyMap()): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun field(value: String?) {
            val bytes = value?.toByteArray()
            val size = bytes?.size ?: -1
            for (shift in 24 downTo 0 step 8) digest.update((size ushr shift).toByte())
            if (bytes != null) digest.update(bytes)
        }
        // Another version of the app may have other rules, so each matches anew once.
        field("${BuildConfig.VERSION_CODE}:$merged")
        for (feed in feeds) {
            field("${feed.id}:${feed.enabled}:${feed.builtIn}:${feed.url == null}:${feed.providerSourceId}:${feed.providerSourceId in homes}")
        }
        field(null)
        for (alias in aliases) {
            field(alias.feedId.toString())
            field(alias.epgId)
            field(alias.displayName)
        }
        field(null)
        populated.forEach(::field)
        field(null)
        for (channel in channels) {
            field("${channel.id}:${channel.sourceId}:${channel.qualityRank}")
            field(channel.name)
            field(channel.groupKey)
            field(channel.epgChannelId)
            field(channel.epgOverrideId)
            field(changed.getOrDefault(channel.id, channel.matchedEpgId))
        }
        return android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
    }
}
