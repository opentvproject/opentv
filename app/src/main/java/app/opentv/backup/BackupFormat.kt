/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.backup

import app.opentv.core.AppSettings
import app.opentv.data.model.LiveStreamFormat
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.servers
import app.opentv.data.repo.SourceRepository
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * The backup file: everything a viewer has set up, in one JSON file they keep, so a new box (or a
 * reinstalled one) can be put back the way it was.
 *
 * ## What is in it, and what is not
 *
 * - **Providers**, and only with the viewer's say-so their **logins**: username, password, Stalker
 *   MAC, and the parts of a playlist address that usually carry them. Without them each provider
 *   comes back switched off, named and waiting for its login to be typed again.
 * - **Channel choices** (favourites, hidden, renamed, a hand-picked guide, the favourites order),
 *   keyed by provider and the provider's own stream id. Local database ids differ on every install,
 *   so nothing here is keyed by one.
 * - **Guides** the viewer added or switched on, **settings** (timeshift length and frame-rate
 *   matching among them), and **reminders** still to come.
 * - **Recurring recordings** (series links and daily or weekly time slots) and **saved
 *   multiviews**, keyed by provider and stream id like the channel choices.
 * - Film and episode favourites and watch history, in the device-sync bundle's own format.
 * - A **copy of each playlist's channels**, for a playlist the file can carry (any, with logins; a
 *   public one, without), used only when that playlist can't be downloaded on the restoring device.
 *
 * Never in it: anything describing this box rather than the viewer (a storage grant, a sync
 * identity, the last channel's local id), the guide itself (re-downloaded), and recordings (files).
 *
 * The format is versioned; a reader ignores fields it does not know, so a newer file still opens
 * on an older app as far as it can.
 */
@Serializable
data class BackupFile(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val createdAtMillis: Long = 0,
    val appVersion: String = "",
    val includesCredentials: Boolean = false,
    val sources: List<BackupSource> = emptyList(),
    val feeds: List<BackupFeed> = emptyList(),
    val preferences: Map<String, BackupPref> = emptyMap(),
    val channels: List<BackupChannel> = emptyList(),
    /** Favourites in the viewer's own order. */
    val favouriteOrder: List<BackupChannelRef> = emptyList(),
    val reminders: List<BackupReminder> = emptyList(),
    /** Series links and time-slot recordings. */
    val recordingRules: List<BackupRecordingRule> = emptyList(),
    /** Multiviews saved under a name, tiles in order. */
    val multiviews: List<BackupMultiview> = emptyList(),
    /** Film/episode favourites and watch history, as a [app.opentv.sync.SyncBundle] JSON string. */
    val vodBundle: String? = null,
) {
    companion object {
        const val FORMAT = "opentv-backup"
        const val VERSION = 1
    }
}

@Serializable
data class BackupSource(
    /** The provider's id on the device that wrote the file: only used to tie the rest to it. */
    val ref: Long,
    val name: String,
    val kind: SourceKind,
    val url: String,
    val username: String? = null,
    val password: String? = null,
    val macAddress: String? = null,
    val epgUrl: String? = null,
    val timezone: String? = null,
    val userAgent: String = Source.DEFAULT_USER_AGENT,
    val liveFormat: LiveStreamFormat = LiveStreamFormat.HLS,
    val enabled: Boolean = true,
    val syncLive: Boolean = true,
    val syncMovies: Boolean = true,
    val syncSeries: Boolean = true,
    /** True when the login was left out: the provider comes back switched off until it is typed. */
    val credentialsOmitted: Boolean = false,
    /**
     * A copy of a playlist provider's channels, used when its playlist can't be downloaded on the
     * restoring device (the site is offline, say), so the channels still play there (#129). Only
     * for M3U playlists, and only when the backup may carry what's in them (see
     * [BackupCodec.mayCopyChannels]); empty otherwise.
     */
    val streams: List<BackupStream> = emptyList(),
    /** Media servers (Plex, Jellyfin, Emby): this device's sign-in. Only in a backup with logins. */
    val authToken: String? = null,
    val accountToken: String? = null,
    val serverUserId: String? = null,
    /** The server's or tuner's own id: not a login, so it is always kept. */
    val serverId: String? = null,
    /** The provider's other servers for the same login, one on each line. */
    val otherUrls: String? = null,
)

/** One channel of a playlist, as the playlist described it. */
@Serializable
data class BackupStream(
    val streamId: String,
    val name: String,
    val url: String,
    val categoryId: String? = null,
    val logoUrl: String? = null,
    val epgChannelId: String? = null,
    val number: Int? = null,
    val numberMinor: Int? = null,
    val tvArchiveDays: Int = 0,
    val catchupSource: String? = null,
    val catchupMode: String? = null,
    val catchupCorrectionSecs: Int = 0,
    val hidden: Boolean = false,
    val radio: Boolean = false,
)

@Serializable
data class BackupFeed(
    val name: String,
    /** Null for a built-in guide, which is matched by [name] and only carries [enabled]. */
    val url: String? = null,
    val builtIn: Boolean = false,
    val enabled: Boolean = true,
    /** The provider ([BackupSource.ref]) an extra guide URL is filed under. */
    val providerRef: Long? = null,
)

@Serializable
data class BackupChannelRef(val sourceRef: Long, val streamId: String)

@Serializable
data class BackupChannel(
    val sourceRef: Long,
    val streamId: String,
    val favourite: Boolean = false,
    val hidden: Boolean = false,
    val customName: String? = null,
    val epgOverrideId: String? = null,
)

@Serializable
data class BackupReminder(
    val sourceRef: Long,
    val streamId: String,
    val channelName: String,
    val logoUrl: String? = null,
    val title: String,
    val startUtcMillis: Long,
    val endUtcMillis: Long,
    val autoTune: Boolean = false,
)

/** A recurring recording: a series link by title, or a time slot when [slotStartMinute] is set. */
@Serializable
data class BackupRecordingRule(
    val sourceRef: Long,
    val streamId: String,
    val channelName: String,
    val titleKey: String,
    val title: String,
    val createdAtMillis: Long = 0,
    val enabled: Boolean = true,
    val slotStartMinute: Int? = null,
    val slotDurationMinutes: Int = 0,
    val slotDays: Int = 0,
)

/** A saved multiview: its name, its layout's name and its channels in tile order. */
@Serializable
data class BackupMultiview(
    val name: String,
    val layout: String? = null,
    val channels: List<BackupChannelRef> = emptyList(),
    val focused: Int = 0,
    val corner: String? = null,
    val position: app.opentv.multiview.InsetPosition? = null,
    /** The shape two of its channels go back to. */
    val pair: String? = null,
)

/** One stored preference with its type, since SharedPreferences cares and JSON does not. */
@Serializable
data class BackupPref(val type: String, val value: JsonElement)

/** Encoding, and the pure rules for what goes in and how it comes back. */
object BackupCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val FORMAT_ENTRY = Regex("\"format\"\\s*:\\s*\"${BackupFile.FORMAT}\"")

    fun encode(file: BackupFile): String = json.encodeToString(BackupFile.serializer(), file)

    /** Reads a backup, or explains in [BackupException] why it is not one this app can restore. */
    fun decode(text: String): BackupFile {
        // The format name has a default for writing, so check the file really carries it: any JSON
        // object would otherwise read as an empty backup. Looked for in the text, as taking all of
        // it apart twice is too much for a television once a big playlist's channels are in it.
        if (!FORMAT_ENTRY.containsMatchIn(text)) throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        val file = try {
            json.decodeFromString(BackupFile.serializer(), text)
        } catch (e: Exception) {
            throw BackupException(BackupException.Reason.NOT_A_BACKUP, e)
        }
        if (file.version > BackupFile.VERSION) throw BackupException(BackupException.Reason.TOO_NEW)
        return file
    }

    // ---- Preferences ---------------------------------------------------------------------------

    /** Which stored preferences go into a file. */
    fun exportPreferences(raw: Map<String, Any?>, includeSecrets: Boolean): Map<String, BackupPref> =
        raw.entries
            .filter { (key, _) -> isPortable(key) }
            .mapNotNull { (key, value) -> toPref(if (includeSecrets) value else AppSettings.withoutSecrets(key, value))?.let { key to it } }
            .toMap(sortedMapOf())

    /**
     * The preferences to write back, with provider ids renumbered for this install. An entry
     * scoped to a provider that was not restored is dropped rather than left pointing at whatever
     * provider happens to have that number here. What is switched off or locked [here] already stays so.
     */
    fun restorePreferences(
        prefs: Map<String, BackupPref>,
        sourceIds: Map<Long, Long>,
        here: Map<String, Any?> = emptyMap(),
    ): Map<String, Any?> =
        prefs.entries
            .filter { (key, _) -> isPortable(key) }
            .mapNotNull { (key, pref) ->
                val value = fromPref(pref) ?: return@mapNotNull null
                if (key in AppSettings.SOURCE_SCOPED_SET_KEYS && value is Set<*>) {
                    key to (here[key] as? Set<*>).orEmpty() + value.filterIsInstance<String>().mapNotNull { renumber(it, sourceIds) }
                } else {
                    key to value
                }
            }
            .toMap()

    private fun isPortable(key: String): Boolean =
        key !in AppSettings.DEVICE_ONLY_KEYS && AppSettings.DEVICE_ONLY_PREFIXES.none { key.startsWith(it) }

    /** `oldId|category` → `newId|category`, or null when the provider did not come back. */
    internal fun renumber(scoped: String, sourceIds: Map<Long, Long>): String? {
        val bar = scoped.indexOf('|')
        if (bar <= 0) return null
        val old = scoped.substring(0, bar).toLongOrNull() ?: return null
        val new = sourceIds[old] ?: return null
        return "$new${scoped.substring(bar)}"
    }

    internal fun toPref(value: Any?): BackupPref? = when (value) {
        is Boolean -> BackupPref("boolean", JsonPrimitive(value))
        is Int -> BackupPref("int", JsonPrimitive(value))
        is Long -> BackupPref("long", JsonPrimitive(value))
        is Float -> BackupPref("float", JsonPrimitive(value))
        is String -> BackupPref("string", JsonPrimitive(value))
        is Set<*> -> BackupPref("set", JsonArray(value.filterIsInstance<String>().sorted().map(::JsonPrimitive)))
        else -> null
    }

    internal fun fromPref(pref: BackupPref): Any? = runCatching {
        when (pref.type) {
            "boolean" -> pref.value.jsonPrimitive.booleanOrNull
            "int" -> pref.value.jsonPrimitive.intOrNull
            "long" -> pref.value.jsonPrimitive.longOrNull
            "float" -> pref.value.jsonPrimitive.floatOrNull
            "string" -> pref.value.jsonPrimitive.contentOrNull
            "set" -> (pref.value as JsonArray).mapNotNull { it.jsonPrimitive.contentOrNull }.toSet()
            else -> null
        }
    }.getOrNull()

    // ---- Providers -----------------------------------------------------------------------------

    fun exportSource(source: Source, includeCredentials: Boolean): BackupSource {
        val base = BackupSource(
            ref = source.id,
            name = source.name,
            kind = source.kind,
            url = source.url,
            username = source.username,
            password = source.password,
            macAddress = source.macAddress,
            epgUrl = source.epgUrl,
            timezone = source.timezone,
            userAgent = source.userAgent,
            liveFormat = source.liveFormat,
            enabled = source.enabled,
            syncLive = source.syncLive,
            syncMovies = source.syncMovies,
            syncSeries = source.syncSeries,
            authToken = source.authToken,
            accountToken = source.accountToken,
            serverUserId = source.serverUserId,
            serverId = source.serverId,
            otherUrls = source.otherUrls,
        )
        if (includeCredentials) return base
        // A tuner on the home network has no login to leave out.
        if (source.kind == SourceKind.HDHOMERUN) return base
        // A playlist on a public page (a GitHub list, say) has no login anywhere in it: kept
        // whole, it comes back working on the other device. Without this the address was cut to
        // `https://raw.githubusercontent.com` and the restored playlist loaded nothing (#120).
        if (isPublicPlaylist(source)) return base.copy(epgUrl = source.epgUrl?.let(::guideAddressWithoutLogin))
        return base.copy(
            username = null,
            password = null,
            macAddress = null,
            authToken = null,
            accountToken = null,
            serverUserId = null,
            // An Xtream or Stalker address is just the server; a provider's playlist address very
            // often has the login in its path or query (`get.php?username=…&password=…`), so only
            // the server part of it is kept — enough to recognise, not enough to sign in.
            url = if (source.kind == SourceKind.M3U) serverOnly(source.url) else stripUserInfo(source.url),
            otherUrls = source.otherUrls?.lines()?.joinToString("\n", transform = ::stripUserInfo),
            epgUrl = source.epgUrl?.let(::guideAddressWithoutLogin),
            credentialsOmitted = true,
        )
    }

    /** Whether [source] has all that [exportSource] leaves out of a backup without logins. */
    fun hasLogin(source: Source): Boolean = when (source.kind) {
        SourceKind.XTREAM -> !source.username.isNullOrBlank() && !source.password.isNullOrBlank()
        SourceKind.STALKER -> !source.macAddress.isNullOrBlank()
        SourceKind.JELLYFIN, SourceKind.EMBY, SourceKind.PLEX -> !source.authToken.isNullOrBlank()
        SourceKind.HDHOMERUN -> true
        // Anything after the server can be the login. That half of it is missing only shows where both have names.
        SourceKind.M3U -> source.url.trimEnd('/') != serverOnly(source.url).trimEnd('/') &&
            ("username=" in source.url) == ("password=" in source.url) && !EMPTY_LOGIN.containsMatchIn(source.url)
    }

    private val EMPTY_LOGIN = Regex("[?&](username|password)=(&|#|$)")

    /**
     * Whether a backup may carry a copy of [source]'s channels (#129). Only a playlist's: an Xtream or
     * Stalker list is fetched with the login anyway. With logins included, any playlist; without them,
     * only one the backup keeps whole because nothing in it looks like a login (a public list), since a
     * paid provider's channel addresses usually carry the account in their path. See [withoutLogins], too.
     */
    fun mayCopyChannels(source: Source, includeCredentials: Boolean): Boolean =
        source.kind == SourceKind.M3U && (includeCredentials || isPublicPlaylist(source))

    /**
     * Whether nothing about this playlist looks like a login. The address of a file on the device can't tell: most
     * of these files were downloaded from a provider, and every channel in them has the account in its address.
     */
    private fun isPublicPlaylist(source: Source): Boolean =
        source.kind == SourceKind.M3U && !SourceRepository.isLocal(source.url) && isPublicAddress(source.url) &&
            source.username.isNullOrEmpty() && source.password.isNullOrEmpty() && source.macAddress.isNullOrEmpty()

    /**
     * The [channels] of a playlist without those that have a login in their address, however harmless the address of the
     * playlist itself is: on a home server it can be a provider's list all the same. They have it as a provider writes
     * it (`…/user/password/123.ts`), or as a key that many of them share. Public streams have keys, too, each its own.
     * A few of these are in any large public list. If it is much of one, the list is somebody's own, and nothing is left.
     */
    fun withoutLogins(channels: List<Channel>): List<Channel> {
        fun addresses(channel: Channel) = listOfNotNull(channel.streamUrl, channel.catchupSource)
        fun keys(channel: Channel) = addresses(channel)
            .flatMapTo(HashSet()) { it.substringAfter("://").substringBefore('?').split('/').drop(1).filter(::looksLikeToken) }
        val shared = channels.flatMap(::keys).groupingBy { it }.eachCount().filterValues { it > 1 && it * 10 > channels.size }.keys
        val open = channels.filter { channel ->
            addresses(channel).none { looksLikeItHasLogin(it) || PROVIDER_STREAM.containsMatchIn(it) } && keys(channel).none(shared::contains)
        }
        return if (open.size * 2 > channels.size) open else emptyList()
    }

    private val PROVIDER_STREAM = Regex("""^\w+://[^/?#]+/(live/|movie/|series/)?[^/?#]+/[^/?#]+/\d+(\.\w+)?([?#]|$)""", RegexOption.IGNORE_CASE)

    fun exportStream(channel: Channel) = BackupStream(
        streamId = channel.streamId,
        name = channel.name,
        url = channel.streamUrl,
        categoryId = channel.categoryId,
        logoUrl = channel.logoUrl,
        epgChannelId = channel.epgChannelId,
        number = channel.number,
        numberMinor = channel.numberMinor,
        tvArchiveDays = if (channel.tvArchive) channel.tvArchiveDays else 0,
        catchupSource = channel.catchupSource,
        catchupMode = channel.catchupMode,
        catchupCorrectionSecs = channel.catchupCorrectionSecs,
        hidden = channel.hidden,
        radio = channel.radio,
    )

    /** The channel as a fresh playlist download would have produced it, for [sourceId]. */
    fun restoreStream(stream: BackupStream, sourceId: Long, sortIndex: Int) = Channel(
        sourceId = sourceId,
        streamId = stream.streamId,
        name = stream.name,
        categoryId = stream.categoryId,
        logoUrl = stream.logoUrl,
        epgChannelId = stream.epgChannelId,
        tvArchive = stream.catchupSource != null,
        tvArchiveDays = stream.tvArchiveDays,
        catchupSource = stream.catchupSource,
        catchupMode = stream.catchupMode,
        catchupCorrectionSecs = stream.catchupCorrectionSecs,
        number = stream.number,
        numberMinor = stream.numberMinor,
        streamUrl = stream.url,
        hidden = stream.hidden,
        sortIndex = sortIndex,
        radio = stream.radio,
    )

    /** A guide address kept whole when nothing in it looks like a login, otherwise its server. */
    private fun guideAddressWithoutLogin(url: String): String =
        if (isPublicAddress(url)) url else serverOnly(url)

    /**
     * Whether nothing in [url] looks like a login, so a backup made without logins can keep it
     * whole: no `user:pass@`, no login in the query, no provider-style path
     * (`get.php`, `/playlist/…`, `/live/…`) and no path part that looks like a token — a long run
     * of letters mixed with digits, the shape providers use for per-subscriber links. When in
     * doubt it says no: a public address typed again costs a minute, a leaked one a subscription.
     */
    fun isPublicAddress(url: String): Boolean {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return false
        if (looksLikeItHasLogin(url)) return false
        val rest = url.substring(schemeEnd + 3)
        val path = rest.substringBefore('#').substringBefore('?').substringAfter('/', "")
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.any { it.lowercase() in PROVIDER_PATH_PARTS }) return false
        if (segments.any(::looksLikeToken)) return false
        // A query that is not a recognised login is still a query: only allow plain ones.
        val query = url.substringAfter('?', "")
        if (query.isNotEmpty() && query.split('&').any { looksLikeToken(it.substringAfter('=', "")) }) return false
        return true
    }

    private fun looksLikeToken(part: String): Boolean {
        val core = part.substringBeforeLast('.')
        if (core.length < 12) return false
        if (!core.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '=' }) return false
        val digits = core.count { it.isDigit() }
        val letters = core.count { it.isLetter() }
        // `sk_cz_iptv` or `centraleurope` are words; `a8F3kq0Zx91m` is a key. Long hex or
        // base64 runs carry digits all through them, words rarely carry more than a couple.
        return digits >= 3 && letters >= 3
    }

    private val PROVIDER_PATH_PARTS = setOf(
        "get.php", "player_api.php", "xmltv.php", "playlist", "live", "movie", "series",
        "portal.php", "c", "stalker_portal", "m3u_plus",
    )

    /**
     * The provider as it comes back. Without its login it comes back switched off: a provider that
     * tried to sign in with no password would only fail, and a playlist trimmed to its server
     * would download the server's front page as a playlist. The login, once typed in, switches it on
     * ([AppSettings.providersWithoutLogin]).
     */
    fun restoreSource(backup: BackupSource): Source = Source(
        name = backup.name,
        kind = backup.kind,
        url = backup.url,
        username = backup.username,
        password = backup.password,
        macAddress = backup.macAddress,
        epgUrl = backup.epgUrl,
        timezone = backup.timezone,
        userAgent = backup.userAgent,
        liveFormat = backup.liveFormat,
        enabled = backup.enabled && !backup.credentialsOmitted,
        syncLive = backup.syncLive,
        syncMovies = backup.syncMovies,
        syncSeries = backup.syncSeries,
        authToken = backup.authToken,
        accountToken = backup.accountToken,
        serverUserId = backup.serverUserId,
        serverId = backup.serverId,
        otherUrls = backup.otherUrls,
    )

    /** Whether [existing] on this device is the provider [backup] describes, so it is reused. */
    fun sameProvider(existing: Source, backup: BackupSource): Boolean {
        if (existing.kind != backup.kind) return false
        // A server or tuner is itself wherever its address has moved to.
        if (!backup.serverId.isNullOrEmpty() && !existing.serverId.isNullOrEmpty()) {
            return existing.serverId == backup.serverId &&
                (backup.serverUserId == null || existing.serverUserId.orEmpty() == backup.serverUserId)
        }
        fun anyServerIs(same: (here: String, there: String) -> Boolean): Boolean {
            val there = listOf(backup.url) + backup.otherUrls?.lines().orEmpty()
            return existing.servers.any { here -> there.any { same(here, it) } }
        }
        if (backup.credentialsOmitted) {
            return existing.name == backup.name && anyServerIs { here, there -> serverOnly(here) == serverOnly(there) }
        }
        return anyServerIs { here, there -> here.trimEnd('/') == there.trimEnd('/') } &&
            existing.username.orEmpty() == backup.username.orEmpty() &&
            existing.macAddress.orEmpty().equals(backup.macAddress.orEmpty(), ignoreCase = true)
    }

    /**
     * Whether an address the viewer typed (an extra guide, say) seems to carry a login: a
     * `user:pass@`, or a query naming a username, password, token, key or MAC. Such an address is
     * left out of a backup made without logins — better to type a guide address again than to
     * leak a subscription in a file that promised to hold none.
     */
    fun looksLikeItHasLogin(url: String): Boolean {
        if (stripUserInfo(url) != url) return true
        val query = url.substringAfter('?', "").lowercase()
        if (query.isEmpty()) return false
        return query.split('&').any { param ->
            val name = param.substringBefore('=')
            LOGIN_PARAMS.any { name == it || name.endsWith("_$it") }
        }
    }

    private val LOGIN_PARAMS = listOf("username", "user", "password", "pass", "pwd", "token", "key", "apikey", "mac", "auth")

    /**
     * `http://user:pass@host:8080/get.php?x=y` → `http://host:8080`. Of a file on the device, only that it is one:
     * providers like to put the user name into the file's name, and another device doesn't have it anyway.
     */
    internal fun serverOnly(url: String): String {
        if (SourceRepository.isLocal(url)) return "file://"
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return ""
        val rest = url.substring(schemeEnd + 3)
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@')
        return url.substring(0, schemeEnd + 3) + host
    }

    /** Drops a `user:pass@` from an address and keeps the rest. */
    internal fun stripUserInfo(url: String): String {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return url
        val rest = url.substring(schemeEnd + 3)
        val authorityEnd = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authorityEnd)
        val at = authority.lastIndexOf('@')
        if (at < 0) return url
        return url.substring(0, schemeEnd + 3) + authority.substring(at + 1) + rest.substring(authorityEnd)
    }
}

class BackupException(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason { NOT_A_BACKUP, TOO_NEW }
}
