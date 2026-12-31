/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.data.db.SourceDao
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.AddressLogin
import app.opentv.data.remote.StalkerApi
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.server.HomeDevices
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

class SourceRepository(
    private val dao: SourceDao,
    private val api: XtreamApi,
    private val stalkerApi: StalkerApi,
    /** Runs after a provider's details were changed, with what they were and what they are now. */
    private val onEdited: suspend (before: Source, after: Source) -> Unit = { _, _ -> },
    private val homeDevices: HomeDevices? = null,
    /** What a provider is called that was given no name. */
    private val defaultName: (SourceKind) -> String = { if (it == SourceKind.M3U) "My playlist" else "My provider" },
    /** Opens a playlist that was chosen with the system's file picker: see [PlaylistFiles]. */
    private val openChosen: (String) -> InputStream = { throw FileNotFoundException(it) },
) {
    fun observeAll(): Flow<List<Source>> = dao.observeAll()

    /** See [SourceDao.observeHasLiveTv]. */
    fun observeHasLiveTv(): Flow<Boolean> = dao.observeHasLiveTv().distinctUntilChanged()

    /** See [SourceDao.observeWithLiveTv]. */
    fun observeWithLiveTv(): Flow<List<Source>> = dao.observeWithLiveTv().distinctUntilChanged()

    suspend fun enabled(): List<Source> = dao.enabled()

    suspend fun byId(id: Long): Source? = dao.byId(id)

    suspend fun save(source: Source): Long = withContext(Dispatchers.IO) {
        val normalised = source.copy(url = normaliseUrl(source.url, source.kind))
        if (source.id == 0L) dao.insert(normalised)
        else {
            val before = dao.byId(source.id)
            dao.update(normalised)
            if (before != null) onEdited(before, normalised)
            source.id
        }
    }

    /**
     * [draft] ready to [save]. Most providers are what was typed. For a media server or a tuner that
     * was only an address and a login, and this is where the app signs in. Throws when it can't,
     * with a message fit to show. One without a name gets one here.
     */
    suspend fun prepared(draft: Source): Source = withContext(Dispatchers.IO) {
        val ready = homeDevices?.complete(draft) ?: draft
        if (ready.name.isBlank()) ready.copy(name = freeName(defaultName(ready.kind), ready.id)) else ready
    }

    /** [name], or "[name] 2" and so on if a provider other than [id] is called that already. */
    private suspend fun freeName(name: String, id: Long): String {
        val taken = dao.observeAll().first().filter { it.id != id }.mapTo(HashSet()) { it.name.trim().lowercase() }
        return generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name $it" }.first { it.lowercase() !in taken }
    }

    /** Checks the details work before the user is committed to them. */
    suspend fun test(source: Source): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            when (source.kind) {
                SourceKind.XTREAM -> {
                    val info = api.authenticate(
                        source.copy(url = normaliseUrl(source.url, source.kind)),
                    )
                    buildString {
                        append("Connected")
                        info.username?.let { append(" as $it") }
                        info.maxConnections?.let { append(" · $it connection(s)") }
                        info.expiryMillis?.let {
                            append(" · expires ${java.text.DateFormat.getDateInstance().format(java.util.Date(it))}")
                        }
                    }
                }
                SourceKind.M3U -> {
                    val local = localFile(source.url)
                    when {
                        isChosen(source.url) -> {
                            val name = fileName(source.url)
                            val empty = runCatching { openChosen(source.url).use { it.read() < 0 } }
                                .getOrElse { error(GONE.format(name)) }
                            if (empty) error("$name is empty") else "Found $name."
                        }
                        // A network playlist is still only checked on first sync: fetching it
                        // here would download the whole thing twice to learn nothing new. All
                        // that can be told here is whether it is an address at all.
                        local == null -> {
                            AddressLogin.parse(normaliseUrl(source.url, source.kind))
                            "Playlist address looks valid. It will be checked on first sync."
                        }
                        !local.exists() -> error("No file at ${local.path}")
                        !local.isFile -> error("${local.path} is a folder, not a playlist file")
                        !local.canRead() -> error(
                            "${local.path} cannot be read. A file under " +
                                "Android/data/app.opentv/files needs no permission; elsewhere " +
                                "on shared storage it does.",
                        )
                        local.length() == 0L -> error("${local.name} is empty")
                        else -> "Found ${local.name} (${local.length()} bytes)."
                    }
                }
                SourceKind.STALKER -> {
                    stalkerApi.handshakeTest(source.copy(url = normaliseUrl(source.url, source.kind)))
                    "Portal accepted the MAC address. Loading channels…"
                }
                SourceKind.HDHOMERUN, SourceKind.JELLYFIN, SourceKind.EMBY, SourceKind.PLEX ->
                    homeDevices?.check(source) ?: "Connected to ${source.name}."
            }
        }
    }

    companion object {
        /**
         * Users paste all sorts of things. Accept them all rather than making someone guess
         * the format: a trailing slash, a missing scheme, or a full `get.php` URL copied out
         * of a provider's welcome email.
         *
         * For an Xtream source we want the bare host, so API paths are stripped. For an M3U
         * source the URL *is* the playlist — stripping the path there would destroy it, which
         * is why [kind] is not optional.
         *
         * Pure and static so it can be tested without standing up the repository.
         */
        fun normaliseUrl(raw: String, kind: SourceKind): String {
            var url = raw.trim()
            if (url.isEmpty()) return url
            // A playlist can sit on the device itself — generated on a NAS and copied over, or
            // merged from other lists on a PC. Those have no server to be fetched from, and
            // prefixing a scheme turns file:///sdcard/x.m3u into http://file:///sdcard/x.m3u,
            // which no loader can make sense of.
            if (kind == SourceKind.M3U && isLocal(url)) return url
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                url = "http://$url"
            }
            if (kind == SourceKind.M3U) return url
            // A Stalker portal URL is the portal path itself (e.g. .../stalker_portal or .../c) —
            // stripping Xtream API paths would be wrong; just tidy the trailing slash.
            if (kind == SourceKind.STALKER) return url.trimEnd('/')
            // A media server can live under a path too (`http://nas/jellyfin`); only what a browser
            // adds after it goes.
            if (kind.isMediaServer || kind == SourceKind.HDHOMERUN) {
                return url.substringBefore('#').substringBefore('?').trimEnd('/').removeSuffix("/web").trimEnd('/')
            }

            // Only the API script and what follows it go. A path *before* it is part of the
            // server address — a panel behind a reverse proxy lives at http://host/iptv, and
            // its API at http://host/iptv/player_api.php — so it has to survive.
            url = url.substringBefore("/player_api.php")
                .substringBefore("/panel_api.php")
                .substringBefore("/get.php")
                .substringBefore("/xmltv.php")
                .substringBefore('?')
                .substringBefore('#')
            return url.trimEnd('/')
        }

        /**
         * Whether a playlist address is one the device can open by itself, with no network
         * and no server anywhere.
         *
         * `file://` is the scheme that costs nothing: a playlist under the
         * app's own external files directory — `Android/data/app.opentv/files/`, where a file
         * copied over ADB or by a file manager naturally lands — is readable with no runtime
         * permission at all, on every Android version. Anywhere else a file has to be [isChosen].
         */
        fun isLocal(url: String): Boolean = url.trim().startsWith("file://", ignoreCase = true) || isChosen(url)

        /** Whether a playlist was chosen with the system's file picker: see [PlaylistFiles]. */
        fun isChosen(url: String): Boolean = url.trim().startsWith("content://", ignoreCase = true)

        /** What the file is called that [isChosen]. */
        fun fileName(url: String): String {
            val name = url.trim().substringAfter('#', url.trim())
            // It throws if something other than a code follows a %. Then the name stays as it is.
            return runCatching { URLDecoder.decode(name.replace("+", "%2B"), "UTF-8") }.getOrDefault(name).substringAfterLast('/')
        }

        /** What to say about a chosen file that was deleted or moved since. */
        const val GONE = "%s can't be opened any more. Edit this provider and choose the file again."

        /**
         * The file behind a `file://` playlist address, or null if the address is not one.
         *
         * Tries the strict URI form first so `%20` decodes, then falls back to the raw path:
         * `URI()` rejects an unescaped space, and a filename is perfectly entitled to contain
         * one. Nothing here touches the disk, so a caller still has to check [File.exists].
         */
        fun localFile(url: String): File? {
            if (!isLocal(url) || isChosen(url)) return null
            val trimmed = url.trim()
            runCatching { File(URI(trimmed)) }.getOrNull()?.let { return it }
            // isLocal already matched the prefix, case-insensitively, so its length is fixed.
            val path = trimmed.substring("file://".length)
            if (path.isEmpty()) return null
            return File(if (path.startsWith("/")) path else "/$path")
        }
    }
}
