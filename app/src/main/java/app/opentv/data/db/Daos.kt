/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Download
import app.opentv.data.model.DownloadStatus
import app.opentv.data.model.EpgChannelAlias
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Profile
import app.opentv.data.model.Programme
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.Reminder
import app.opentv.data.model.Series
import app.opentv.data.model.SeriesRule
import app.opentv.data.model.SkipKind
import app.opentv.data.model.SkipMarker
import app.opentv.data.model.Source
import app.opentv.data.model.StreamKind
import app.opentv.data.repo.PrefixRow
import kotlinx.coroutines.flow.Flow

/** Rows per upsert statement. Keeps a 40,000-channel playlist from building one huge query. */
private const val UPSERT_CHUNK = 500

/** Search candidates carry no posters, plots, stream URLs or guide metadata. */
data class ChannelSearchCandidate(val id: Long, val sourceId: Long, val categoryId: String?, val name: String, val displayName: String)
data class TitleSearchCandidate(val id: Long, val name: String)

/*
 * Rows belonging to a provider the user has switched off, or whose channels / movies / series they
 * have left out, stay on disk (favourites and renames intact) but are kept out of every list and
 * search by these conditions. Room re-runs the queries when `sources` changes, so flipping a switch
 * shows or hides the content at once.
 */
private const val LIVE_ON = "sourceId IN (SELECT id FROM sources WHERE enabled = 1 AND syncLive = 1)"
private const val MOVIES_ON = "sourceId IN (SELECT id FROM sources WHERE enabled = 1 AND syncMovies = 1)"
private const val SERIES_ON = "sourceId IN (SELECT id FROM sources WHERE enabled = 1 AND syncSeries = 1)"

/**
 * Guides switched off in Settings → TV guide work the same way: their listings and channel names stay
 * on disk, so switching one back on needs no download, but nothing is shown from or matched to them.
 * Written as "not one of those that are off" because that is no use as a way into the index on feedId:
 * SQLite goes on using the time and channel indexes, which these queries depend on.
 */
private const val GUIDE_ON = "feedId NOT IN (SELECT id FROM epg_feeds WHERE enabled = 0)"

/** The lowest goes first: the viewer's own guides, then the providers', the built-in ones last, and the older of two alike. */
private const val GUIDE_RANK = "builtIn * 2000000 + (url IS NULL) * 1000000 + id"

/**
 * Two guides can have the same channel under the same id, as the guides of two accounts with one provider
 * do. Shown together, everything would be there twice, one after the other. So a programme counts only where
 * no guide that goes before its own ([GUIDE_RANK]) has anything on the channel at that time. Where that one
 * has nothing, the others fill in.
 *
 * It looks something up for every programme that is read, so it stands after every other condition.
 */
private const val GUIDE_BEST = """
    ((SELECT COUNT(*) FROM epg_feeds WHERE enabled = 1) < 2 OR NOT EXISTS (
        SELECT 1 FROM epg_feeds AS better
        WHERE id IN (SELECT id FROM epg_feeds WHERE enabled = 1)
          AND $GUIDE_RANK < (SELECT $GUIDE_RANK FROM epg_feeds WHERE id = programmes.feedId)
          AND (
            SELECT other.endUtcMillis FROM programmes AS other
            WHERE other.feedId = better.id AND other.epgChannelId = programmes.epgChannelId
              AND other.startUtcMillis < programmes.endUtcMillis
            ORDER BY other.startUtcMillis DESC LIMIT 1
          ) > programmes.startUtcMillis
    ))
"""

/**
 * Not in a category the viewer has hidden either: `:closed` holds those, as
 * [app.opentv.data.repo.closedTitles] writes them. SQLite works the list out once per query, so hiding
 * hundreds costs nothing per film. (A query can't have that many parameters on older Androids.)
 */
private const val MOVIES_OPEN = "$MOVIES_ON AND (:closed = '' OR sourceId || ':' || IFNULL(categoryId, '') NOT IN " +
    "(SELECT sourceId || ':' || id FROM categories WHERE kind = 'MOVIE' AND instr(:closed, char(10) || sourceId || ':' || id || char(10)) > 0))"
private const val SERIES_OPEN = "$SERIES_ON AND (:closed = '' OR sourceId || ':' || IFNULL(categoryId, '') NOT IN " +
    "(SELECT sourceId || ':' || id FROM categories WHERE kind = 'SERIES' AND instr(:closed, char(10) || sourceId || ':' || id || char(10)) > 0))"

private const val CATEGORY_ON =
    "sourceId IN (SELECT id FROM sources WHERE enabled = 1 AND " +
        "CASE categories.kind WHEN 'LIVE' THEN syncLive WHEN 'MOVIE' THEN syncMovies ELSE syncSeries END = 1)"

@Dao
interface SourceDao {
    @Query("SELECT * FROM sources ORDER BY id")
    fun observeAll(): Flow<List<Source>>

    /**
     * Whether Live TV has anything to do here. Not when all there is to watch comes from media
     * servers without a tuner. With no provider at all it does: that page says how to add one.
     */
    @Query(
        """
        SELECT NOT EXISTS (SELECT 1 FROM sources WHERE enabled = 1)
            OR EXISTS (SELECT 1 FROM sources WHERE enabled = 1 AND kind NOT IN ('PLEX', 'JELLYFIN', 'EMBY'))
            OR EXISTS (SELECT 1 FROM channels WHERE $LIVE_ON)
        """,
    )
    fun observeHasLiveTv(): Flow<Boolean>

    /** The providers with a place on Live TV. A media server has one only if there are channels on it. */
    @Query(
        """
        SELECT * FROM sources WHERE enabled = 1 AND syncLive = 1
            AND (kind NOT IN ('PLEX', 'JELLYFIN', 'EMBY') OR EXISTS (SELECT 1 FROM channels WHERE channels.sourceId = sources.id))
        ORDER BY id
        """,
    )
    fun observeWithLiveTv(): Flow<List<Source>>

    @Query("SELECT * FROM sources WHERE enabled = 1 ORDER BY id")
    suspend fun enabled(): List<Source>

    @Query("SELECT * FROM sources WHERE id = :id")
    suspend fun byId(id: Long): Source?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(source: Source): Long

    @Update
    suspend fun update(source: Source)

    @Query("DELETE FROM sources WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE sources SET lastCatalogSyncMillis = :millis WHERE id = :id")
    suspend fun markCatalogSynced(id: Long, millis: Long)

    @Query("UPDATE sources SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE sources SET syncLive = :live, syncMovies = :movies, syncSeries = :series WHERE id = :id")
    suspend fun setContent(id: Long, live: Boolean, movies: Boolean, series: Boolean)

    /**
     * Records the provider's own timezone, as the panel reported it.
     *
     * A targeted update rather than a whole-row write, so it cannot race the user's own
     * edits to the source (a name, a User-Agent) the way `update` would.
     */
    @Query("UPDATE sources SET timezone = :timezone WHERE id = :id")
    suspend fun setTimezone(id: Long, timezone: String)

    /** Where a media server is now and what lets this device in. Targeted, for the same reason. */
    @Query("UPDATE sources SET url = :url, authToken = :token WHERE id = :id")
    suspend fun setConnection(id: Long, url: String, token: String?)
}

@Dao
interface ChannelDao {
    @Query(
        """
        SELECT * FROM channels
        WHERE hidden = 0 AND $LIVE_ON
          AND (:sourceId IS NULL OR sourceId = :sourceId)
          AND (:categoryId IS NULL OR categoryId = :categoryId)
        ORDER BY sortIndex, displayName
        """
    )
    fun observe(sourceId: Long?, categoryId: String?): Flow<List<Channel>>

    @Query("SELECT * FROM channels WHERE sourceId = :sourceId AND streamUrl = :streamUrl LIMIT 1")
    suspend fun byAddress(sourceId: Long, streamUrl: String): Channel?

    @Query("SELECT * FROM channels WHERE favourite = 1 AND hidden = 0 AND $LIVE_ON ORDER BY sortIndex, displayName")
    fun observeFavourites(): Flow<List<Channel>>

    /** Every radio station that isn't hidden, in the providers' own order. */
    @Query("SELECT * FROM channels WHERE radio = 1 AND hidden = 0 AND $LIVE_ON ORDER BY sortIndex, displayName")
    fun observeRadio(): Flow<List<Channel>>

    /**
     * Channels across a SET of provider categories. Needed because one logical category
     * ("General") is often shipped as several codec-split ones ("UK| GENERAL HD/RAW",
     * "UK| GENERAL hevc") — the UI merges them into a single rail entry. The list is a
     * handful of ids, nowhere near SQLite's bound-variable cap.
     */
    @Query(
        """
        SELECT * FROM channels
        WHERE hidden = 0 AND categoryId IN (:categoryIds) AND $LIVE_ON
        ORDER BY sortIndex, displayName
        """
    )
    fun observeInCategories(categoryIds: List<String>): Flow<List<Channel>>

    /**
     * Channels across a set of categories INCLUDING hidden ones, optionally scoped to one source
     * — the channel manager's browse query.
     *
     * The guide's [observe]/[observeInCategories] filter `hidden = 0`; the manager can't, because
     * its whole job is finding a hidden channel and switching it back on. Still scoped to a
     * category set (never the whole table) so the list stays a size a remote can actually scroll.
     */
    @Query(
        """
        SELECT * FROM channels
        WHERE (:sourceId IS NULL OR sourceId = :sourceId)
          AND categoryId IN (:categoryIds) AND $LIVE_ON
        ORDER BY sortIndex, displayName
        """
    )
    fun observeInCategoriesIncludingHidden(sourceId: Long?, categoryIds: List<String>): Flow<List<Channel>>

    /**
     * One-shot (non-Flow) read of ONE category's channels INCLUDING hidden, optionally scoped to a
     * single source — the web channel manager's per-category fetch. That server handles one HTTP
     * request at a time on a socket thread and wants a plain list, not a subscription, so this is
     * the suspend `List` sibling of [observeInCategoriesIncludingHidden], narrowed to one category.
     */
    @Query(
        """
        SELECT * FROM channels
        WHERE (:sourceId IS NULL OR sourceId = :sourceId)
          AND categoryId = :categoryId AND $LIVE_ON
        ORDER BY sortIndex, displayName
        """
    )
    suspend fun channelsInCategoryIncludingHidden(sourceId: Long?, categoryId: String): List<Channel>

    /**
     * Channel count per (source, category), hidden rows included — the web manager's category list
     * shows how many channels each holds. Grouped by (sourceId, categoryId) because a category id
     * is only unique within a source.
     */
    @Query(
        """
        SELECT sourceId, categoryId, COUNT(*) AS count
        FROM channels
        WHERE categoryId IS NOT NULL AND $LIVE_ON
        GROUP BY sourceId, categoryId
        """
    )
    suspend fun channelCountsByCategory(): List<CategoryChannelCount>

    @Query(
        """
        SELECT * FROM channels
        WHERE hidden = 0 AND $LIVE_ON
          AND (displayName LIKE '%' || :query || '%' OR name LIKE '%' || :query || '%')
        ORDER BY favourite DESC, sortIndex, displayName
        LIMIT :limit
        """
    )
    fun search(query: String, limit: Int = 200): Flow<List<Channel>>

    /**
     * The loose half of an accent-blind search (see [app.opentv.core.SearchFold]): [pattern] has a
     * one-character wildcard wherever a letter could be written another way, so this over-matches
     * and the caller weeds the rows. Rows containing [typed] as written come first, so a short
     * query's real hits aren't crowded out of the limit by the wildcards' strays.
     */
    @Query(
        """
        SELECT id, sourceId, categoryId, name, displayName FROM channels
        WHERE (:includeHidden = 1 OR hidden = 0) AND $LIVE_ON
          AND (displayName LIKE '%' || :pattern || '%' OR name LIKE '%' || :pattern || '%')
        ORDER BY (displayName LIKE '%' || :typed || '%' OR name LIKE '%' || :typed || '%') DESC,
                 hidden, favourite DESC, sortIndex, displayName
        LIMIT :limit
        """
    )
    fun searchLoose(pattern: String, typed: String, includeHidden: Boolean, limit: Int): Flow<List<ChannelSearchCandidate>>

    /** Like [search] but keeps hidden channels in — the channel manager needs them to unhide. */
    @Query(
        """
        SELECT * FROM channels
        WHERE (displayName LIKE '%' || :query || '%' OR name LIKE '%' || :query || '%') AND $LIVE_ON
        ORDER BY hidden, favourite DESC, sortIndex, displayName
        LIMIT :limit
        """
    )
    fun searchIncludingHidden(query: String, limit: Int = 200): Flow<List<Channel>>

    @Query("SELECT * FROM channels WHERE id = :id")
    suspend fun byId(id: Long): Channel?

    /** Every quality variant of one logical channel, best first. */
    @Query(
        """
        SELECT * FROM channels
        WHERE groupKey = :groupKey AND groupKey != '' AND hidden = 0 AND $LIVE_ON
        ORDER BY qualityRank DESC, displayName
        """
    )
    suspend fun variantsInGroup(groupKey: String): List<Channel>

    /** Likewise for several, and whatever there is: hidden ones too, and those of a provider that is switched off. */
    @Query("SELECT * FROM channels WHERE groupKey IN (:groupKeys) AND groupKey != ''")
    suspend fun everyCopy(groupKeys: List<String>): List<Channel>

    @Query("SELECT COUNT(*) FROM channels WHERE sourceId = :sourceId")
    suspend fun countForSource(sourceId: Long): Int

    /**
     * Whether there are channels the guide can actually show (hidden rows excluded), of one provider
     * or of any. Lets the home screen tell "the guide is still building from channels on disk" apart
     * from "nothing loaded", so a failed or empty sync surfaces an error instead of spinning forever.
     */
    @Query("SELECT EXISTS (SELECT 1 FROM channels WHERE hidden = 0 AND $LIVE_ON AND (:sourceId IS NULL OR sourceId = :sourceId))")
    fun observeAnyVisible(sourceId: Long?): Flow<Boolean>

    @Query("UPDATE channels SET favourite = :favourite WHERE id = :id")
    suspend fun setFavourite(id: Long, favourite: Boolean)

    @Query("UPDATE channels SET hidden = :hidden WHERE id = :id")
    suspend fun setHidden(id: Long, hidden: Boolean)

    /** Hides a batch of channels. Callers chunk [ids]: SQLite caps bound variables per statement. */
    @Query("UPDATE channels SET hidden = 1 WHERE id IN (:ids)")
    suspend fun hideByIds(ids: List<Long>)

    /** Undoes [hideByIds]. Same chunking rule. */
    @Query("UPDATE channels SET hidden = 0 WHERE id IN (:ids)")
    suspend fun showByIds(ids: List<Long>)

    /**
     * [hideByIds] over any number of ids in one transaction: one disk sync and one change notice to
     * watching lists, instead of one of each per 500 channels.
     */
    @Transaction
    suspend fun hideAll(ids: List<Long>) = ids.chunked(500).forEach { hideByIds(it) }

    /** Which of [ids] are hidden already. Callers chunk [ids], as for [hideByIds]. */
    @Query("SELECT id FROM channels WHERE id IN (:ids) AND hidden = 1")
    suspend fun hiddenAmong(ids: List<Long>): List<Long>

    /** [showByIds] over any number of ids in one transaction. */
    @Transaction
    suspend fun showAll(ids: List<Long>) = ids.chunked(500).forEach { showByIds(it) }

    @Query("UPDATE channels SET customName = :name WHERE id = :id")
    suspend fun setCustomName(id: Long, name: String?)

    @Query("UPDATE channels SET sortIndex = :sortIndex WHERE id = :id")
    suspend fun setSortIndex(id: Long, sortIndex: Int)

    /** Every channel for a source. The channels table is live-only, so these are its live channels. */
    @Query("SELECT * FROM channels WHERE sourceId = :sourceId")
    suspend fun forSource(sourceId: Long): List<Channel>

    /** Channels still showing in one category. */
    @Query("SELECT COUNT(*) FROM channels WHERE sourceId = :sourceId AND categoryId = :categoryId AND hidden = 0")
    suspend fun visibleCountInCategory(sourceId: Long, categoryId: String): Int

    /** Just the columns "Hide by prefix" reads; see [PrefixRow]. */
    @Query("SELECT id, sourceId, categoryId, name, displayName, hidden FROM channels WHERE sourceId = :sourceId")
    suspend fun prefixRowsForSource(sourceId: Long): List<PrefixRow>

    /** Rewrites one channel's resolved playback URL — used when a source's live stream format changes. */
    @Query("UPDATE channels SET streamUrl = :url WHERE id = :id")
    suspend fun updateStreamUrl(id: Long, url: String)

    /** See [MovieDao.moveAddresses]. */
    @Query(
        """
        UPDATE channels SET
            streamUrl = CASE WHEN substr(streamUrl, 1, length(:from)) = :from
                THEN :to || substr(streamUrl, length(:from) + 1) ELSE streamUrl END,
            logoUrl = CASE WHEN substr(logoUrl, 1, length(:from)) = :from
                THEN :to || substr(logoUrl, length(:from) + 1) ELSE logoUrl END
        WHERE sourceId = :sourceId
        """
    )
    suspend fun moveAddresses(sourceId: Long, from: String, to: String)

    // --- Sync: identify favourites/hidden by stream URL (stable across devices) ---
    @Query("SELECT streamUrl FROM channels WHERE favourite = 1")
    suspend fun favouriteUrls(): List<String>

    @Query("SELECT streamUrl FROM channels WHERE hidden = 1")
    suspend fun hiddenUrls(): List<String>

    /**
     * Every channel at [url]: several providers can have it, each under its own name. The ones on show come
     * first, and among them the favourites.
     */
    @Query("SELECT * FROM channels WHERE streamUrl = :url ORDER BY (hidden = 0 AND $LIVE_ON) DESC, favourite DESC, id")
    suspend fun allAtAddress(url: String): List<Channel>

    @Query("UPDATE channels SET hidden = 1 WHERE streamUrl = :url")
    suspend fun markHiddenByUrl(url: String)

    @Query("UPDATE channels SET matchedEpgId = :epgId WHERE id = :id")
    suspend fun setMatchedEpgId(id: Long, epgId: String?)

    /**
     * Many [setMatchedEpgId]s in one transaction: the guide's channel list is told once that the
     * table changed, not once per channel (a first match on a big provider is thousands of updates,
     * and each one re-read and rebuilt the guide).
     */
    @Transaction
    suspend fun setMatchedEpgIds(updates: List<Pair<Long, String?>>) {
        for ((id, epgId) in updates) setMatchedEpgId(id, epgId)
    }

    /**
     * Visible channels fed by any of these guide channel ids, by whichever route — a manual
     * choice, the provider's tvg-id or the name match. Guide search turns programmes back into
     * channels with it; callers chunk [epgIds] under the bound-variable cap.
     */
    @Query(
        """
        SELECT * FROM channels
        WHERE (:includeHidden = 1 OR hidden = 0) AND $LIVE_ON
          AND (epgOverrideId IN (:epgIds) OR epgChannelId IN (:epgIds) OR matchedEpgId IN (:epgIds))
        ORDER BY sortIndex, displayName
        LIMIT 2000
        """
    )
    suspend fun byEpgIds(epgIds: List<String>, includeHidden: Boolean = false): List<Channel>

    /** Channels carrying a choice a backup has to keep: starred, hidden, renamed or a picked guide. */
    @Query(
        """
        SELECT * FROM channels
        WHERE favourite = 1 OR hidden = 1 OR customName IS NOT NULL OR epgOverrideId IS NOT NULL
        """
    )
    suspend fun withViewerChoices(): List<Channel>

    @Query("SELECT * FROM channels WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<Channel>

    @Query("SELECT * FROM channels WHERE id IN (:ids) AND (:includeHidden = 1 OR hidden = 0) AND $LIVE_ON")
    suspend fun searchByIds(ids: List<Long>, includeHidden: Boolean): List<Channel>

    /** Which guide each visible television channel could go by; see [GuideLinkRow]. */
    @Query(
        """
        SELECT id, sourceId, streamId, categoryId, groupKey, epgOverrideId, epgChannelId, matchedEpgId
        FROM channels WHERE hidden = 0 AND radio = 0 AND $LIVE_ON
        """
    )
    suspend fun guideLinks(): List<GuideLinkRow>

    /** How many [guideLinks] there are, and a sign of life whenever anything about a channel changes. */
    @Query(
        """
        SELECT COUNT(epgOverrideId) + COUNT(epgChannelId) + COUNT(matchedEpgId)
        FROM channels WHERE hidden = 0 AND radio = 0 AND $LIVE_ON
        """
    )
    fun observeGuideLinkCount(): Flow<Int>

    @Query("SELECT * FROM channels WHERE sourceId = :sourceId AND streamId = :streamId LIMIT 1")
    suspend fun bySourceStream(sourceId: Long, streamId: String): Channel?

    @Query("UPDATE channels SET epgOverrideId = :epgId WHERE id = :id")
    suspend fun setEpgOverride(id: Long, epgId: String?)

    /** The same for every copy of the channel: other qualities, other categories, other providers. */
    @Query(
        """
        UPDATE channels SET epgOverrideId = :epgId
        WHERE id = :id OR (groupKey != '' AND groupKey = (SELECT groupKey FROM channels WHERE id = :id))
        """
    )
    suspend fun setEpgOverrideForCopies(id: Long, epgId: String?)

    /** Gives a guide picked by hand to the copies of its channel that have none, such as new ones. */
    @Query(
        """
        UPDATE channels SET epgOverrideId = (
            SELECT picked.epgOverrideId FROM channels AS picked
            WHERE picked.groupKey = channels.groupKey AND picked.epgOverrideId IS NOT NULL
            ORDER BY picked.qualityRank DESC, picked.id LIMIT 1
        )
        WHERE epgOverrideId IS NULL AND groupKey != ''
          AND groupKey IN (SELECT groupKey FROM channels WHERE epgOverrideId IS NOT NULL)
        """
    )
    suspend fun shareEpgOverrides()

    /** Every channel there is, hidden ones and those of a provider that is switched off included. */
    @Query("SELECT * FROM channels")
    suspend fun allForMatching(): List<Channel>

    /** Where every channel is, the oldest row first. */
    @Query("SELECT id, streamUrl FROM channels ORDER BY id")
    suspend fun addresses(): List<StreamAddress>

    /** The matcher's working set, of the same channels. */
    @Query("SELECT id, sourceId, name, groupKey, qualityRank, epgChannelId, matchedEpgId, epgOverrideId FROM channels")
    suspend fun toMatch(): List<ChannelToMatch>

    @Upsert
    suspend fun upsertAll(channels: List<Channel>)

    /**
     * Deletes channels the provider no longer lists.
     *
     * Compares a sync stamp rather than using `streamId NOT IN (:allCurrentIds)`. The latter
     * is the obvious implementation and it breaks on exactly the providers where it matters:
     * SQLite caps bound variables (999 on older Android, 32766 on newer) and a large playlist
     * has 40,000 channels, so the query throws and the catalogue never converges.
     *
     * Note also the deliberate absence of any "delete everything then insert" method. Wiping
     * first means a sync that fails halfway leaves the user with an empty app — which is how
     * a player ends up telling people to reinstall to get their channels back.
     */
    @Query("DELETE FROM channels WHERE sourceId = :sourceId AND lastSeenMillis < :syncStamp")
    suspend fun deleteStale(sourceId: Long, syncStamp: Long)

    /**
     * Marks stored rows as seen in this sync without rewriting them, so [deleteStale] keeps them, and
     * moves them to [categoryId] where the provider has put them since the last sync.
     */
    @Query("UPDATE channels SET lastSeenMillis = :syncStamp, categoryId = :categoryId WHERE sourceId = :sourceId AND streamId IN (:streamIds)")
    suspend fun markSeen(sourceId: Long, streamIds: List<String>, categoryId: String?, syncStamp: Long)

    @Query("DELETE FROM channels WHERE sourceId = :sourceId")
    suspend fun deleteForSource(sourceId: Long)

    /**
     * Preserves user state (favourites, hidden, manual order, custom names, EPG overrides) across a
     * catalogue refresh. Upsert would otherwise overwrite them with the defaults from the
     * freshly parsed rows.
     *
     * [skipped] maps the stream id of each channel the provider still offers, that this sync left out
     * because its category is switched off, to the category the provider now files it under. Their
     * stored rows are kept as they are apart from that category, so a favourite or a rename is still
     * there when the category is switched back on, and a channel the provider moved into a switched-off
     * category stops showing under the one it left. Keeping by stream id rather
     * by category means a switched-off category's channels that the provider has dropped, or the
     * whole category when the provider drops it, are cleared like any other stale row.
     */
    @Transaction
    suspend fun replaceCatalogue(
        sourceId: Long,
        incoming: List<Channel>,
        syncStamp: Long,
        skipped: Map<String, String?> = emptyMap(),
    ) {
        // An empty list with nothing skipped is a failed or empty fetch: never wipe on that. With
        // channels skipped, empty means every channel was switched off, so the cleanup must still run.
        if (incoming.isEmpty() && skipped.isEmpty()) return

        incoming.asSequence().chunked(UPSERT_CHUNK).forEach { mergeBatch(sourceId, it, syncStamp) }
        skipped.entries.asSequence().chunked(UPSERT_CHUNK).forEach { batch ->
            batch.groupBy({ it.value }, { it.key }).forEach { (categoryId, streamIds) ->
                markSeen(sourceId, streamIds, categoryId, syncStamp)
            }
        }
        deleteStale(sourceId, syncStamp)
    }

    @Query("SELECT * FROM channels WHERE sourceId = :sourceId AND streamId IN (:ids)")
    suspend fun byStreamIds(sourceId: Long, ids: List<String>): List<Channel>

    private suspend fun mergeBatch(sourceId: Long, incoming: List<Channel>, syncStamp: Long) {
        val existing = byStreamIds(sourceId, incoming.map { it.streamId }).associateBy { it.streamId }
        val merged = incoming.map { channel ->
            val previous = existing[channel.streamId]
            if (previous == null) {
                channel.copy(lastSeenMillis = syncStamp)
            } else {
                channel.copy(
                    id = previous.id,
                    favourite = previous.favourite,
                    // OR, not overwrite: the importer hides separator rows ('### UK ###')
                    // at parse time, and that decision must stick even for rows that
                    // predate the rule. User hides are preserved the same way.
                    hidden = previous.hidden || channel.hidden,
                    sortIndex = previous.sortIndex,
                    // A user's rename must outlive the provider's fresh name on every refresh.
                    customName = previous.customName,
                    epgOverrideId = previous.epgOverrideId,
                    matchedEpgId = previous.matchedEpgId,
                    lastSeenMillis = syncStamp,
                )
            }
        }
        upsertAll(merged)
    }

    @Query("SELECT * FROM channels WHERE sourceId = :sourceId")
    suspend fun userStateForSource(sourceId: Long): List<Channel>
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories WHERE kind = :kind AND $CATEGORY_ON ORDER BY sortIndex, name")
    fun observe(kind: StreamKind): Flow<List<Category>>

    /** One-shot list of every category of a kind, ordered like [observe] — the web manager reads
     * the live categories once per request rather than subscribing to a Flow. */
    @Query("SELECT * FROM categories WHERE kind = :kind AND $CATEGORY_ON ORDER BY sortIndex, name")
    suspend fun allByKind(kind: StreamKind): List<Category>

    /** The live categories of every provider, those switched off included. */
    @Query("SELECT * FROM categories WHERE kind = 'LIVE'")
    suspend fun everyLive(): List<Category>

    /** The live categories with something in them: at least one channel that isn't hidden. */
    @Query(
        """
        SELECT sourceId, id AS categoryId FROM categories
        WHERE kind = 'LIVE' AND $CATEGORY_ON AND EXISTS (
            SELECT 1 FROM channels
            WHERE channels.sourceId = categories.sourceId AND channels.categoryId = categories.id AND channels.hidden = 0
        )
        """
    )
    fun observeFilled(): Flow<List<CategoryRef>>

    /**
     * Minimal id+name rows of one provider's live categories, for the re-normalise pass. Never by id
     * alone: another provider, or this one's films, may use the same number for something else.
     */
    @Query("SELECT id, name FROM categories WHERE sourceId = :sourceId AND kind = 'LIVE'")
    suspend fun liveNamesFor(sourceId: Long): List<CategoryName>

    @Upsert
    suspend fun upsertAll(categories: List<Category>)

    /** Removes the categories of one kind that a provider no longer has. */
    @Query("DELETE FROM categories WHERE sourceId = :sourceId AND kind = :kind AND id NOT IN (:keep)")
    suspend fun deleteAllBut(sourceId: Long, kind: StreamKind, keep: List<String>)

    @Query("DELETE FROM categories WHERE sourceId = :sourceId AND kind = :kind AND id = :id")
    suspend fun delete(sourceId: Long, kind: StreamKind, id: String)

    @Query("DELETE FROM categories WHERE sourceId = :sourceId")
    suspend fun deleteForSource(sourceId: Long)
}

/** Projection for [CategoryDao.observeFilled]: an id alone is only unique within its provider. */
data class CategoryRef(val sourceId: Long, val categoryId: String)

/** Projection for [CategoryDao.liveNamesFor]. */
data class CategoryName(val id: String, val name: String)

/** Projection for [MovieDao.names]. */
data class MovieName(val id: Long, val name: String, val year: Int?, val imdbId: String?, val tmdbId: String?)

/** Projection for [SeriesDao.names]. */
data class SeriesName(
    val sourceId: Long,
    val seriesId: String,
    val name: String,
    val year: Int?,
    val imdbId: String?,
    val tmdbId: String?,
)

/** Projection for [ChannelDao.addresses], [MovieDao.addresses] and [EpisodeDao.addresses]. */
data class StreamAddress(val id: Long, val streamUrl: String)

/** Projection for [EpisodeDao.numbers]. */
data class EpisodeNumber(val id: Long, val seriesId: String, val season: Int, val episodeNumber: Int)

/** Projection for [PlaybackPositionDao.lastOfShows]: how far an episode was played, and which show it is of. */
data class PlayedEpisode(
    @Embedded val position: PlaybackPosition,
    val episodeId: Long,
    val sourceId: Long,
    val seriesId: String,
)

/** Projection for [MovieDao.genres] and [SeriesDao.genres]. */
data class TitleGenres(val id: Long, val sourceId: Long, val genre: String, val rating: Double?)

/** Projection for [ChannelDao.toMatch]. All of 90,000 channels is 60 MB, for these few columns. (#236) */
data class ChannelToMatch(
    val id: Long,
    val sourceId: Long,
    val name: String,
    val groupKey: String,
    val qualityRank: Int,
    val epgChannelId: String?,
    val matchedEpgId: String?,
    val epgOverrideId: String?,
)

/** Projection for [ChannelDao.channelCountsByCategory]. */
data class CategoryChannelCount(val sourceId: Long, val categoryId: String, val count: Int)

@Dao
interface EpgFeedDao {
    @Query("SELECT * FROM epg_feeds ORDER BY builtIn DESC, id")
    fun observeAll(): Flow<List<EpgFeed>>

    @Query("SELECT * FROM epg_feeds")
    suspend fun all(): List<EpgFeed>

    @Query("SELECT * FROM epg_feeds WHERE enabled = 1")
    suspend fun enabled(): List<EpgFeed>

    @Query("SELECT * FROM epg_feeds WHERE id = :id")
    suspend fun byId(id: Long): EpgFeed?

    /**
     * The provider's own guide (the panel's xmltv.php). Extra guide URLs filed under a provider
     * carry the same providerSourceId but a URL of their own, and are not it.
     */
    @Query("SELECT * FROM epg_feeds WHERE providerSourceId = :sourceId AND url IS NULL LIMIT 1")
    suspend fun forProvider(sourceId: Long): EpgFeed?

    /** Every feed filed under a provider: its own guide and any extra guide URLs (issue #109). */
    @Query("SELECT * FROM epg_feeds WHERE providerSourceId = :sourceId")
    suspend fun allForProvider(sourceId: Long): List<EpgFeed>

    /**
     * Feeds filed under a provider that no longer exists. Before issue #109 was fixed, removing a
     * provider left its guide rows behind, with no way to remove them from the settings screen.
     */
    @Query(
        "SELECT * FROM epg_feeds WHERE providerSourceId IS NOT NULL " +
            "AND providerSourceId NOT IN (SELECT id FROM sources)",
    )
    suspend fun orphaned(): List<EpgFeed>

    @Query("SELECT * FROM epg_feeds WHERE url = :url")
    suspend fun byUrl(url: String): EpgFeed?

    /** One of the curated built-in feeds, by the name it is shown under. */
    @Query("SELECT * FROM epg_feeds WHERE builtIn = 1 AND name = :name")
    suspend fun builtInByName(name: String): EpgFeed?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(feed: EpgFeed): Long

    @Update
    suspend fun update(feed: EpgFeed)

    /**
     * Points a feed at a different file.
     *
     * The sync stamps are cleared with it: the feed's last outcome described the old file,
     * and the next sync has to run against the new one rather than wait out the interval
     * on a URL that is now dead.
     */
    @Query(
        "UPDATE epg_feeds SET url = :url, lastSyncMillis = 0, lastResult = '', lastFailed = 0, " +
            "programmeCount = 0, channelCount = 0 WHERE id = :id",
    )
    suspend fun setUrl(id: Long, url: String)

    @Query("UPDATE epg_feeds SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query(
        "UPDATE epg_feeds SET lastSyncMillis = :millis, lastResult = '', lastFailed = 0, " +
            "programmeCount = :programmes, channelCount = :channels WHERE id = :id",
    )
    suspend fun markSynced(id: Long, millis: Long, programmes: Int, channels: Int)

    /**
     * The time of the last update stays as it was, so that the next refresh tries again rather than
     * waiting out the interval on a guide that never landed.
     */
    @Query("UPDATE epg_feeds SET lastResult = :reason, lastFailed = 1 WHERE id = :id")
    suspend fun markFailed(id: Long, reason: String)

    @Query("DELETE FROM epg_feeds WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface EpgChannelAliasDao {
    @Query("SELECT * FROM epg_channels")
    suspend fun all(): List<EpgChannelAlias>

    /** The channels of the guides that are switched on: what the matcher may choose from. */
    @Query("SELECT * FROM epg_channels WHERE $GUIDE_ON")
    suspend fun allSwitchedOn(): List<EpgChannelAlias>

    @Query("SELECT COUNT(*) FROM epg_channels")
    suspend fun count(): Int

    @Upsert
    suspend fun upsertAll(aliases: List<EpgChannelAlias>)

    @Query("DELETE FROM epg_channels WHERE feedId = :feedId")
    suspend fun deleteForFeed(feedId: Long)

    /** The name of the switched-off guide that [epgId] is from. Null when a guide that is on has it too, or none. */
    @Query(
        """
        SELECT name FROM epg_feeds
        WHERE enabled = 0 AND id IN (SELECT feedId FROM epg_channels WHERE epgId = :epgId)
          AND NOT EXISTS (SELECT 1 FROM epg_channels WHERE epgId = :epgId AND $GUIDE_ON)
        ORDER BY id LIMIT 1
        """
    )
    suspend fun switchedOffGuideOf(epgId: String): String?

    /** Guide channels whose name or id contains the pattern, for picking a channel's guide by hand. */
    @Query(
        """
        SELECT * FROM epg_channels
        WHERE (displayName LIKE :pattern ESCAPE '\' OR epgId LIKE :pattern ESCAPE '\') AND $GUIDE_ON
        ORDER BY displayName
        LIMIT :limit
        """
    )
    suspend fun search(pattern: String, limit: Int): List<EpgChannelAlias>
}

/**
 * The few columns of a channel that say which guide it goes by. Whole rows of tens of thousands of
 * channels would be tens of megabytes, to pick out the hundred that show sport.
 */
data class GuideLinkRow(
    val id: Long,
    val sourceId: Long,
    val streamId: String,
    val categoryId: String?,
    val groupKey: String,
    val epgOverrideId: String?,
    val epgChannelId: String?,
    val matchedEpgId: String?,
) {
    /** The same as [Channel.epgCandidates]. */
    val epgCandidates: List<String> get() = listOfNotNull(epgOverrideId, epgChannelId, matchedEpgId)
}

data class TitleRow(val id: Long, val title: String)

/** A programme with only the beginning of its description, which can run to pages. */
data class AiringRow(
    val id: Long,
    val epgChannelId: String,
    val startUtcMillis: Long,
    val endUtcMillis: Long,
    val title: String,
    val category: String?,
    val about: String?,
)

@Dao
interface ProgrammeDao {
    /** Whether the guide has anything on after [utcMillis]. */
    @Query("SELECT EXISTS (SELECT 1 FROM programmes WHERE endUtcMillis > :utcMillis)")
    suspend fun reachesBeyond(utcMillis: Long): Boolean

    /**
     * The guide grid: everything overlapping the visible window.
     *
     * Filtered by time only, never by a list of channel ids. `epgChannelId IN (:ids)` is the
     * natural way to write this and it breaks on any provider large enough to matter — SQLite
     * caps bound variables at 999 on older Android, and a real catalogue has thousands of
     * channels. Callers group the result by channel in memory instead.
     */
    @Query(
        """
        SELECT * FROM programmes
        WHERE endUtcMillis > :fromUtcMillis
          AND startUtcMillis < :toUtcMillis AND $GUIDE_ON AND $GUIDE_BEST
        ORDER BY epgChannelId, startUtcMillis
        """
    )
    fun observeWindow(fromUtcMillis: Long, toUtcMillis: Long): Flow<List<Programme>>

    @Query(
        """
        SELECT * FROM programmes
        WHERE endUtcMillis > :fromUtcMillis
          AND startUtcMillis < :toUtcMillis AND $GUIDE_ON AND $GUIDE_BEST
        ORDER BY epgChannelId, startUtcMillis
        """
    )
    suspend fun window(fromUtcMillis: Long, toUtcMillis: Long): List<Programme>

    /**
     * The guide window for a *bounded* set of guide channel ids — one category's worth. Callers
     * must keep [channelIds] under SQLite's bound-variable cap (see [EpgRepository.observeWindowFor],
     * which chunks); this is what lets a category tap read a few hundred programmes instead of the
     * whole catalogue's window. Uses the `epgChannelId` index.
     */
    @Query(
        """
        SELECT * FROM programmes
        WHERE epgChannelId IN (:channelIds)
          AND endUtcMillis > :fromUtcMillis
          AND startUtcMillis < :toUtcMillis AND $GUIDE_ON AND $GUIDE_BEST
        """
    )
    fun observeWindowFor(channelIds: List<String>, fromUtcMillis: Long, toUtcMillis: Long): Flow<List<Programme>>

    @Query(
        """
        SELECT * FROM programmes
        WHERE epgChannelId IN (:channelIds)
          AND endUtcMillis > :fromUtcMillis
          AND startUtcMillis < :toUtcMillis AND $GUIDE_ON AND $GUIDE_BEST
        """
    )
    suspend fun windowFor(channelIds: List<String>, fromUtcMillis: Long, toUtcMillis: Long): List<Programme>

    /** What is on right now, for the channel list's "now playing" line. */
    @Query(
        """
        SELECT * FROM programmes
        WHERE startUtcMillis <= :nowUtcMillis AND endUtcMillis > :nowUtcMillis AND $GUIDE_ON AND $GUIDE_BEST
        """
    )
    fun observeNow(nowUtcMillis: Long): Flow<List<Programme>>

    @Query(
        """
        SELECT * FROM programmes
        WHERE startUtcMillis <= :nowUtcMillis AND endUtcMillis > :nowUtcMillis AND $GUIDE_ON AND $GUIDE_BEST
        """
    )
    suspend fun now(nowUtcMillis: Long): List<Programme>

    @Query(
        """
        SELECT * FROM programmes
        WHERE epgChannelId = :channelId AND endUtcMillis > :nowUtcMillis AND $GUIDE_ON AND $GUIDE_BEST
        ORDER BY startUtcMillis LIMIT :limit
        """
    )
    suspend fun upcoming(channelId: String, nowUtcMillis: Long, limit: Int): List<Programme>

    /**
     * The programmes a channel has already finished, most recent first — the catch-up list.
     *
     * The guide grid starts at the current half-hour, so the past is invisible on screen even
     * though the rows are still in the table. They are exactly what the archive plays back,
     * and the `since` bound is the retention window: the guide is pruned to a day, so asking
     * for more would only cost a scan.
     */
    @Query(
        """
        SELECT * FROM programmes
        WHERE epgChannelId = :channelId
          AND endUtcMillis <= :nowUtcMillis
          AND endUtcMillis > :sinceUtcMillis AND $GUIDE_ON AND $GUIDE_BEST
        ORDER BY startUtcMillis DESC
        LIMIT :limit
        """
    )
    suspend fun finished(channelId: String, nowUtcMillis: Long, sinceUtcMillis: Long, limit: Int): List<Programme>

    /**
     * Guide search: programmes not yet over whose title contains the pattern, soonest first. A LIKE
     * scan rather than an index: it runs once per settled query, over a table pruned to the
     * retention window, and full-text search would double the guide's size.
     *
     * The titles have a pass of their own, for in a guide of 400,000 programmes that takes a tenth of
     * the time that the descriptions take. The `+` makes it one pass over the file; see below.
     */
    @Query(
        """
        SELECT * FROM programmes
        WHERE +endUtcMillis > :afterUtcMillis AND title LIKE :pattern ESCAPE '\' AND $GUIDE_ON AND $GUIDE_BEST
        ORDER BY startUtcMillis
        LIMIT :limit
        """
    )
    suspend fun searchTitles(pattern: String, afterUtcMillis: Long, limit: Int): List<Programme>

    /** The rest of what a search finds: programmes that have the pattern in their description only. */
    @Query(
        """
        SELECT * FROM programmes
        WHERE +endUtcMillis > :afterUtcMillis
          AND description LIKE :pattern ESCAPE '\' AND title NOT LIKE :pattern ESCAPE '\' AND $GUIDE_ON AND $GUIDE_BEST
        ORDER BY startUtcMillis
        LIMIT :limit
        """
    )
    suspend fun searchDescriptions(pattern: String, afterUtcMillis: Long, limit: Int): List<Programme>

    // ---- Reading through the whole guide (the Sports page) ----
    //
    // Half a million rows, and no index says which of them are sport. They are read in the order they are
    // stored, a part at a time: one pass over the file, little of it in memory, and it can be broken off.
    // The `+` keeps SQLite from going by the end-time index instead, which visits nearly all the same
    // rows one by one, all over the file, and took five times as long.

    /** The first row after [afterId], or null when there are no more. */
    @Query("SELECT MIN(id) FROM programmes WHERE id > :afterId")
    suspend fun nextId(afterId: Long): Long?

    /**
     * The programmes in one part of the table that are filed under anything but [categories]. Those are
     * the ones the caller has no use for, as far as it knows them; at most 900, as SQLite on older
     * Android takes no more values.
     */
    @Query(
        """
        SELECT id, epgChannelId, startUtcMillis, endUtcMillis, title, category, substr(description, 1, :aboutLength) AS about
        FROM programmes
        WHERE id >= :fromId AND id <= :upToId AND category NOT IN (:categories)
          AND +endUtcMillis > :endsAfter AND startUtcMillis >= :startsFrom AND startUtcMillis < :startsBefore
          AND $GUIDE_ON AND $GUIDE_BEST
        """
    )
    suspend fun airingsNotFiledUnder(
        categories: List<String>,
        fromId: Long,
        upToId: Long,
        endsAfter: Long,
        startsFrom: Long,
        startsBefore: Long,
        aboutLength: Int,
    ): List<AiringRow>

    /** The bare titles of those that are filed under nothing, or under one of [categories] that says as little. */
    @Query(
        """
        SELECT id, title FROM programmes
        WHERE id >= :fromId AND id <= :upToId AND (category IS NULL OR category IN (:categories))
          AND +endUtcMillis > :endsAfter AND startUtcMillis >= :startsFrom AND startUtcMillis < :startsBefore
          AND $GUIDE_ON
        """
    )
    suspend fun unfiledTitles(
        categories: List<String>,
        fromId: Long,
        upToId: Long,
        endsAfter: Long,
        startsFrom: Long,
        startsBefore: Long,
    ): List<TitleRow>

    /**
     * Callers chunk [ids], which come from the queries above and so from guides that are on. The bare titles
     * can be from any of those: only the few that are picked out are worth the look at the better guides.
     */
    @Query(
        """
        SELECT id, epgChannelId, startUtcMillis, endUtcMillis, title, category, substr(description, 1, :aboutLength) AS about
        FROM programmes WHERE id IN (:ids) AND $GUIDE_BEST
        """
    )
    suspend fun airings(ids: List<Long>, aboutLength: Int): List<AiringRow>

    /** Which of these guide channels have anything that isn't over. Callers chunk [epgChannelIds]. */
    @Query("SELECT DISTINCT epgChannelId FROM programmes WHERE epgChannelId IN (:epgChannelIds) AND endUtcMillis > :nowUtcMillis AND $GUIDE_ON")
    suspend fun withProgrammes(epgChannelIds: List<String>, nowUtcMillis: Long): List<String>

    /**
     * Another value for everything that is written and for every guide switched on or off, and speaks
     * up whenever the guide changes at all. The same again after a restart if nothing has changed.
     */
    @Query(
        """
        SELECT IFNULL((SELECT MAX(id) FROM programmes), 0) || '-' ||
            IFNULL((SELECT group_concat(id, ',') FROM (SELECT id FROM epg_feeds WHERE enabled = 0 ORDER BY id)), '')
        """
    )
    fun observeGuideVersion(): Flow<String>

    @Query("SELECT COUNT(*) FROM programmes WHERE feedId = :feedId")
    suspend fun countForFeed(feedId: Long): Int

    /**
     * Distinct guide channels that actually have programmes — the match report's baseline. Grouped by
     * guide first, so that an index alone answers it: asked directly, SQLite looks every programme up in
     * the table to see which guide it is from, up to twelve times slower.
     */
    @Query(
        """
        SELECT DISTINCT epgChannelId FROM (SELECT feedId, epgChannelId FROM programmes GROUP BY feedId, epgChannelId)
        WHERE $GUIDE_ON
        """
    )
    suspend fun channelIdsWithProgrammes(): List<String>

    /**
     * Writes programmes, replacing any row with the same feed, channel and start time.
     *
     * REPLACE rather than `@Upsert`: a parsed programme has no row id, and Room's upsert falls
     * back to `UPDATE … WHERE id = ?`, which with id 0 changes nothing — so a programme whose
     * title or end time the provider corrected kept the old one.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(programmes: List<Programme>)

    /** The newest refresh number this feed has written, 0 if none. */
    @Query("SELECT COALESCE(MAX(syncStamp), 0) FROM programmes WHERE feedId = :feedId")
    suspend fun latestStamp(feedId: Long): Long

    /**
     * After refresh [stamp] of a feed landed: removes that feed's older rows that the new guide
     * replaces. A row is replaced when its channel came in the new refresh and it ends after the
     * new refresh's first programme on that channel starts. That catches a programme the
     * provider moved (8:00 → 8:05 left both rows, overlapping) and one it dropped, while
     * keeping history from before the new guide's span — the catch-up list — and channels the
     * new refresh did not include.
     */
    @Query(
        """
        DELETE FROM programmes
        WHERE feedId = :feedId
          AND syncStamp < :stamp
          AND endUtcMillis > (
            SELECT MIN(n.startUtcMillis) FROM programmes AS n
            WHERE n.feedId = :feedId
              AND n.epgChannelId = programmes.epgChannelId
              AND n.syncStamp = :stamp
          )
        """
    )
    suspend fun deleteSuperseded(feedId: Long, stamp: Long): Int

    /** Housekeeping: drop anything that finished before the retention cut-off. */
    @Query("DELETE FROM programmes WHERE endUtcMillis < :beforeUtcMillis")
    suspend fun deleteEndedBefore(beforeUtcMillis: Long)

    /** The same for the guides that are switched off only. */
    @Query("DELETE FROM programmes WHERE endUtcMillis < :beforeUtcMillis AND NOT ($GUIDE_ON)")
    suspend fun deleteHiddenEndedBefore(beforeUtcMillis: Long)

    @Query("DELETE FROM programmes WHERE feedId = :feedId")
    suspend fun deleteForFeed(feedId: Long)
}

/** Small catalogue totals for grouped title lists. Keep the plot and artwork out of counts. */
data class ShelfCount(val sourceId: Long, val categoryId: String?, val total: Int)

/** One progress record per provider title, including manual ticks. No cross-provider merging. */
data class ShelfProgress(
    val id: Long, val sourceId: Long, val categoryId: String?, val lastPlayed: Long,
    val positionMillis: Long, val durationMillis: Long, val isWatched: Boolean,
) {
    val progress: Float? get() = if (durationMillis > 1 && positionMillis in 1 until durationMillis &&
        positionMillis.toDouble() / durationMillis <= .95) positionMillis.toFloat() / durationMillis else null
}

/** Check the login in the transaction that writes a delayed provider response.
 * Changing the display name or the guide layout should not invalidate a request. */
interface VodOwner {
    @Query("SELECT * FROM sources WHERE id = :sourceId")
    suspend fun vodSource(sourceId: Long): Source?

    suspend fun sameLogin(source: Source): Boolean {
        val current = vodSource(source.id) ?: return false
        return current.kind == source.kind && current.url == source.url &&
            current.username == source.username && current.password == source.password
    }
}

@Dao
interface MovieDao : VodOwner {
    @Query(
        """SELECT sourceId, categoryId, COUNT(*) AS total FROM movies
        WHERE $MOVIES_OPEN AND (:provider IS NULL OR sourceId = :provider)
        GROUP BY sourceId, categoryId""",
    )
    fun shelfCounts(provider: Long?, closed: String): Flow<List<ShelfCount>>

    // Even All only materialises identifiers. Fetch the poster rows around the cursor separately.
    @Query(
        """SELECT id FROM movies
        WHERE $MOVIES_OPEN AND (:provider IS NULL OR sourceId = :provider)
            AND (:category IS NULL OR categoryId = :category)
        ORDER BY CASE WHEN :grouped THEN sourceId END,
                 CASE WHEN :grouped THEN categoryId END,
                 CASE WHEN :orderBy = 'NAME' THEN name END COLLATE NOCASE,
                 CASE WHEN :orderBy = 'RATING' THEN rating END DESC,
                 CASE WHEN :orderBy = 'ADDED' THEN addedMillis END DESC, id
        LIMIT :limit""",
    )
    suspend fun shelfIds(provider: Long?, category: String?, closed: String, orderBy: String, grouped: Boolean, limit: Int = -1): List<Long>

    @Query(
        """SELECT id, genre, rating FROM movies
        WHERE $MOVIES_OPEN AND (:sourceId IS NULL OR sourceId = :sourceId)
        ORDER BY addedMillis DESC""",
    )
    fun homeTitles(sourceId: Long?, closed: String): android.database.Cursor

    @Query(
        """
        SELECT * FROM movies
        WHERE (:sourceId IS NULL OR sourceId = :sourceId)
          AND (:categoryId IS NULL OR categoryId = :categoryId) AND $MOVIES_ON
        ORDER BY addedMillis DESC, name
        """
    )
        fun observe(categoryId: String?, sourceId: Long?): Flow<List<Movie>>

    @Query("SELECT * FROM movies WHERE favourite = 1 AND $MOVIES_ON ORDER BY name")
    fun observeFavourites(): Flow<List<Movie>>

    @Query("SELECT * FROM movies WHERE name LIKE '%' || :query || '%' AND $MOVIES_ON ORDER BY name LIMIT :limit")
    fun search(query: String, limit: Int = 200): Flow<List<Movie>>

    /** Accent-blind search's loose first pass — see [ChannelDao.searchLoose]. */
    @Query(
        """
        SELECT id, name FROM movies WHERE name LIKE '%' || :pattern || '%' AND $MOVIES_OPEN
        ORDER BY (name LIKE '%' || :typed || '%') DESC, name, id
        LIMIT :limit
        """
    )
    fun searchLoose(pattern: String, typed: String, closed: String, limit: Int): Flow<List<TitleSearchCandidate>>

    /** Newest-first, for the "Recently Added" home row. Reactive so it fills in as VOD sync lands. */
    @Query(
        """
        SELECT * FROM movies WHERE $MOVIES_OPEN AND (:sourceId IS NULL OR sourceId = :sourceId)
        ORDER BY addedMillis DESC LIMIT :limit
        """
    )
    fun observeRecentlyAdded(limit: Int, sourceId: Long?, closed: String): Flow<List<Movie>>

    /** Every movie on disk, newest first, those of switched-off providers too: for sync, not to show. */
    @Query("SELECT * FROM movies ORDER BY addedMillis DESC")
    suspend fun all(): List<Movie>

    /** How many movies are on disk. */
    @Query("SELECT COUNT(*) FROM movies")
    suspend fun count(): Int

    /**
     * Every movie of the providers that are switched on, or of one of them, newest first, without
     * the categories that are hidden — the working set for the Kotlin-side feeds (by-genre grouping, genre-affinity recommendations,
     * more-like-this). One pass over a few thousand rows is cheap; per-genre `LIKE` queries would
     * multiply round-trips and risk substring false positives.
     */
    @Query(
        """
        SELECT * FROM movies WHERE $MOVIES_OPEN AND (:sourceId IS NULL OR sourceId = :sourceId)
        ORDER BY addedMillis DESC
        """
    )
    suspend fun shown(sourceId: Long?, closed: String): List<Movie>

    /** How many movies [shown] would give. A cheap COUNT the home feeds use to tell "the library
     *  grew" from "same as last time" without loading every row (see VodViewModel.loadHomeFeeds). */
    @Query("SELECT COUNT(*) FROM movies WHERE $MOVIES_OPEN AND (:sourceId IS NULL OR sourceId = :sourceId)")
    suspend fun shownCount(sourceId: Long?, closed: String): Int

    /** The genres of every other film [shown] would give, in the same order: for "More like this". */
    @Query(
        """
        SELECT id, sourceId, genre, rating FROM movies
        WHERE genre IS NOT NULL AND genre != '' AND id != :except AND $MOVIES_OPEN
        ORDER BY addedMillis DESC
        """
    )
    suspend fun genres(except: Long, closed: String): List<TitleGenres>

    /**
     * Fallback for More-Like-This when a movie has no genre to match on: other titles from the same
     * source (and category, when it has one), best-rated first. Never returns the movie itself.
     */
    @Query(
        """
        SELECT * FROM movies
        WHERE sourceId = :sourceId AND id != :excludeId
          AND (:categoryId IS NULL OR categoryId = :categoryId) AND $MOVIES_OPEN
        ORDER BY rating DESC, addedMillis DESC
        LIMIT :limit
        """
    )
    suspend fun similarByCategory(sourceId: Long, categoryId: String?, excludeId: Long, closed: String, limit: Int): List<Movie>

    /**
     * Movies a person is billed in — the Plex-style "click an actor, see everything with them".
     * A substring `LIKE` over the comma-separated `cast` string: cheap and correct enough for a few
     * thousand VOD rows, where a full credits table would be over-engineering. Blank/absent cast is
     * excluded so an empty name never matches every row. Best-rated, then newest, first.
     */
    @Query(
        """
        SELECT * FROM movies
        WHERE $MOVIES_OPEN AND `cast` IS NOT NULL AND `cast` != '' AND `cast` LIKE '%' || :name || '%'
        ORDER BY rating DESC, addedMillis DESC
        LIMIT :limit
        """
    )
    suspend fun moviesWithActor(name: String, closed: String, limit: Int): List<Movie>

    /** Movies a person directed. See [moviesWithActor]; same shape over the `director` field. */
    @Query(
        """
        SELECT * FROM movies
        WHERE $MOVIES_OPEN AND director IS NOT NULL AND director != '' AND director LIKE '%' || :name || '%'
        ORDER BY rating DESC, addedMillis DESC
        LIMIT :limit
        """
    )
    suspend fun moviesByDirector(name: String, closed: String, limit: Int): List<Movie>

    /** Every film on show, with only what it takes to recognise one: for comparing the lot with a list from elsewhere. */
    @Query("SELECT id, name, year, imdbId, tmdbId FROM movies WHERE $MOVIES_ON")
    suspend fun names(): List<MovieName>

    /** Where every film is. The oldest row comes last, so that it wins in a map if two have one address. */
    @Query("SELECT id, streamUrl FROM movies ORDER BY id DESC")
    suspend fun addresses(): List<StreamAddress>

    @Query("SELECT * FROM movies WHERE id = :id")
    suspend fun byId(id: Long): Movie?

    @Query("SELECT * FROM movies WHERE id = :id")
    fun observeById(id: Long): Flow<Movie?>

    /** Details may arrive after a sync or a change to My list. Never write the old row back. */
    @Transaction
    suspend fun enrich(details: Movie, source: Source? = null): Movie? {
        if (source != null && !sameLogin(source)) return null
        val current = byId(details.id) ?: return null
        if (current.sourceId != details.sourceId || current.streamId != details.streamId) return null
        val updated = current.copy(
            posterUrl = current.posterUrl ?: details.posterUrl,
            backdropUrl = current.backdropUrl ?: details.backdropUrl,
            plot = current.plot ?: details.plot,
            cast = current.cast ?: details.cast,
            genre = current.genre ?: details.genre,
            tmdbId = current.tmdbId ?: details.tmdbId,
            rating = current.rating ?: details.rating,
            year = current.year ?: details.year,
            director = current.director ?: details.director,
            durationSeconds = current.durationSeconds ?: details.durationSeconds,
        )
        if (current != updated) upsertAll(listOf(updated))
        return updated
    }

    @Query("SELECT * FROM movies WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<Movie>

    @Query("SELECT * FROM movies WHERE id IN (:ids) AND $MOVIES_OPEN")
    suspend fun searchByIds(ids: List<Long>, closed: String): List<Movie>

    /** Stream URL is the cross-device key: the same film has the same URL on the same provider. */
    @Query("SELECT * FROM movies WHERE streamUrl = :url LIMIT 1")
    suspend fun byStreamUrl(url: String): Movie?

    @Query("UPDATE movies SET favourite = NOT favourite WHERE id = :id")
    suspend fun toggleFavourite(id: Long)

    @Query("UPDATE movies SET favourite = :favourite WHERE id = :id")
    suspend fun setFavourite(id: Long, favourite: Boolean)

    // --- Sync: favourites by stream URL ---
    @Query("SELECT streamUrl FROM movies WHERE favourite = 1")
    suspend fun favouriteUrls(): List<String>

    @Query("UPDATE movies SET favourite = 1 WHERE streamUrl = :url")
    suspend fun markFavouriteByUrl(url: String)

    @Upsert
    suspend fun upsertAll(movies: List<Movie>)

    @Query("SELECT * FROM movies WHERE sourceId = :sourceId AND streamId IN (:streamIds)")
    suspend fun byStreamIds(sourceId: Long, streamIds: List<String>): List<Movie>

    @Query("SELECT id, streamId AS itemId FROM movies WHERE sourceId = :sourceId")
    suspend fun storedIds(sourceId: Long): List<StoredId>

    /** The categories that a provider has films in. */
    @Query("SELECT DISTINCT categoryId FROM movies WHERE sourceId = :sourceId AND categoryId IS NOT NULL")
    suspend fun categoriesUsed(sourceId: Long): List<String>

    @Query("DELETE FROM movies WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    /**
     * Stores a downloaded list over what is here already. A film keeps its row, because favourites
     * and watch positions go by that, and keeps details that were looked up for it. Only what
     * changed is written, so a refresh that brings nothing new costs little.
     *
     * With [complete] the list is all there is, and films it doesn't name are removed. That is for
     * the user's own server: a provider's list can come back cut short.
     */
    @Transaction
    suspend fun store(sourceId: Long, incoming: List<Movie>, complete: Boolean = false) {
        val seen = HashSet<String>()
        incoming.asSequence().filter { seen.add(it.streamId) }.chunked(UPSERT_CHUNK).forEach { part ->
            val stored = byStreamIds(sourceId, part.map { it.streamId }).associateBy { it.streamId }
            val changed = part.map { film -> stored[film.streamId]?.let(film::replacing) ?: film }
                .filter { it != stored[it.streamId] }
            if (changed.isNotEmpty()) upsertAll(changed)
        }
        if (complete) {
            storedIds(sourceId).notAmong(seen).chunked(UPSERT_CHUNK).forEach { deleteByIds(it) }
        }
    }

    /**
     * Changes how every address kept for one provider begins, after its server moved or its login
     * changed. [from] ends where the part that stays the same starts.
     */
    @Query(
        """
        UPDATE movies SET
            streamUrl = CASE WHEN substr(streamUrl, 1, length(:from)) = :from
                THEN :to || substr(streamUrl, length(:from) + 1) ELSE streamUrl END,
            posterUrl = CASE WHEN substr(posterUrl, 1, length(:from)) = :from
                THEN :to || substr(posterUrl, length(:from) + 1) ELSE posterUrl END,
            backdropUrl = CASE WHEN substr(backdropUrl, 1, length(:from)) = :from
                THEN :to || substr(backdropUrl, length(:from) + 1) ELSE backdropUrl END
        WHERE sourceId = :sourceId
        """
    )
    suspend fun moveAddresses(sourceId: Long, from: String, to: String)

    @Query("DELETE FROM movies WHERE sourceId = :sourceId")
    suspend fun deleteForSource(sourceId: Long)
}

@Dao
interface SeriesDao : VodOwner {
    @Query(
        """SELECT sourceId, categoryId, COUNT(*) AS total FROM series
        WHERE $SERIES_OPEN AND (:provider IS NULL OR sourceId = :provider)
        GROUP BY sourceId, categoryId""",
    )
    fun shelfCounts(provider: Long?, closed: String): Flow<List<ShelfCount>>

    // Even All only materialises identifiers. Fetch the poster rows around the cursor separately.
    @Query(
        """SELECT id FROM series
        WHERE $SERIES_OPEN AND (:provider IS NULL OR sourceId = :provider)
            AND (:category IS NULL OR categoryId = :category)
        ORDER BY CASE WHEN :grouped THEN sourceId END,
                 CASE WHEN :grouped THEN categoryId END,
                 CASE WHEN :orderBy = 'NAME' THEN name END COLLATE NOCASE,
                 CASE WHEN :orderBy = 'RATING' THEN rating END DESC,
                 CASE WHEN :orderBy = 'ADDED' THEN addedMillis END DESC, id
        LIMIT :limit""",
    )
    suspend fun shelfIds(provider: Long?, category: String?, closed: String, orderBy: String, grouped: Boolean, limit: Int = -1): List<Long>

    @Query(
        """SELECT id, genre FROM series
        WHERE $SERIES_OPEN AND (:sourceId IS NULL OR sourceId = :sourceId)
        ORDER BY addedMillis DESC""",
    )
    fun homeTitles(sourceId: Long?, closed: String): android.database.Cursor

    @Query("SELECT * FROM series WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<Series>

    @Query("SELECT * FROM series WHERE id IN (:ids) AND $SERIES_OPEN")
    suspend fun searchByIds(ids: List<Long>, closed: String): List<Series>

    @Query(
        """
        SELECT * FROM series
        WHERE (:sourceId IS NULL OR sourceId = :sourceId)
          AND (:categoryId IS NULL OR categoryId = :categoryId) AND $SERIES_ON
        ORDER BY addedMillis DESC, name
        """
    )
        fun observe(categoryId: String?, sourceId: Long?): Flow<List<Series>>

    @Query("SELECT * FROM series WHERE name LIKE '%' || :query || '%' AND $SERIES_ON ORDER BY name LIMIT :limit")
    fun search(query: String, limit: Int = 200): Flow<List<Series>>

    /** Accent-blind search's loose first pass — see [ChannelDao.searchLoose]. */
    @Query(
        """
        SELECT id, name FROM series WHERE name LIKE '%' || :pattern || '%' AND $SERIES_OPEN
        ORDER BY (name LIKE '%' || :typed || '%') DESC, name, id
        LIMIT :limit
        """
    )
    fun searchLoose(pattern: String, typed: String, closed: String, limit: Int): Flow<List<TitleSearchCandidate>>

    /** Newest-first, for the "Recently Added" home row. Reactive so it fills in as VOD sync lands. */
    @Query(
        """
        SELECT * FROM series WHERE $SERIES_OPEN AND (:sourceId IS NULL OR sourceId = :sourceId)
        ORDER BY addedMillis DESC LIMIT :limit
        """
    )
    fun observeRecentlyAdded(limit: Int, sourceId: Long?, closed: String): Flow<List<Series>>

    /** Every series on disk, newest first, those of switched-off providers too. */
    @Query("SELECT * FROM series ORDER BY addedMillis DESC")
    suspend fun all(): List<Series>

    /** How many series are on disk. */
    @Query("SELECT COUNT(*) FROM series")
    suspend fun count(): Int

    /** Every series of the providers that are switched on, or of one of them, newest first —
     *  working set for the Kotlin-side by-genre / more-like-this feeds. */
    @Query(
        """
        SELECT * FROM series WHERE $SERIES_OPEN AND (:sourceId IS NULL OR sourceId = :sourceId)
        ORDER BY addedMillis DESC
        """
    )
    suspend fun shown(sourceId: Long?, closed: String): List<Series>

    /** See [MovieDao.genres]. */
    @Query(
        """
        SELECT id, sourceId, genre, rating FROM series
        WHERE genre IS NOT NULL AND genre != '' AND id != :except AND $SERIES_OPEN
        ORDER BY addedMillis DESC
        """
    )
    suspend fun genres(except: Long, closed: String): List<TitleGenres>

    /** How many series [shown] would give — the cheap "did the library grow" check for the home feeds. */
    @Query("SELECT COUNT(*) FROM series WHERE $SERIES_OPEN AND (:sourceId IS NULL OR sourceId = :sourceId)")
    suspend fun shownCount(sourceId: Long?, closed: String): Int

    /** Fallback for More-Like-This when a series has no genre: same source/category, best-rated first. */
    @Query(
        """
        SELECT * FROM series
        WHERE sourceId = :sourceId AND id != :excludeId
          AND (:categoryId IS NULL OR categoryId = :categoryId) AND $SERIES_OPEN
        ORDER BY rating DESC, addedMillis DESC
        LIMIT :limit
        """
    )
    suspend fun similarByCategory(sourceId: Long, categoryId: String?, excludeId: Long, closed: String, limit: Int): List<Series>

    /** Series a person is billed in — the show half of "click an actor, see everything". See
     *  [MovieDao.moviesWithActor]. */
    @Query(
        """
        SELECT * FROM series
        WHERE $SERIES_OPEN AND `cast` IS NOT NULL AND `cast` != '' AND `cast` LIKE '%' || :name || '%'
        ORDER BY rating DESC, addedMillis DESC
        LIMIT :limit
        """
    )
    suspend fun seriesWithActor(name: String, closed: String, limit: Int): List<Series>

    @Query("SELECT * FROM series WHERE favourite = 1 ORDER BY name")
    fun observeFavourites(): Flow<List<Series>>

    /** Every show on show. See [MovieDao.names]. */
    @Query("SELECT sourceId, seriesId, name, year, imdbId, tmdbId FROM series WHERE $SERIES_ON")
    suspend fun names(): List<SeriesName>

    @Query("SELECT * FROM series WHERE id = :id")
    suspend fun byId(id: Long): Series?

    @Query("SELECT * FROM series WHERE id = :id")
    fun observeById(id: Long): Flow<Series?>

    /** Details may arrive after a sync or a change to My list. Never write the old row back. */
    @Transaction
    suspend fun enrich(details: Series, source: Source? = null): Series? {
        if (source != null && !sameLogin(source)) return null
        val current = byId(details.id) ?: return null
        if (current.sourceId != details.sourceId || current.seriesId != details.seriesId) return null
        val updated = current.copy(
            posterUrl = current.posterUrl ?: details.posterUrl,
            backdropUrl = current.backdropUrl ?: details.backdropUrl,
            plot = current.plot ?: details.plot,
            cast = current.cast ?: details.cast,
            genre = current.genre ?: details.genre,
            tmdbId = current.tmdbId ?: details.tmdbId,
            rating = current.rating ?: details.rating,
            year = current.year ?: details.year,
        )
        if (current != updated) upsertAll(listOf(updated))
        return updated
    }

    @Query("SELECT * FROM series WHERE sourceId = :sourceId AND seriesId = :seriesId LIMIT 1")
    suspend fun byProviderId(sourceId: Long, seriesId: String): Series?

    @Query("SELECT * FROM series WHERE seriesId IN (:seriesIds)")
    suspend fun byProviderIds(seriesIds: List<String>): List<Series>

    @Query("UPDATE series SET favourite = NOT favourite WHERE id = :id")
    suspend fun toggleFavourite(id: Long)

    @Query("UPDATE series SET favourite = :favourite WHERE id = :id")
    suspend fun setFavourite(id: Long, favourite: Boolean)

    // --- Sync: favourites by provider series id (series carry no stream URL) ---
    @Query("SELECT seriesId FROM series WHERE favourite = 1")
    suspend fun favouriteSeriesIds(): List<String>

    @Query("UPDATE series SET favourite = 1 WHERE seriesId = :seriesId")
    suspend fun markFavouriteBySeriesId(seriesId: String)

    @Upsert
    suspend fun upsertAll(items: List<Series>)

    @Query("SELECT * FROM series WHERE sourceId = :sourceId AND seriesId IN (:seriesIds)")
    suspend fun bySeriesIds(sourceId: Long, seriesIds: List<String>): List<Series>

    @Query("SELECT id, seriesId AS itemId FROM series WHERE sourceId = :sourceId")
    suspend fun storedIds(sourceId: Long): List<StoredId>

    @Query("SELECT DISTINCT categoryId FROM series WHERE sourceId = :sourceId AND categoryId IS NOT NULL")
    suspend fun categoriesUsed(sourceId: Long): List<String>

    @Query("DELETE FROM series WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    /** See [MovieDao.store]. */
    @Transaction
    suspend fun store(sourceId: Long, incoming: List<Series>, complete: Boolean = false) {
        val seen = HashSet<String>()
        incoming.asSequence().filter { seen.add(it.seriesId) }.chunked(UPSERT_CHUNK).forEach { part ->
            val stored = bySeriesIds(sourceId, part.map { it.seriesId }).associateBy { it.seriesId }
            val changed = part.map { show -> stored[show.seriesId]?.let(show::replacing) ?: show }
                .filter { it != stored[it.seriesId] }
            if (changed.isNotEmpty()) upsertAll(changed)
        }
        if (complete) {
            storedIds(sourceId).notAmong(seen).chunked(UPSERT_CHUNK).forEach { deleteByIds(it) }
        }
    }

    /** See [MovieDao.moveAddresses]. A show has no stream of its own, only pictures. */
    @Query(
        """
        UPDATE series SET
            posterUrl = CASE WHEN substr(posterUrl, 1, length(:from)) = :from
                THEN :to || substr(posterUrl, length(:from) + 1) ELSE posterUrl END,
            backdropUrl = CASE WHEN substr(backdropUrl, 1, length(:from)) = :from
                THEN :to || substr(backdropUrl, length(:from) + 1) ELSE backdropUrl END
        WHERE sourceId = :sourceId
        """
    )
    suspend fun moveAddresses(sourceId: Long, from: String, to: String)

    @Query("DELETE FROM series WHERE sourceId = :sourceId")
    suspend fun deleteForSource(sourceId: Long)
}

// Read the same playable episodes for the strip, next-up, history and
// watched counts. Keep legacy data and positions, but skip malformed episode
// IDs and padded duplicates when the canonical ID already exists.
private const val CLEAN_ID = "TRIM(raw.episodeId, char(9,10,13,32))"
private const val PLAYABLE_EPISODES = """(
    SELECT raw.* FROM episodes raw
    WHERE ($CLEAN_ID NOT IN ('', 'null', 'true', 'false') AND
           (raw.episodeId = $CLEAN_ID OR NOT EXISTS (
               SELECT 1 FROM episodes clean
               WHERE clean.sourceId = raw.sourceId AND clean.episodeId = $CLEAN_ID
           )))
       OR NOT EXISTS (SELECT 1 FROM sources WHERE id = raw.sourceId AND kind = 'XTREAM')
)"""
private const val SHOW_EPISODES = "sourceId = :sourceId AND seriesId = :seriesId"

@Dao
interface EpisodeDao : VodOwner {
    @Query("SELECT EXISTS(SELECT 1 FROM $PLAYABLE_EPISODES WHERE $SHOW_EPISODES)")
    suspend fun hasEpisodes(sourceId: Long, seriesId: String): Boolean

    @Query("SELECT * FROM $PLAYABLE_EPISODES WHERE $SHOW_EPISODES ORDER BY season, episodeNumber")
    fun observeForSeries(sourceId: Long, seriesId: String): Flow<List<Episode>>

    @Query("SELECT * FROM episodes WHERE id = :id")
    suspend fun byId(id: Long): Episode?

    @Query("SELECT * FROM episodes WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<Episode>

    @Query(
        """
        SELECT * FROM $PLAYABLE_EPISODES WHERE $SHOW_EPISODES
          AND (season > :season OR (season = :season AND episodeNumber > :episodeNumber))
        ORDER BY season, episodeNumber
        LIMIT 1
        """
    )
    suspend fun nextForSeries(sourceId: Long, seriesId: String, season: Int, episodeNumber: Int): Episode?

    /** Which episodes of these shows are stored, for no more shows than SQLite takes in one question (999). */
    @Query("SELECT id, seriesId, season, episodeNumber FROM $PLAYABLE_EPISODES WHERE sourceId = :sourceId AND seriesId IN (:seriesIds)")
    suspend fun numbers(sourceId: Long, seriesIds: List<String>): List<EpisodeNumber>

    /** See [MovieDao.addresses]. */
    @Query("SELECT id, streamUrl FROM episodes ORDER BY id DESC")
    suspend fun addresses(): List<StreamAddress>

    @Query("SELECT * FROM episodes WHERE streamUrl = :url LIMIT 1")
    suspend fun byStreamUrl(url: String): Episode?

    /**
     * Every episode, for the sync receiver's `hash -> url` index. See [app.opentv.sync.SyncKeys]:
     * a peer's bundle carries SHA-256 keys, never URLs, so resolving one means having this
     * device's own URLs in hand.
     */
    @Query("SELECT * FROM episodes")
    suspend fun all(): List<Episode>

    @Upsert
    suspend fun upsertAll(episodes: List<Episode>)

    @Query("SELECT * FROM episodes WHERE sourceId = :sourceId AND episodeId IN (:episodeIds)")
    suspend fun byEpisodeIds(sourceId: Long, episodeIds: List<String>): List<Episode>

    @Query("SELECT id, episodeId AS itemId FROM episodes WHERE sourceId = :sourceId AND seriesId = :seriesId")
    suspend fun storedIds(sourceId: Long, seriesId: String): List<StoredId>

    @Query("DELETE FROM episodes WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    // Older versions accepted IDs padded with spaces. Correct them in
    // place so a refresh keeps the row ID used by playback and downloads.
    @Query("UPDATE OR IGNORE episodes SET episodeId = :clean WHERE id = :id")
    suspend fun correctId(id: Long, clean: String): Int

    // Both IDs can already exist on an older installation. Keep the newest
    // position per profile on the playable row, preferring it on ties. Moving
    // the old key also prevents a later refresh from undoing a History removal.
    @Query("""
        DELETE FROM playback_positions WHERE mediaKey = :oldKey AND EXISTS (
            SELECT 1 FROM playback_positions saved
            WHERE saved.mediaKey = :newKey AND saved.profileId = playback_positions.profileId
              AND saved.updatedAtMillis >= playback_positions.updatedAtMillis
        )
    """)
    suspend fun discardSupersededPosition(oldKey: String, newKey: String)

    @Query("UPDATE OR REPLACE playback_positions SET mediaKey = :newKey WHERE mediaKey = :oldKey")
    suspend fun movePosition(oldKey: String, newKey: String)

    @Query("""
        SELECT mediaKey FROM playback_positions WHERE mediaKey IN (:keys)
        UNION SELECT mediaKey FROM downloads WHERE mediaKey IN (:keys)
    """)
    suspend fun usedEpisodeKeys(keys: List<String>): List<String>

    // A download is identified by its own row, so two local files can
    // share an episode's resume key without moving or overwriting either.
    @Query("UPDATE downloads SET mediaKey = :newKey WHERE mediaKey = :oldKey AND sourceId = :sourceId")
    suspend fun moveDownloadKey(sourceId: Long, oldKey: String, newKey: String)

    @Transaction
    suspend fun storeXtream(source: Source, seriesId: String, incoming: List<Episode>): Boolean {
        if (!sameLogin(source)) return false
        if (incoming.isNotEmpty()) {
            val incomingIds by lazy(LazyThreadSafetyMode.NONE) { incoming.mapTo(hashSetOf()) { it.episodeId } }
            val stored = storedIds(source.id, seriesId)
            val canonical by lazy(LazyThreadSafetyMode.NONE) { stored.associateTo(hashMapOf()) { it.itemId to it.id } }
            val duplicates = mutableMapOf<String, String>()
            for ((row, raw) in stored) {
                val clean = raw.trim()
                if (clean == raw || clean !in incomingIds) continue
                val existing = canonical[clean]
                if (existing != null) duplicates["ep:$row"] = "ep:$existing"
                else if (correctId(row, clean) != 0) canonical[clean] = row
            }
            // Check the old keys together. Most will have nothing to move.
            // Room expands the parameter list twice, with a 999-variable limit.
            for (batch in duplicates.keys.chunked(450)) {
                for (oldKey in usedEpisodeKeys(batch)) {
                    val newKey = duplicates.getValue(oldKey)
                    discardSupersededPosition(oldKey, newKey)
                    movePosition(oldKey, newKey)
                    moveDownloadKey(source.id, oldKey, newKey)
                }
            }
            store(source.id, seriesId, incoming)
        }
        return true
    }

    /** Stores one show's episodes. See [MovieDao.store]. */
    @Transaction
    suspend fun store(sourceId: Long, seriesId: String, incoming: List<Episode>, complete: Boolean = false) {
        val seen = HashSet<String>()
        incoming.asSequence().filter { seen.add(it.episodeId) }.chunked(UPSERT_CHUNK).forEach { part ->
            val stored = byEpisodeIds(sourceId, part.map { it.episodeId }).associateBy { it.episodeId }
            val changed = part.map { episode -> stored[episode.episodeId]?.let(episode::replacing) ?: episode }
                .filter { it != stored[it.episodeId] }
            if (changed.isNotEmpty()) upsertAll(changed)
        }
        if (complete) {
            storedIds(sourceId, seriesId).notAmong(seen)
                .chunked(UPSERT_CHUNK).forEach { deleteByIds(it) }
        }
    }

    /** See [MovieDao.moveAddresses]. */
    @Query(
        """
        UPDATE episodes SET
            streamUrl = CASE WHEN substr(streamUrl, 1, length(:from)) = :from
                THEN :to || substr(streamUrl, length(:from) + 1) ELSE streamUrl END,
            stillUrl = CASE WHEN substr(stillUrl, 1, length(:from)) = :from
                THEN :to || substr(stillUrl, length(:from) + 1) ELSE stillUrl END
        WHERE sourceId = :sourceId
        """
    )
    suspend fun moveAddresses(sourceId: Long, from: String, to: String)

    @Query("DELETE FROM episodes WHERE sourceId = :sourceId")
    suspend fun deleteForSource(sourceId: Long)
}

@Dao
interface PlaybackPositionDao {
    @Query(
        """
        SELECT m.id, m.sourceId, m.categoryId, p.updatedAtMillis AS lastPlayed, p.positionMillis, p.durationMillis,
               (p.durationMillis > 0 AND p.positionMillis > p.durationMillis * 0.95) AS isWatched
        FROM playback_positions p JOIN movies m ON m.id = CAST(substr(p.mediaKey, 7) AS INTEGER)
        WHERE p.profileId = :profileId AND p.mediaKey LIKE 'movie:%'
        ORDER BY p.updatedAtMillis DESC, m.id
        """
    )
    fun movieShelfProgress(profileId: Long): Flow<List<ShelfProgress>>

    // SQLite selects bare position/duration from a row attaining the single MAX. Finished
    // episodes count toward the check, which requires every available episode of this show.
    @Query(
        """
        SELECT s.id, s.sourceId, s.categoryId, MAX(p.updatedAtMillis) AS lastPlayed, p.positionMillis, p.durationMillis,
            COUNT(DISTINCT CASE WHEN p.durationMillis > 0 AND p.positionMillis > p.durationMillis * 0.95
                THEN CASE WHEN e.episodeNumber > 0 THEN e.season || ':' || e.episodeNumber ELSE 'id:' || e.id END END)
                = (SELECT COUNT(DISTINCT CASE WHEN a.episodeNumber > 0 THEN a.season || ':' || a.episodeNumber
                        ELSE 'id:' || a.id END)
                   FROM $PLAYABLE_EPISODES a WHERE a.sourceId = s.sourceId AND a.seriesId = s.seriesId) AS isWatched
        FROM playback_positions p JOIN $PLAYABLE_EPISODES e ON e.id = CAST(substr(p.mediaKey, 4) AS INTEGER)
        JOIN series s ON s.sourceId = e.sourceId AND s.seriesId = e.seriesId
        WHERE p.profileId = :profileId AND p.mediaKey LIKE 'ep:%'
        GROUP BY s.id ORDER BY lastPlayed DESC, s.id
        """
    )
    fun seriesShelfProgress(profileId: Long): Flow<List<ShelfProgress>>

    @Query("SELECT * FROM playback_positions WHERE profileId = :profileId AND mediaKey = :key")
    suspend fun get(profileId: Long, key: String): PlaybackPosition?

    @Query("SELECT * FROM playback_positions WHERE profileId = :profileId AND mediaKey = :key")
    fun observePosition(profileId: Long, key: String): Flow<PlaybackPosition?>

    /**
     * Of each show that something was played of, the episode that was played last; the newest first.
     * Leaves out plain ticks: hundreds can arrive at once from Trakt, and none of them was played here.
     */
    @Query(
        """
        SELECT p.profileId, p.mediaKey, p.positionMillis, p.durationMillis, MAX(p.updatedAtMillis) AS updatedAtMillis,
            e.id AS episodeId, e.sourceId, e.seriesId
        FROM playback_positions p JOIN $PLAYABLE_EPISODES e ON e.id = CAST(substr(p.mediaKey, 4) AS INTEGER)
        WHERE p.profileId = :profileId AND p.mediaKey LIKE 'ep:%' AND p.durationMillis != 1
        GROUP BY e.sourceId, e.seriesId
        ORDER BY updatedAtMillis DESC
        """
    )
    suspend fun lastOfShows(profileId: Long): List<PlayedEpisode>

    /** What was played besides the shows of providers, so films and all from Stremio add-ons. No plain ticks here either. */
    @Query(
        "SELECT * FROM playback_positions WHERE profileId = :profileId AND mediaKey NOT LIKE 'ep:%' AND durationMillis != 1 " +
            "ORDER BY updatedAtMillis DESC",
    )
    suspend fun playedBesidesShows(profileId: Long): List<PlaybackPosition>

    /**
     * Recent profile history, newest activity first — bounded for My View. Plain ticks (a length of
     * one) are counted apart, so that however many there are, nothing half-watched drops off the end.
     */
    @Query(
        """
        SELECT * FROM (
            SELECT * FROM playback_positions WHERE profileId = :profileId AND durationMillis != 1
            ORDER BY updatedAtMillis DESC LIMIT :limit
        ) UNION ALL SELECT * FROM (
            SELECT * FROM playback_positions WHERE profileId = :profileId AND durationMillis = 1
            ORDER BY updatedAtMillis DESC LIMIT :limit
        ) ORDER BY updatedAtMillis DESC
        """
    )
    fun observeForProfile(profileId: Long, limit: Int = 200): Flow<List<PlaybackPosition>>

    @Query("SELECT * FROM playback_positions")
    suspend fun all(): List<PlaybackPosition>

    /** One profile's whole watch history — the input to genre-affinity recommendations. */
    @Query("SELECT * FROM playback_positions WHERE profileId = :profileId")
    suspend fun forProfile(profileId: Long): List<PlaybackPosition>

    @Upsert
    suspend fun upsert(position: PlaybackPosition)

    @Upsert
    suspend fun upsertAll(positions: List<PlaybackPosition>)

    @Query("DELETE FROM playback_positions WHERE profileId = :profileId AND mediaKey = :key")
    suspend fun delete(profileId: Long, key: String)

    @Query("DELETE FROM playback_positions WHERE profileId = :profileId AND mediaKey IN (:keys)")
    suspend fun deleteAll(profileId: Long, keys: List<String>)

    /** Every episode this profile has started or finished, for the ticks on a show's page. */
    @Query("SELECT * FROM playback_positions WHERE profileId = :profileId AND mediaKey LIKE 'ep:%'")
    fun observeEpisodes(profileId: Long): Flow<List<PlaybackPosition>>

    /** What a profile has seen and begun of these shows, for no more shows than SQLite takes in one question (999). */
    @Query(
        """
        SELECT * FROM playback_positions
        WHERE profileId = :profileId AND mediaKey IN (
            SELECT 'ep:' || id FROM $PLAYABLE_EPISODES WHERE sourceId = :sourceId AND seriesId IN (:seriesIds)
        )
        """
    )
    suspend fun ofShows(profileId: Long, sourceId: Long, seriesIds: List<String>): List<PlaybackPosition>

    @Query(
        """
        SELECT * FROM playback_positions WHERE profileId = :profileId AND mediaKey IN
            (SELECT 'ep:' || id FROM $PLAYABLE_EPISODES WHERE sourceId = :sourceId AND seriesId = :seriesId)
        """
    )
    fun observeShow(profileId: Long, sourceId: Long, seriesId: String): Flow<List<PlaybackPosition>>

    /** Of what plays from Stremio add-ons. */
    @Query("SELECT * FROM playback_positions WHERE profileId = :profileId AND mediaKey LIKE 'stremio:%'")
    fun observeAddons(profileId: Long): Flow<List<PlaybackPosition>>

    @Query("SELECT DISTINCT mediaKey FROM playback_positions WHERE mediaKey LIKE 'stremio:%'")
    suspend fun addonKeys(): List<String>

        @Query(
                """
                DELETE FROM playback_positions
                WHERE profileId = :profileId
                    AND mediaKey IN (
                        SELECT 'ep:' || id FROM episodes
                        WHERE sourceId = :sourceId AND seriesId = :seriesId
                    )
                """
        )
        suspend fun deleteForSeries(profileId: Long, sourceId: Long, seriesId: String)

        @Query("DELETE FROM playback_positions WHERE profileId = :profileId")
        suspend fun deleteForProfile(profileId: Long)
}

/** Skip-intro times. See [SkipMarker] for what a scope is. */
@Dao
interface SkipMarkerDao {
    @Query("SELECT * FROM skip_markers WHERE scope IN (:scopes)")
    suspend fun forScopes(scopes: List<String>): List<SkipMarker>

    @Query("SELECT * FROM skip_markers WHERE origin = :origin")
    suspend fun byOrigin(origin: String): List<SkipMarker>

    @Upsert
    suspend fun upsertAll(markers: List<SkipMarker>)

    @Query("DELETE FROM skip_markers WHERE scope = :scope AND kind = :kind")
    suspend fun delete(scope: String, kind: SkipKind)

    /** Forgets what an online lookup said, when the viewer switches it off. */
    @Query("DELETE FROM skip_markers WHERE origin != :keepOrigin")
    suspend fun deleteAllBut(keepOrigin: String)
}

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY id")
    fun observeAll(): Flow<List<Profile>>

    @Query("SELECT * FROM profiles ORDER BY id")
    suspend fun all(): List<Profile>

    @Query("SELECT * FROM profiles WHERE name = :name LIMIT 1")
    suspend fun byName(name: String): Profile?

    @Insert
    suspend fun insert(profile: Profile): Long

    @Query("UPDATE profiles SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("DELETE FROM profiles WHERE id = :id")
    suspend fun delete(id: Long)

    /** Removing a profile takes its watch history with it. */
    @Query("DELETE FROM playback_positions WHERE profileId = :id")
    suspend fun deletePositions(id: Long)
}

@Dao
interface RecordingDao {
    /** The library, newest first — scheduled and in-progress float to the top by recency. */
    @Query("SELECT * FROM recordings ORDER BY COALESCE(NULLIF(startedAtMillis, 0), scheduledStartMillis) DESC, id DESC")
    fun observeAll(): Flow<List<Recording>>

    /** Just the ones capturing right now — the player watches this to light its Record button. */
    @Query("SELECT * FROM recordings WHERE status = 'RECORDING'")
    fun observeActive(): Flow<List<Recording>>

    @Query("SELECT * FROM recordings WHERE status = 'RECORDING'")
    suspend fun active(): List<Recording>

    @Query("SELECT * FROM recordings WHERE status = 'SCHEDULED' ORDER BY scheduledStartMillis")
    suspend fun scheduled(): List<Recording>

    @Query("SELECT * FROM recordings WHERE id = :id")
    suspend fun byId(id: Long): Recording?

    /** Snapshot of every recording — the NAS sync reads this to gather the smb:// ones to share. */
    @Query("SELECT * FROM recordings")
    suspend fun all(): List<Recording>

    /** De-dup for NAS sync: a recording's smb:// locator is its stable cross-device identity. */
    @Query("SELECT * FROM recordings WHERE filePath = :filePath LIMIT 1")
    suspend fun byFilePath(filePath: String): Recording?

    /** For series-link de-dup: has this rule already booked this programme window on this channel? */
    @Query(
        """
        SELECT COUNT(*) FROM recordings
        WHERE seriesRuleId = :ruleId AND channelId = :channelId AND scheduledStartMillis = :startMillis
        """
    )
    suspend fun countForRuleAt(ruleId: Long, channelId: Long, startMillis: Long): Int

    /** Everything a series link has booked or recorded on a channel, and what is being recorded there anyway. */
    @Query("SELECT * FROM recordings WHERE channelId = :channelId AND (seriesRuleId = :ruleId OR status = 'RECORDING')")
    suspend fun ofRule(ruleId: Long, channelId: Long): List<Recording>

    /** Any live/scheduled booking for this exact airing (same channel + start) — for manual de-dup. */
    @Query(
        """
        SELECT * FROM recordings
        WHERE channelId = :channelId AND scheduledStartMillis = :startMillis
          AND status IN ('SCHEDULED', 'RECORDING') LIMIT 1
        """
    )
    suspend fun bookingAt(channelId: Long, startMillis: Long): Recording?

    @Insert
    suspend fun insert(recording: Recording): Long

    @Update
    suspend fun update(recording: Recording)

    /** See [MovieDao.moveAddresses]. For what is still to be recorded; the rest has been. */
    @Query(
        """
        UPDATE recordings SET streamUrl = :to || substr(streamUrl, length(:from) + 1)
        WHERE sourceId = :sourceId AND status = 'SCHEDULED' AND substr(streamUrl, 1, length(:from)) = :from
        """
    )
    suspend fun moveAddresses(sourceId: Long, from: String, to: String)

    @Query("UPDATE recordings SET status = :status, error = :error WHERE id = :id")
    suspend fun setStatus(id: Long, status: RecordingStatus, error: String? = null)

    @Query("UPDATE recordings SET sizeBytes = :bytes WHERE id = :id")
    suspend fun setSize(id: Long, bytes: Long)

    /** Repoint a row at its real locator — used when a USB (SAF) capture learns its content:// URI. */
    @Query("UPDATE recordings SET filePath = :filePath WHERE id = :id")
    suspend fun setFilePath(id: Long, filePath: String)

    @Query(
        "UPDATE recordings SET status = :status, startedAtMillis = :startedAt WHERE id = :id"
    )
    suspend fun markStarted(id: Long, status: RecordingStatus, startedAt: Long)

    @Query(
        "UPDATE recordings SET status = :status, endedAtMillis = :endedAt, sizeBytes = :bytes, error = :error WHERE id = :id"
    )
    suspend fun markFinished(id: Long, status: RecordingStatus, endedAt: Long, bytes: Long, error: String?)

    @Query("DELETE FROM recordings WHERE id = :id")
    suspend fun delete(id: Long)

    /**
     * Close a row that still says RECORDING although no capture is running for it (the process was
     * killed mid-capture, or its final status write was lost). Guarded on the status so a row that
     * was finished or restarted in the meantime is left alone. Returns the number of rows changed.
     */
    @Query(
        "UPDATE recordings SET status = :status, endedAtMillis = :endedAt, sizeBytes = :bytes, error = :error " +
            "WHERE id = :id AND status = 'RECORDING'"
    )
    suspend fun closeOrphan(id: Long, status: RecordingStatus, endedAt: Long, bytes: Long, error: String?): Int

    /**
     * Close a booking whose whole slot went by without it being started, as failed with [error].
     * Guarded on the status so a booking that a due alarm started in the meantime is left alone.
     * Returns the number of rows changed.
     */
    @Query(
        "UPDATE recordings SET status = 'FAILED', endedAtMillis = :endedAt, error = :error " +
            "WHERE id = :id AND status = 'SCHEDULED'"
    )
    suspend fun closeMissed(id: Long, endedAt: Long, error: String): Int
}

@Dao
interface SeriesRuleDao {
    @Query("SELECT * FROM series_rules ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<SeriesRule>>

    @Query("SELECT * FROM series_rules WHERE enabled = 1")
    suspend fun enabled(): List<SeriesRule>

    @Query("SELECT * FROM series_rules WHERE channelId = :channelId AND titleKey = :titleKey AND slotStartMinute IS NULL LIMIT 1")
    suspend fun forChannelTitle(channelId: Long, titleKey: String): SeriesRule?

    @Query(
        "SELECT * FROM series_rules WHERE channelId = :channelId AND slotStartMinute = :startMinute " +
            "AND slotDays = :days LIMIT 1",
    )
    suspend fun forChannelSlot(channelId: Long, startMinute: Int, days: Int): SeriesRule?

    @Insert
    suspend fun insert(rule: SeriesRule): Long

    @Query("DELETE FROM series_rules WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface ReminderDao {
    /** All reminders, soonest first — the reminders list and boot re-arm both read this. */
    @Query("SELECT * FROM reminders ORDER BY startUtcMillis")
    fun observeAll(): Flow<List<Reminder>>

    /** Still-future, not-yet-fired reminders — the set to re-arm after a reboot. */
    @Query("SELECT * FROM reminders WHERE fired = 0 AND startUtcMillis > :nowMillis ORDER BY startUtcMillis")
    suspend fun upcoming(nowMillis: Long): List<Reminder>

    @Query("SELECT * FROM reminders WHERE id = :id")
    suspend fun byId(id: Long): Reminder?

    /** De-dup: is there already a reminder for this (channel, slot)? */
    @Query("SELECT * FROM reminders WHERE channelId = :channelId AND startUtcMillis = :startMillis LIMIT 1")
    suspend fun forProgramme(channelId: Long, startMillis: Long): Reminder?

    /** The guide grid asks: which upcoming slots already have a bell? Keyed by start time. */
    @Query("SELECT startUtcMillis FROM reminders WHERE channelId = :channelId AND fired = 0")
    fun observeStartsForChannel(channelId: Long): Flow<List<Long>>

    @Insert
    suspend fun insert(reminder: Reminder): Long

    @Query("UPDATE reminders SET fired = 1 WHERE id = :id")
    suspend fun markFired(id: Long)

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM reminders WHERE channelId = :channelId AND startUtcMillis = :startMillis")
    suspend fun deleteForProgramme(channelId: Long, startMillis: Long)

    /** Housekeeping: drop reminders whose programme has already ended. */
    @Query("DELETE FROM reminders WHERE endUtcMillis < :beforeMillis")
    suspend fun deleteEndedBefore(beforeMillis: Long)
}

// A repaired catalogue can have multiple preserved files for a single episode.
// Prefer playable copies, then active transfers, newest first within a tier.
private const val DOWNLOAD_ORDER = " ORDER BY CASE status WHEN 'COMPLETED' THEN 0 " +
    "WHEN 'FAILED' THEN 2 ELSE 1 END, createdAtMillis DESC, id DESC"

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads" + DOWNLOAD_ORDER)
    fun observePreferredFirst(): Flow<List<Download>>

    /** All downloads, newest first — the Downloads library reads this. */
    @Query("SELECT * FROM downloads ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<Download>>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun byId(id: Long): Download?

    /** De-dup / state lookup for a movie or episode. */
    @Query("SELECT * FROM downloads WHERE mediaKey = :mediaKey" + DOWNLOAD_ORDER + " LIMIT 1")
    suspend fun byMediaKey(mediaKey: String): Download?

    /** The detail screen watches this so its Download button reflects live state. */
    @Query("SELECT * FROM downloads WHERE mediaKey = :mediaKey" + DOWNLOAD_ORDER + " LIMIT 1")
    fun observeByMediaKey(mediaKey: String): Flow<Download?>

    @Insert
    suspend fun insert(download: Download): Long

    @Query("UPDATE downloads SET status = :status WHERE id = :id")
    suspend fun setStatus(id: Long, status: DownloadStatus)

    @Query("UPDATE downloads SET downloadedBytes = :downloaded, totalBytes = :total WHERE id = :id")
    suspend fun setProgress(id: Long, downloaded: Long, total: Long)

    @Query("UPDATE downloads SET filePath = :path WHERE id = :id")
    suspend fun setFilePath(id: Long, path: String)

    /** See [MovieDao.moveAddresses]. */
    @Query(
        """
        UPDATE downloads SET streamUrl = :to || substr(streamUrl, length(:from) + 1)
        WHERE sourceId = :sourceId AND substr(streamUrl, 1, length(:from)) = :from
        """
    )
    suspend fun moveAddresses(sourceId: Long, from: String, to: String)

    @Query("UPDATE downloads SET posterPath = :path WHERE id = :id")
    suspend fun setPosterPath(id: Long, path: String)

    @Query("UPDATE downloads SET status = :status, error = :error WHERE id = :id")
    suspend fun setFailed(id: Long, status: DownloadStatus, error: String?)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: Long)
}
