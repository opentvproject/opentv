/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.core.AppSettings
import app.opentv.data.model.Addon
import app.opentv.data.model.AddonCatalog
import app.opentv.data.model.AddonDetails
import app.opentv.data.model.AddonKind
import app.opentv.data.model.AddonManifest
import app.opentv.data.model.AddonTitle
import app.opentv.data.model.AddonTypes
import app.opentv.data.model.AddonVideo
import app.opentv.data.model.StremioAddon
import app.opentv.data.model.StremioStream
import app.opentv.data.remote.AddonException
import app.opentv.data.remote.AddonProblem
import app.opentv.data.remote.StremioAddress
import app.opentv.data.remote.StremioClient
import app.opentv.data.remote.server.ServerSubtitle
import app.opentv.player.ServedStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The Stremio add-ons the viewer has set up: what each of them has, and what is playing from one.
 *
 * Nothing is asked of an add-on until the viewer opens something of it. Only its manifest, which says
 * what it has, is fetched again by itself, once a day at most and with Movies or Shows open.
 */
class Addons(
    private val settings: AppSettings,
    private val client: StremioClient,
    /** For the manifests, and what was watched. */
    private val folder: File,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val manifests = MutableStateFlow(emptyMap<String, AddonManifest>())

    val all: StateFlow<List<Addon>> = combine(settings.stremioAddons, manifests) { list, known ->
        list.map { it.with(known[it.manifestUrl]) }
    }.stateIn(scope, SharingStarted.Eagerly, settings.stremioAddons.value.map { it.with(null) })

    private fun StremioAddon.with(manifest: AddonManifest?) = Addon(manifestUrl, manifest?.name ?: name, manifest)

    /**
     * What [all] is about to say. It hears of what was just read or set up a moment later, which is soon
     * enough for a page that lists them. Whoever asks them something in that moment would find that none has
     * an answer, and a show would have no episodes.
     */
    private val current: List<Addon>
        get() = manifests.value.let { known -> settings.stremioAddons.value.map { it.with(known[it.manifestUrl]) } }

    // ---- Which there are ------------------------------------------------------------------------

    fun nameOf(address: String): String = current.firstOrNull { it.address == address }?.name.orEmpty()

    private val recalling = Mutex()
    private val triedAt = ConcurrentHashMap<String, Long>()

    private fun files(): Map<String, File> = settings.stremioAddons.value.map { it.manifestUrl }.associateWith(::manifestFile)

    /** What was heard from the add-ons the last time. No more than reading some small files, and only once. */
    private suspend fun recall() = recalling.withLock {
        val unknown = files().filterKeys { it !in manifests.value }.ifEmpty { return@withLock }
        withContext(Dispatchers.IO) {
            for ((address, file) in unknown) {
                runCatching { client.readManifest(file.readText()) }.onSuccess { found -> manifests.update { it + (address to found) } }
            }
        }
    }

    /** Finds out what the add-ons have: from the last time first, and from themselves if that is a day old. */
    suspend fun look() {
        recall()
        withContext(Dispatchers.IO) {
            val files = files()
            for ((address, file) in files) {
                val isFresh = address in manifests.value && now() - file.lastModified() in 0 until ASK_AGAIN_MILLIS
                if (isFresh || now() - (triedAt[address] ?: 0) in 0 until TRY_AGAIN_MILLIS) continue
                triedAt[address] = now()
                // One that can't be reached now is shown as it was, or not yet.
                launch { runCatching { keep(address, client.manifestText(address)) } }
            }
            // Of add-ons that were removed while the app was closed, or by putting back a backup.
            folder.listFiles { file -> file.name.startsWith(MANIFEST) }?.forEach { if (it !in files.values) it.delete() }
        }
    }

    /**
     * Sets up the add-on at the address that was typed or pasted. One that wants settings of its own
     * first is told about, but not kept: with those it gets another address.
     *
     * @throws AddonException if there is none.
     */
    suspend fun add(typed: String): Addon {
        val address = StremioAddress.tidied(typed) ?: throw AddonException(AddonProblem.ADDRESS)
        val text = client.manifestText(address)
        val manifest = client.readManifest(text)
        if (!manifest.needsSetUp) {
            withContext(Dispatchers.IO) { keep(address, text) }
            settings.addStremioAddon(StremioAddon(address, manifest.name))
        }
        return Addon(address, manifest.name, manifest)
    }

    private fun keep(address: String, text: String): AddonManifest {
        val manifest = client.readManifest(text)
        manifests.update { it + (address to manifest) }
        try {
            folder.mkdirs()
            manifestFile(address).writeText(text)
        } catch (e: IOException) {
            // A full disk. It is asked for again the next time.
        }
        return manifest
    }

    fun remove(address: String) {
        settings.removeStremioAddon(address)
        manifests.update { it - address }
        scope.launch(Dispatchers.IO) { manifestFile(address).delete() }
    }

    /** Named so that nobody can read the address off it: that can have a key in it. */
    private fun manifestFile(address: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(address.toByteArray())
        return File(folder, MANIFEST + digest.take(16).joinToString("") { "%02x".format(it) })
    }

    // ---- What they have -------------------------------------------------------------------------

    /** A stretch of a list, from the title after the first [skip]. */
    suspend fun titles(
        address: String,
        catalog: AddonCatalog,
        genre: String? = null,
        search: String? = null,
        skip: Int = 0,
    ): List<AddonTitle> = client.titles(
        address,
        catalog,
        buildMap {
            if (search != null) put(AddonCatalog.SEARCH, search)
            if (genre != null) put(AddonCatalog.GENRE, genre)
            if (skip > 0) put(AddonCatalog.SKIP, skip.toString())
        },
    )

    private val lately = LinkedHashMap<String, AddonDetails>()

    private fun keyOf(address: String, title: AddonTitle) = "$address ${title.type} ${title.id}"

    /** What [details] found out not long ago, for a page that is come back to. */
    fun known(address: String, title: AddonTitle): AddonDetails? = synchronized(lately) { lately[keyOf(address, title)] }

    /**
     * Everything about [title], which came from [address]: from there, or from another add-on if that
     * one only has lists. What nobody knows more about is [title] as it is.
     *
     * @throws AddonException for a show if nobody could be asked for its episodes.
     */
    suspend fun details(address: String, title: AddonTitle): AddonDetails {
        known(address, title)?.let { return it }
        recall()
        val askable = current.sortedByDescending { it.address == address }
            .filter { it.manifest?.offers("meta", title.type, title.id) == true }
        var failure: AddonException? = null
        for (addon in askable) {
            val found = try {
                client.details(addon.address, title.type, title.id)
            } catch (e: AddonException) {
                if (failure == null) failure = e
                null
            } ?: continue
            return found.copy(title = found.title.or(title)).also { details ->
                synchronized(lately) {
                    lately[keyOf(address, title)] = details
                    if (lately.size > KEPT_DETAILS) lately.remove(lately.keys.first())
                }
            }
        }
        if (title.type == AddonTypes.SERIES) failure?.let { throw it }
        return AddonDetails(title, emptyList())
    }

    /** What the page of a title says goes before what the list said of it, which can have what the page has not. */
    private fun AddonTitle.or(listed: AddonTitle) = copy(
        id = listed.id,
        type = listed.type,
        name = name.ifEmpty { listed.name },
        poster = poster ?: listed.poster,
        years = years ?: listed.years,
        rating = rating ?: listed.rating,
        backdrop = backdrop ?: listed.backdrop,
        plot = plot ?: listed.plot,
        genres = genres.ifEmpty { listed.genres },
    )

    /** What the add-ons have to play. [done] once every one that was asked has answered, or failed to. */
    data class Found(
        val streams: List<StremioStream> = emptyList(),
        /** How many more there are that OpenTV can't open: torrents, and pages for a browser. */
        val elsewhere: Int = 0,
        val asked: Int = 0,
        val answered: Int = 0,
        val problem: AddonException? = null,
    ) {
        val done: Boolean get() = answered >= asked
    }

    /**
     * Asks every add-on that has streams for those of a video, all at once. Each answer is added at the
     * end as it comes, so nothing moves under the viewer's thumb.
     */
    fun streams(type: String, video: AddonVideo): Flow<Found> = channelFlow {
        video.streams?.let { send(Found(it)); return@channelFlow }
        recall()
        // One that hasn't been heard from yet may well have some.
        val askable = current.filter { it.manifest?.offers("stream", type, video.id) ?: true }
        val found = MutableStateFlow(Found(asked = askable.size))
        send(found.value)
        val inOrder = Mutex()
        for (addon in askable) launch {
            val answer = runCatching { client.streams(addon.address, addon.name, type, video.id) }
            inOrder.withLock {
                found.update { so ->
                    so.copy(
                        streams = so.streams + answer.getOrNull()?.playable.orEmpty(),
                        elsewhere = so.elsewhere + (answer.getOrNull()?.elsewhere ?: 0),
                        answered = so.answered + 1,
                        problem = so.problem ?: answer.exceptionOrNull() as? AddonException,
                    )
                }
                send(found.value)
            }
        }
    }

    // ---- What was watched -----------------------------------------------------------------------

    /** A video that was started, with what it takes to show it under "Continue watching" and to go on after it. */
    @Serializable
    data class Watched(
        val address: String,
        val type: String,
        val id: String,
        val name: String,
        val poster: String? = null,
        val years: String? = null,
        val video: String,
        val videoName: String? = null,
        val season: Int? = null,
        val number: Int? = null,
        /** Which of the streams it was. */
        val addonName: String = "",
        val stream: String = "",
        val group: String? = null,
        val file: String? = null,
        val atMillis: Long = 0,
    ) {
        val title: AddonTitle get() = AddonTitle(type, id, name, poster, years = years)
        val mediaKey: String get() = keyOf(type, video)

        /** As the player and the shelf call it. */
        val label: String
            get() = listOfNotNull(name, AddonVideo(video, videoName, season, number).numberedName).joinToString(" · ")
    }

    private val watchedFile get() = File(folder, "watched.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val _watched = MutableStateFlow<Map<String, Watched>?>(null)
    private val writing = Mutex()

    /** By media key. */
    val watched: Flow<Map<String, Watched>> = _watched.map { it ?: readWatched() }

    suspend fun watched(mediaKey: String): Watched? = if (isKey(mediaKey)) (_watched.value ?: readWatched())[mediaKey] else null

    private suspend fun readWatched(): Map<String, Watched> = writing.withLock {
        _watched.value ?: withContext(Dispatchers.IO) {
            runCatching { json.decodeFromString<List<Watched>>(watchedFile.readText()) }.getOrDefault(emptyList()).associateBy { it.mediaKey }
        }.also { _watched.value = it }
    }

    /** Puts down that [stream] of [video] is what plays now. */
    suspend fun starting(address: String, title: AddonTitle, video: AddonVideo, stream: StremioStream): Watched {
        remember(stream)
        return entry(address, title, video).copy(addonName = stream.addonName, stream = stream.title, group = stream.group, file = stream.file)
            .also { write(it) }
    }

    /** Puts down what [video] is, when all that is done with it is to tick it off. */
    suspend fun note(address: String, title: AddonTitle, video: AddonVideo) {
        val entry = entry(address, title, video)
        if (watched(entry.mediaKey) == null) write(entry)
    }

    private fun entry(address: String, title: AddonTitle, video: AddonVideo) = Watched(
        address, title.type, title.id, title.name, title.poster, title.years,
        video.id, video.name, video.season, video.number, atMillis = now(),
    )

    private suspend fun write(entry: Watched) {
        val before = _watched.value ?: readWatched()
        writing.withLock {
            val list = ((_watched.value ?: before) - entry.mediaKey + (entry.mediaKey to entry)).values.toList().takeLast(KEPT_WATCHED)
            _watched.value = list.associateBy { it.mediaKey }
            withContext(Dispatchers.IO) {
                runCatching {
                    folder.mkdirs()
                    watchedFile.writeText(json.encodeToString(list))
                }
            }
        }
    }

    /** Drops what is on nobody's list of places to carry on from any more: [kept] are the ones that are. */
    suspend fun forgetAllBut(kept: Set<String>) {
        readWatched()
        writing.withLock {
            val list = _watched.value.orEmpty().filterKeys { it in kept }
            _watched.value = list
            withContext(Dispatchers.IO) { runCatching { watchedFile.writeText(json.encodeToString(list.values.toList())) } }
        }
    }

    /** The episode after the one with [mediaKey], if that is one, and it is out. */
    suspend fun following(mediaKey: String): NextVideo? {
        val seen = watched(mediaKey)?.takeIf { it.type != AddonTypes.MOVIE && it.season != null } ?: return null
        val details = runCatching { details(seen.address, seen.title) }.getOrNull() ?: return null
        val at = details.videos.indexOfFirst { it.id == seen.video }.takeIf { it >= 0 } ?: return null
        val next = details.videos.drop(at + 1).firstOrNull { (it.releasedAtMillis ?: 0) <= now() } ?: return null
        // The specials stand at the end. Nobody's story goes on with those.
        if (next.season == 0 && seen.season != 0) return null
        return Following(seen, details.title, next)
    }

    private inner class Following(
        private val seen: Watched,
        private val show: AddonTitle,
        private val video: AddonVideo,
    ) : NextVideo {
        private val looking = Mutex()
        private var found: String? = null

        override val mediaKey: String get() = keyOf(show.type, video.id)
        override val title: String get() = listOfNotNull(show.name, video.numberedName).joinToString(" · ")

        /** That of a stream like the one that is on now. */
        override suspend fun address(): String? = looking.withLock {
            found ?: findLike(seen, video)?.let { stream ->
                starting(seen.address, show, video, stream)
                stream.url
            }.also { found = it }
        }
    }

    /** The stream for [video] that is most like what was chosen before. Nobody waits for the slower add-ons if a quick one has it. */
    private suspend fun findLike(seen: Watched, video: AddonVideo): StremioStream? {
        fun StremioStream.isOfTheSameKind() = group != null && group == seen.group && addonName == seen.addonName
        val streams = streams(seen.type, video).first { it.done || it.streams.any { stream -> stream.isOfTheSameKind() } }.streams
        return streams.firstOrNull { it.isOfTheSameKind() }
            ?: streams.firstOrNull { isTheOne(seen, it) }
            ?: streams.firstOrNull { it.title == seen.stream && it.addonName == seen.addonName }
            ?: streams.firstOrNull { it.addonName == seen.addonName }
            ?: streams.firstOrNull()
    }

    /** Whether [stream] is what was played the last time. Its address says nothing: that is often a new one. */
    fun isTheOne(seen: Watched, stream: StremioStream): Boolean =
        stream.addonName == seen.addonName && stream.title == seen.stream && stream.file == seen.file && stream.group == seen.group

    private val StremioStream.file: String? get() = details?.lineSequence()?.firstOrNull()

    /** The streams that were picked, by address, for the subtitles that come with them. */
    private val picked = ConcurrentHashMap<String, StremioStream>()

    fun remember(stream: StremioStream) {
        picked[stream.url] = stream
    }

    /**
     * [url] for the player if it is an add-on's, or else null. It comes first as it is. Once it no
     * longer works, which many don't after some hours, the add-on is asked for another.
     */
    suspend fun served(mediaKey: String, url: String): ServedStream? {
        val seen = watched(mediaKey)
        if (seen == null && !picked.containsKey(url)) return null
        return object : ServedStream {
            override suspend fun open(converted: Boolean, afresh: Boolean): ServedStream.Opened? {
                if (converted) return null
                if (!afresh || seen == null) return opened(url)
                val video = AddonVideo(seen.video, seen.videoName, seen.season, seen.number)
                val again = findLike(seen, video) ?: return opened(url)
                remember(again)
                return opened(again.url)
            }

            private fun opened(url: String) = ServedStream.Opened(
                url,
                picked[url]?.subtitles.orEmpty().mapNotNull { file ->
                    val type = subtitleType(file.url) ?: return@mapNotNull null
                    ServerSubtitle(file.url, type, file.language, label = null)
                },
            )
        }
    }

    /** What kind of subtitle file it is, going by its name. Most are plain SubRip, with or without saying so. */
    private fun subtitleType(url: String): String? = when (url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()) {
        "vtt" -> "text/vtt"
        "ass", "ssa" -> "text/x-ssa"
        "ttml", "dfxp", "xml" -> "application/ttml+xml"
        "zip", "rar", "gz" -> null
        else -> "application/x-subrip"
    }

    /** The film or episode [mediaKey] stands for, as others know it: most add-ons go by the numbers of IMDb. */
    suspend fun identify(mediaKey: String): TitleIdentity? {
        val seen = watched(mediaKey) ?: return null
        val isMovie = seen.type == AddonTypes.MOVIE
        if (!isMovie && (seen.season == null || seen.number == null)) return null
        return TitleIdentity(isMovie, seen.name, seen.title.year, TitleIdentity.imdb(seen.id), null, seen.season, seen.number)
    }

    companion object {
        private const val PREFIX = "stremio:"
        private const val MANIFEST = "manifest-"
        private const val ASK_AGAIN_MILLIS = 24L * 60 * 60 * 1000
        private const val TRY_AGAIN_MILLIS = 60_000L
        private const val KEPT_DETAILS = 12
        private const val KEPT_WATCHED = 300

        /** What a video of an add-on goes by among the places viewers have got to. */
        fun keyOf(type: String, video: String) = "$PREFIX$type:$video"

        fun isKey(mediaKey: String) = mediaKey.startsWith(PREFIX)

        fun isKey(mediaKey: String, kind: AddonKind) =
            isKey(mediaKey) && kind.holds(mediaKey.removePrefix(PREFIX).substringBefore(':'))

        /** A channel, which has no place to carry on from. */
        fun isLive(mediaKey: String) = mediaKey.startsWith("$PREFIX${AddonTypes.TV}:")
    }
}
