/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import app.opentv.core.ReusedRegex

/**
 * The domain models double as Room entities.
 *
 * A separate entity layer with mappers is the textbook answer, but for an app this size it
 * roughly doubles the code for no behavioural gain, and every extra layer is one more thing
 * a first-time contributor has to understand before they can fix a bug. If OpenTV ever grows
 * a second storage backend, split them then.
 */

/** How a source delivers its catalogue. */
enum class SourceKind {
    /** Xtream Codes / "player API" panel: username + password + host. */
    XTREAM,

    /** A plain M3U/M3U8 playlist URL, optionally with a separate XMLTV EPG URL. */
    M3U,

    /**
     * Stalker / Ministra portal (MAG-box middleware): identified by a MAC address rather than a
     * login, with a token handshake and per-play `create_link` stream resolution. Its channels
     * carry a [Channel.cmd] resolved to a real URL on demand at play time.
     */
    STALKER,

    /** An HDHomeRun tuner on the home network: free-to-air channels, found by its address. */
    HDHOMERUN,

    /** A Jellyfin server: the user's own films, shows and (if set up there) live TV. */
    JELLYFIN,

    /** An Emby server. Jellyfin's older relative: same shapes, a few different names. */
    EMBY,

    /** A Plex Media Server, reached with the user's own Plex account. */
    PLEX;

    /** The user's own library on their own machine, rather than a provider's catalogue. */
    val isMediaServer: Boolean get() = this == JELLYFIN || this == EMBY || this == PLEX

    /** Something the user has at home, a server or a tuner, rather than an account with a provider. */
    val isOwn: Boolean get() = isMediaServer || this == HDHOMERUN

    /** Whether this kind can hold films and shows at all (as opposed to live channels only). */
    val hasVod: Boolean get() = this == XTREAM || this == STALKER || isMediaServer

    /** Whether this kind can have channels. Live TV on a Plex server isn't supported. */
    val hasLive: Boolean get() = this != PLEX
}

/** Live-stream container the panel is asked for. Xtream panels serve one or both. */
enum class LiveStreamFormat(val extension: String) {
    /** HLS — `.../<id>.m3u8`. ExoPlayer's HLS path. The historical default. */
    HLS("m3u8"),

    /** Raw MPEG-TS — `.../<id>.ts`. Some panels only serve this; more universally compatible. */
    MPEG_TS("ts"),
}

/**
 * A configured provider. Everything lives on-device; there is no OpenTV account
 * and no OpenTV server. See docs/ARCHITECTURE.md for why.
 */
@Entity(tableName = "sources")
data class Source(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val kind: SourceKind,
    /** Base URL including scheme and port, e.g. `http://example.com:8080`. No trailing slash. */
    val url: String,
    val username: String? = null,
    val password: String? = null,
    /**
     * Stalker/Ministra MAC address, e.g. `00:1A:79:xx:xx:xx` — the portal's identity and credential
     * (it takes the place of username/password). Null for Xtream/M3U.
     */
    val macAddress: String? = null,
    /** Optional explicit XMLTV URL. For Xtream this is derived if left null. */
    val epgUrl: String? = null,
    /**
     * The provider's own timezone, e.g. `Europe/Paris` — what the provider's clock says.
     *
     * The Xtream timeshift endpoint names the archive file after the panel's local time
     * (`/tv_archive/{stream_id}/YYYY-MM-DD:HH-mm.ts`), so a catch-up URL has to carry the
     * panel's clock, not the device's. A phone in São Paulo asking a Paris panel for
     * "19:00" gets a recording from three hours earlier.
     *
     * Read from the panel's `server_info` at login and kept. Null means "not known", and
     * the device's own zone is used — which is right whenever the two happen to agree.
     * A plain M3U playlist has no panel to ask, so this is set by hand there.
     */
    val timezone: String? = null,
    /**
     * Some panels reject requests whose User-Agent they do not recognise, which is the
     * usual cause of a blanket 403 on every stream. Overridable per source.
     */
    val userAgent: String = DEFAULT_USER_AGENT,
    /**
     * Live-stream container to request from an Xtream panel. Defaults to HLS, which is what the
     * app has always used; a panel that only serves raw MPEG-TS needs this set to [LiveStreamFormat.MPEG_TS].
     * Ignored for M3U sources, whose channel URLs come straight from the playlist.
     */
    val liveFormat: LiveStreamFormat = LiveStreamFormat.HLS,
    /** Switched off, a provider keeps its details and favourites but drops out of every list. */
    val enabled: Boolean = true,
    val lastCatalogSyncMillis: Long = 0,
    /**
     * Which of this provider's catalogues to load and show. A big provider's thousands of channels
     * can swamp search when it's only wanted for films, so each type can be left out per provider.
     */
    @ColumnInfo(defaultValue = "1") val syncLive: Boolean = true,
    @ColumnInfo(defaultValue = "1") val syncMovies: Boolean = true,
    @ColumnInfo(defaultValue = "1") val syncSeries: Boolean = true,
    /**
     * Media servers only: the token the server gave this device when the user signed in. The
     * password itself is never stored. It goes out as a header to this server and nowhere else
     * (see [app.opentv.data.remote.server.ServerAuth]), so stream addresses never carry it.
     */
    val authToken: String? = null,
    /** Plex only: the account's token, used to find the server again when its address changes. */
    val accountToken: String? = null,
    /** Media servers only: the signed-in user's id on that server. */
    val serverUserId: String? = null,
    /** The server's or tuner's own id, which stays the same when its address changes. */
    val serverId: String? = null,
    /**
     * Xtream only: the provider's other servers for the same login, one on each line, for when the one at [url] doesn't
     * answer. Everything stored has [url] in its address all the same: see [app.opentv.data.remote.ProviderServers].
     */
    val otherUrls: String? = null,
) {
    /** Whether the provider is on and may have something of this [type] to show. */
    fun offers(type: StreamKind): Boolean = enabled && when (type) {
        StreamKind.LIVE -> syncLive && kind.hasLive
        StreamKind.MOVIE -> syncMovies && kind.hasVod
        StreamKind.SERIES -> syncSeries && kind.hasVod
    }

    companion object {
        const val DEFAULT_USER_AGENT: String = "OpenTV/0.1 (Android)"
    }
}

/** Every server of the provider, in the order they were typed in. Most have one. */
val Source.servers: List<String> get() = if (otherUrls == null) listOf(url) else listOf(url) + otherUrls.lines()

/** The provider with these [addresses], the one that everything is stored under first. */
fun Source.withServers(addresses: List<String>): Source =
    copy(url = addresses.first(), otherUrls = addresses.drop(1).ifEmpty { null }?.joinToString("\n"))

enum class StreamKind { LIVE, MOVIE, SERIES }

@Entity(
    tableName = "categories",
    primaryKeys = ["sourceId", "id", "kind"],
)
data class Category(
    val id: String,
    val sourceId: Long,
    val name: String,
    val kind: StreamKind,
    val sortIndex: Int = 0,
)

@Entity(
    tableName = "channels",
    indices = [
        Index(value = ["sourceId", "streamId"], unique = true),
        Index(value = ["sourceId", "categoryId"]),
        Index(value = ["groupKey"]),
        Index(value = ["favourite"]),
    ],
)
data class Channel(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: Long,
    /** Provider's own stream id (Xtream) or the tvg-id/url hash (M3U). Stable per source. */
    val streamId: String,
    /** The provider's name, verbatim: `UK| BBC ONE FHD`. Kept for search and debugging. */
    val name: String,
    /** Cleaned display name: `BBC One`. What the UI shows. */
    val displayName: String = name,
    /**
     * Normalised join key: `bbcone`. Channels sharing a groupKey are quality variants of
     * one logical channel — shown as a single row, switchable during playback — and this is
     * also the key the EPG matcher joins on. See ChannelNameNormalizer.
     */
    val groupKey: String = "",
    /** Higher plays by default. 0 = the name said nothing about quality. */
    val qualityRank: Int = 0,
    /** `FHD`, `HD`, `RAW 60fps`… empty when unknown. */
    val qualityLabel: String = "",
    val categoryId: String?,
    val logoUrl: String?,
    /** Guide id supplied by the provider, when it bothers. Often blank. */
    val epgChannelId: String?,
    /** Guide id found by the name matcher. Recomputed after every guide sync. */
    val matchedEpgId: String? = null,
    /** Guide id chosen by the user by hand. Beats both of the above, survives resyncs. */
    val epgOverrideId: String? = null,
    /** Whether the provider offers catch-up/archive on this channel, and how many days back. */
    @ColumnInfo(defaultValue = "0") val tvArchive: Boolean = false,
    @ColumnInfo(defaultValue = "0") val tvArchiveDays: Int = 0,
    /**
     * Catch-up template with its `{...}` tokens still in it, for providers that describe the
     * archive on the playlist itself (`catchup-source`) instead of through an Xtream login. Null
     * for both of the other cases: an Xtream channel, whose URL is built from the credentials at
     * play time, and a channel with no catch-up at all.
     */
    val catchupSource: String? = null,
    /** The playlist's `catchup` tag (`default`, `append`, `shift`, `xc`...). Kept for the log. */
    val catchupMode: String? = null,
    /**
     * The provider's own time correction, in seconds — `catchup-correction` on the playlist, which
     * is written in hours there. Only ever applied to the catch-up URL, never to the guide.
     */
    @ColumnInfo(defaultValue = "0") val catchupCorrectionSecs: Int = 0,
    val number: Int?,
    /** Fully-resolved playback URL. For Stalker channels this is a placeholder; [cmd] is resolved
     *  to the real URL on demand at play time (see [SourceKind.STALKER]). */
    val streamUrl: String,
    /**
     * Stalker/Ministra play command (`ffmpeg http://…`, `auto …`, or a bare URL) that `create_link`
     * turns into a short-lived playable URL at tune time. Null for Xtream/M3U.
     */
    val cmd: String? = null,
    val favourite: Boolean = false,
    val hidden: Boolean = false,
    val sortIndex: Int = 0,
    /**
     * The user's manual rename, `null` until they set one. Beats [displayName] in the UI (see
     * [shownName]) and is carried across catalogue re-syncs, so a rename is not lost on refresh.
     */
    val customName: String? = null,
    /**
     * Stamp of the last catalogue sync that saw this channel.
     *
     * Used to prune channels the provider has dropped. The obvious alternative —
     * `DELETE ... WHERE streamId NOT IN (:allCurrentIds)` — breaks on real providers, because
     * SQLite caps bound variables (999 on older Android, 32766 on newer) and a large playlist
     * has 40,000 channels. A stamp comparison has no such limit.
     */
    val lastSeenMillis: Long = 0,
    /** A radio station: sound only. Set from the provider's own marking, or its category's name. */
    @ColumnInfo(defaultValue = "0") val radio: Boolean = false,
    /** The part behind the point where [number] is only the 5 of a 5.1. See [ChannelNumber]. */
    val numberMinor: Int? = null,
) {
    /** The whole number as it is shown. */
    val channelNumber: ChannelNumber? get() = number?.let { ChannelNumber(it, numberMinor) }

    /**
     * The guide ids worth trying for this channel, most trustworthy first. The UI walks
     * them in order and uses the first that actually has programmes — a provider-supplied
     * id pointing at a guide the provider never ships must not shadow a working match.
     */
    val epgCandidates: List<String>
        get() = listOfNotNull(epgOverrideId, epgChannelId, matchedEpgId)
}

/** A channel's number: 101, or 5.1, as the channels of an aerial are numbered in America. */
data class ChannelNumber(val major: Int, val minor: Int? = null) {
    override fun toString() = if (minor == null) "$major" else "$major.$minor"

    companion object {
        private val WRITTEN = ReusedRegex("""(\d{1,9})(?:[.-](\d{1,9}))?""")

        /** From a playlist or a box: "101", "5.1" or "5-1". Null for anything else. */
        fun parse(text: String?): ChannelNumber? {
            val (_, major, minor) = WRITTEN.matchEntire(text?.trim() ?: return null)?.groupValues ?: return null
            // Some lists write every number with a point: 101.0 is just 101.
            return ChannelNumber(major.toInt(), minor.toIntOrNull()?.takeIf { it > 0 })
        }
    }
}

/** What the UI should show for a channel: the user's rename if set, else the cleaned display name (or verbatim name if rawName = true). */
fun Channel.shownName(rawName: Boolean = false): String =
    customName?.takeIf { it.isNotBlank() } ?: if (rawName) name else displayName

val Channel.shownName: String get() = shownName(false)

/**
 * Whether the provider still holds this programme in its archive.
 *
 * [tvArchiveDays] is how far back the archive reaches. Zero means the provider never said
 * — which is not the same as "there is no archive" — so only a stated depth can rule a
 * programme out, and a negative depth (the playlist's "the whole archive") rules nothing
 * out.
 *
 * The alternative is offering a catch-up link the provider will answer with a 404, which
 * reads as a broken app rather than as an archive that does not go back that far.
 */
fun Channel.catchupCovers(startUtcMillis: Long, nowUtcMillis: Long): Boolean {
    if (!tvArchive) return false
    if (tvArchiveDays <= 0) return true
    val age = nowUtcMillis - startUtcMillis
    return age <= tvArchiveDays * MILLIS_PER_DAY
}

private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L

/**
 * One guide feed: where XMLTV comes from.
 *
 * Three kinds share the table. Provider feeds are created automatically from each source's
 * panel. Built-in feeds are the curated free sources shipped with the app, off by default.
 * Custom feeds are URLs the user adds. All enabled feeds are downloaded and merged into a
 * single guide, and the matcher runs across the lot.
 */
@Entity(tableName = "epg_feeds")
data class EpgFeed(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** Null for provider feeds — their URL is derived from the source's credentials. */
    val url: String? = null,
    /** Set when this feed belongs to a provider source. */
    val providerSourceId: Long? = null,
    /** Shipped with the app (as opposed to user-added). Used only for display. */
    val builtIn: Boolean = false,
    val enabled: Boolean = true,
    val lastSyncMillis: Long = 0,
    /** Why the last update failed. Empty when it didn't. */
    val lastResult: String = "",
    /** Whether the last update failed. [lastSyncMillis] and the counts are still those of the last one that worked. */
    @ColumnInfo(defaultValue = "0") val lastFailed: Boolean = false,
    /** What the last update that worked brought in. */
    @ColumnInfo(defaultValue = "0") val programmeCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val channelCount: Int = 0,
)

/**
 * One `<channel>` element from a guide: the raw material for name matching.
 * (epgId, displayName) pairs, kept per feed so a removed feed takes its aliases with it.
 */
@Entity(
    tableName = "epg_channels",
    primaryKeys = ["feedId", "epgId"],
    indices = [Index(value = ["normalizedKey"])],
)
data class EpgChannelAlias(
    val feedId: Long,
    val epgId: String,
    /** All that the guide calls it, one per line. See [names]. */
    val displayName: String,
    /** ChannelNameNormalizer.groupKeyOf(the first name), precomputed for the matcher. */
    val normalizedKey: String,
) {
    /** The most common one first. */
    val names: List<String> get() = displayName.split('\n')

    val name: String get() = displayName.substringBefore('\n')
}

/**
 * One programme in the guide.
 *
 * Times are epoch millis in UTC. Rendering converts to the device zone at draw time;
 * we never store local time, which is the classic cause of a guide that is silently
 * an hour or two out.
 */
@Entity(
    tableName = "programmes",
    indices = [
        Index(value = ["feedId", "epgChannelId", "startUtcMillis"], unique = true),
        Index(value = ["endUtcMillis"]),
        Index(value = ["epgChannelId"]),
        Index(value = ["feedId", "syncStamp"]),
    ],
)
data class Programme(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** The [EpgFeed] this came from. */
    val feedId: Long,
    val epgChannelId: String,
    val startUtcMillis: Long,
    val endUtcMillis: Long,
    val title: String,
    val description: String? = null,
    val category: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val iconUrl: String? = null,
    /**
     * Which refresh of its feed last wrote this row: a number that goes up by one per refresh.
     * After a refresh lands, rows from an older refresh that sit inside the new guide's span
     * are leftovers — a programme the provider moved or dropped — and are removed (see
     * [app.opentv.data.db.ProgrammeDao.deleteSuperseded]).
     */
    val syncStamp: Long = 0,
) {
    val durationMillis: Long get() = endUtcMillis - startUtcMillis

    fun isLiveAt(nowUtcMillis: Long): Boolean =
        nowUtcMillis in startUtcMillis until endUtcMillis

    fun progressAt(nowUtcMillis: Long): Float {
        if (durationMillis <= 0L) return 0f
        return ((nowUtcMillis - startUtcMillis).toFloat() / durationMillis).coerceIn(0f, 1f)
    }
}

@Entity(
    tableName = "movies",
    indices = [
        Index(value = ["sourceId", "streamId"], unique = true),
        Index(value = ["sourceId", "categoryId"]),
    ],
)
data class Movie(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: Long,
    val streamId: String,
    val name: String,
    val categoryId: String?,
    val posterUrl: String?,
    val rating: Double?,
    val year: Int?,
    val plot: String?,
    val durationSeconds: Int?,
    val containerExtension: String?,
    val streamUrl: String,
    val favourite: Boolean = false,
    val addedMillis: Long = 0,
    /**
     * Richer metadata for the Netflix-style detail/home surfaces, pulled from the provider's own
     * Xtream `get_vod_info`. All nullable and best-effort: a panel that omits them just yields a
     * plainer card. Populated opportunistically at sync time and back-filled on first detail open.
     */
    /** Wide 16:9 art for hero/detail headers (Xtream `backdrop_path`, first URL of the array). */
    val backdropUrl: String? = null,
    /** Billed cast, provider-formatted (usually comma-separated). */
    val cast: String? = null,
    /** Genre(s) as the provider labels them; often comma- or pipe-separated (see repo grouping). */
    val genre: String? = null,
    /** TMDB id, stored only — resolved/used by a later agent. Coerced to String (panels vary). */
    val tmdbId: String? = null,
    /** Director(s), provider-formatted. Movies only. */
    val director: String? = null,
    /** IMDb id (`tt0111161`), when the source gives one. Media servers do; panels rarely. */
    val imdbId: String? = null,
)

@Entity(
    tableName = "series",
    indices = [
        Index(value = ["sourceId", "seriesId"], unique = true),
        Index(value = ["sourceId", "categoryId"]),
    ],
)
data class Series(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: Long,
    val seriesId: String,
    val name: String,
    val categoryId: String?,
    val posterUrl: String?,
    val rating: Double?,
    val year: Int?,
    val plot: String?,
    val favourite: Boolean = false,
    val addedMillis: Long = 0,
    /**
     * Richer metadata for the Netflix-style detail/home surfaces, from the provider's own Xtream
     * `get_series_info`. Nullable and best-effort. Series carry no `director` (episodes vary), so
     * that field is on [Movie] only. Populated at sync time and back-filled on first detail open.
     */
    /** Wide 16:9 art for hero/detail headers (Xtream `backdrop_path`, first URL of the array). */
    val backdropUrl: String? = null,
    /** Billed cast, provider-formatted (usually comma-separated). */
    val cast: String? = null,
    /** Genre(s) as the provider labels them; often comma- or pipe-separated (see repo grouping). */
    val genre: String? = null,
    /** TMDB id, stored only — resolved/used by a later agent. Coerced to String (panels vary). */
    val tmdbId: String? = null,
    /** IMDb id of the show, when the source gives one. See [Movie.imdbId]. */
    val imdbId: String? = null,
)

@Entity(
    tableName = "episodes",
    indices = [
        Index(value = ["sourceId", "episodeId"], unique = true),
        Index(value = ["sourceId", "seriesId"]),
    ],
)
data class Episode(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: Long,
    val seriesId: String,
    val episodeId: String,
    val season: Int,
    val episodeNumber: Int,
    val title: String,
    val plot: String?,
    val durationSeconds: Int?,
    val stillUrl: String?,
    val streamUrl: String,
) {
    /** "S1E3 · Fog Warning", which is what the player and the downloads call it. */
    val numberedTitle: String
        get() = listOfNotNull("S${season}E$episodeNumber", title.ifBlank { null }).joinToString(" · ")
}

/**
 * Resume position for a movie or episode, per profile. Live TV is never resumed.
 *
 * Keyed by (profileId, mediaKey) so two people's progress through the same film stay separate —
 * the whole point of profiles.
 */
@Entity(tableName = "playback_positions", primaryKeys = ["profileId", "mediaKey"])
data class PlaybackPosition(
    val profileId: Long,
    val mediaKey: String,
    val positionMillis: Long,
    val durationMillis: Long,
    val updatedAtMillis: Long,
) {
    /** Treat the last 5% as "finished" so we do not resume two seconds before the credits. */
    val isFinished: Boolean
        get() = durationMillis > 0 && positionMillis.toDouble() / durationMillis > 0.95

    /** How far through, 0 to 1. */
    val fraction: Float
        get() = if (durationMillis > 0) (positionMillis.toDouble() / durationMillis).toFloat().coerceIn(0f, 1f) else 0f

    /** Only marked as [watched], here or elsewhere: nobody has played it in this app. */
    val isTick: Boolean get() = durationMillis == 1L

    companion object {
        /**
         * A record that says "watched" for something marked by hand, whose real length may not be
         * known. A length of one with a position of one reads as finished everywhere.
         */
        fun watched(profileId: Long, mediaKey: String, now: Long) =
            PlaybackPosition(profileId, mediaKey, positionMillis = 1, durationMillis = 1, updatedAtMillis = now)
    }
}

/** A stretch of an episode or film a viewer may want to jump over. */
enum class SkipKind { INTRO, RECAP, CREDITS }

/**
 * Where an intro, recap or end credits sit, kept so the player can offer to skip them.
 *
 * [scope] says what the times are for: `ep:<episode id>` or `movie:<film id>` for one title, or a
 * whole season (see [app.opentv.player.skip.SkipScopes]) when the viewer marked them by hand — a
 * season's episodes nearly always share theirs. [origin] is where they came from; `none` records
 * that an online lookup found nothing, so it is not asked again every time. End credits marked by
 * hand have a [startMillis] below zero: that far back from the end.
 */
@Entity(tableName = "skip_markers", primaryKeys = ["scope", "kind"])
data class SkipMarker(
    val scope: String,
    val kind: SkipKind,
    val startMillis: Long,
    val endMillis: Long,
    val origin: String,
    val updatedAtMillis: Long,
)

/** A local viewing profile — just a name. No account, no password; it lives on this device. */
@Entity(tableName = "profiles")
data class Profile(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAtMillis: Long = 0,
)

/** Where a recording is in its lifecycle. */
enum class RecordingStatus {
    /** Booked from the guide, waiting for its start time. */
    SCHEDULED,

    /** Capturing right now. */
    RECORDING,

    /** Finished and playable. */
    COMPLETED,

    /** Stopped early or hit an error; the file may be partial or missing. */
    FAILED,
}

/**
 * One recording — scheduled, in progress, or finished.
 *
 * The channel name, logo and stream URL are snapshotted at record time so the library still
 * reads correctly even if the provider later drops or renames the channel. The captured file is
 * a raw MPEG-TS (`.ts`) written straight from the live stream; it plays back through the same
 * player as VOD, with full seeking once complete.
 */
@Entity(
    tableName = "recordings",
    indices = [Index(value = ["status"]), Index(value = ["channelId"])],
)
data class Recording(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** The channel row this came from (may since have been re-synced away). */
    val channelId: Long,
    val sourceId: Long,
    /** Channel name at record time — the library shows this, not a live lookup. */
    val channelName: String,
    val logoUrl: String? = null,
    /** Programme title when tied to a guide entry; otherwise the channel name. */
    val title: String,
    val description: String? = null,
    /**
     * Where the captured `.ts` lives: an absolute filesystem path (internal), an `smb://` locator
     * (NAS), or a `content://` document URI (USB via SAF). [RecordingStorage] reads it back.
     */
    val filePath: String,
    /** The stream URL being captured. */
    val streamUrl: String,
    /** User-Agent to capture with (some panels only serve a UA they recognise). */
    val userAgent: String = Source.DEFAULT_USER_AGENT,
    /** Planned window, for scheduled recordings (0 when started on the spot). */
    val scheduledStartMillis: Long = 0,
    val scheduledEndMillis: Long = 0,
    val startedAtMillis: Long = 0,
    val endedAtMillis: Long = 0,
    val status: RecordingStatus,
    val sizeBytes: Long = 0,
    /** Set when this recording was booked by a series-link rule (for de-dup). */
    val seriesRuleId: Long? = null,
    /** The viewing profile this recording is for (null = unassigned / everyone). */
    val profileId: Long? = null,
    /** Human-readable reason when [status] is FAILED. */
    val error: String? = null,
) {
    /** Best available length: actual if finished, else the planned window. */
    val durationMillis: Long
        get() = when {
            endedAtMillis > startedAtMillis -> endedAtMillis - startedAtMillis
            scheduledEndMillis > scheduledStartMillis -> scheduledEndMillis - scheduledStartMillis
            else -> 0
        }
}

/**
 * A recurring recording on a channel: either a series link (every airing of a programme title) or
 * a time slot (the same time every day, or every week).
 *
 * Xtream/XMLTV rarely give a stable series id, so a series link matches by normalised title on a
 * specific channel. A slot needs no guide at all — it is the "record the news at six every day"
 * that a VCR did — which also makes it the answer for a channel whose guide is missing or wrong.
 * A periodic scan turns either into scheduled recordings (see [app.opentv.recording.RecurringRules]).
 */
@Entity(tableName = "series_rules", indices = [Index(value = ["channelId"])])
data class SeriesRule(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val channelId: Long,
    val channelName: String,
    /** Normalised programme title to match upcoming airings against. */
    val titleKey: String,
    /** The title as shown to the user. */
    val title: String,
    val createdAtMillis: Long = 0,
    val enabled: Boolean = true,
    /**
     * For a time-slot rule, the local start time as minutes after midnight; null for a series link.
     * Local time on purpose: "every day at 18:00" stays at 18:00 across a clock change.
     */
    val slotStartMinute: Int? = null,
    /** How long a slot recording runs, in minutes. */
    @ColumnInfo(defaultValue = "0") val slotDurationMinutes: Int = 0,
    /** Which days a slot records on: bit 0 Monday … bit 6 Sunday. */
    @ColumnInfo(defaultValue = "0") val slotDays: Int = 0,
) {
    val isSlot: Boolean get() = slotStartMinute != null
}

/**
 * A one-off reminder for a future programme.
 *
 * At the programme's start time an exact alarm fires a notification; tapping it jumps to the
 * channel. With [autoTune] the fired notification is full-screen so a living-room box switches
 * over on its own. A reminder is identified for de-dup by (channelId, startUtcMillis) — the same
 * (channel, slot) can only be reminded once. Everything is snapshotted so the reminder still
 * reads correctly even if the guide later shifts.
 */
@Entity(
    tableName = "reminders",
    indices = [Index(value = ["startUtcMillis"]), Index(value = ["channelId"])],
)
data class Reminder(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val channelId: Long,
    val channelName: String,
    val logoUrl: String? = null,
    /** The programme title being reminded about. */
    val title: String,
    val startUtcMillis: Long,
    val endUtcMillis: Long,
    /** Switch to the channel automatically at start (full-screen notification), not just notify. */
    val autoTune: Boolean = false,
    val createdAtMillis: Long = 0,
    /** Set once the alarm has fired, so a boot re-arm skips it and the list can grey it out. */
    val fired: Boolean = false,
)

enum class DownloadStatus { QUEUED, DOWNLOADING, COMPLETED, FAILED }

/**
 * An offline download of a VOD movie or episode.
 *
 * The file is fetched over HTTP from [streamUrl] and written to the user's chosen recording storage
 * (internal / USB / NAS) via [app.opentv.recording.RecordingStorage] — so [filePath] is an absolute
 * path, an `smb://` locator, or a `content://` document URI, exactly like a recording, and it plays
 * back through the same VOD player once [status] is COMPLETED. [mediaKey] ("movie:{id}" / "ep:{id}")
 * ties it to the catalogue row for its poster and to its resume position.
 */
@Entity(tableName = "downloads", indices = [Index(value = ["status"])])
data class Download(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: Long,
    /** "movie:{Movie.id}" or "ep:{Episode.id}" — links to the catalogue row and resume position. */
    val mediaKey: String,
    /** Title snapshot for the Downloads list (survives a catalogue re-sync). */
    val title: String,
    /** Optional poster/still for the Downloads card. */
    val posterUrl: String? = null,
    /** The HTTP URL the file is fetched from. */
    val streamUrl: String,
    /** User-Agent to fetch with (some panels only serve a UA they recognise). */
    val userAgent: String = Source.DEFAULT_USER_AGENT,
    /** Where the file lives: absolute path (internal), `smb://` (NAS) or `content://` (USB/SAF). */
    val filePath: String,
    val status: DownloadStatus,
    val totalBytes: Long = 0,
    val downloadedBytes: Long = 0,
    val createdAtMillis: Long = 0,
    /** Human-readable reason when [status] is FAILED. */
    val error: String? = null,
    // ---- Offline-library metadata (v13) ----
    /** A locally-saved copy of the poster, so artwork shows even fully offline. */
    val posterPath: String? = null,
    val year: Int? = null,
    /** Provider genre ("Comedy", "Comedy, Drama") — drives the Library's category grouping. */
    val genre: String? = null,
    val plot: String? = null,
    /** For episodes: the show name (Library groups TV Shows by this) and its season/episode. */
    val seriesTitle: String? = null,
    val season: Int? = null,
    val episodeNumber: Int? = null,
)
