/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.model

import kotlinx.serialization.Serializable

/**
 * A user-added Stremio add-on: a small web service (identified by its manifest URL) with lists of
 * titles to browse, playable stream links for them, or both. OpenTV ships with none — the user pastes
 * the manifest URL of an add-on they have configured themselves (including any debrid key, which is
 * baked into that personalised URL on the add-on's own site, never entered into OpenTV). Stored
 * on-device only, exactly like a provider credential.
 *
 * This is the same open protocol Stremio and Kodi speak; OpenTV is only a neutral client for it and
 * hosts, indexes and bundles no content of its own.
 */
@Serializable
data class StremioAddon(
    /** The manifest URL the user pasted, e.g. https://…/manifest.json. Its identity for de-dup. */
    val manifestUrl: String,
    /** Display name read from the add-on's manifest at add time. */
    val name: String,
)

/** An add-on as far as it is known: [manifest] is null until it has been heard from. */
data class Addon(val address: String, val name: String, val manifest: AddonManifest?) {
    val id: Long = idOf(address)

    /** Its lists for one of the two pages, those left out that can't be opened by just looking at them. */
    fun lists(kind: AddonKind): List<AddonCatalog> = all(kind).filter { it.canBrowse }

    /** The ones that can be searched, which a list can be for without ever showing up on its own. */
    fun searchable(kind: AddonKind): List<AddonCatalog> = all(kind).filter { it.canSearch }

    private fun all(kind: AddonKind) = manifest?.catalogs.orEmpty().filter { kind.holds(it.type) }

    /** What to call [list] next to the others on its page: often there are two called "Popular". */
    fun nameOf(list: AddonCatalog, kind: AddonKind): String =
        if (all(kind).any { it.key != list.key && it.name.equals(list.name, ignoreCase = true) }) "${list.name} (${list.type})"
        else list.name

    companion object {
        /** Stands for an add-on where a provider's number would be. Those count up from one. */
        fun idOf(address: String): Long = -1L - (address.hashCode().toLong() and 0x7fffffff)
    }
}

/** Which page of the app shows what. Stremio's types are open-ended ("tv", "anime", …): films are one page, the rest the other. */
enum class AddonKind {
    MOVIES, SHOWS;

    fun holds(type: String): Boolean = (type == AddonTypes.MOVIE) == (this == MOVIES)
}

object AddonTypes {
    const val MOVIE = "movie"
    const val SERIES = "series"

    /** A channel: what it plays is live. */
    const val TV = "tv"
}

/** What an add-on says of itself in its manifest. */
data class AddonManifest(
    val id: String,
    val name: String,
    val catalogs: List<AddonCatalog>,
    val resources: List<AddonResource>,
    /** It has to be set up on a page of its own first, and is of no use before that. */
    val needsSetUp: Boolean = false,
) {
    fun offers(resource: String): Boolean = resources.any { it.name == resource }

    fun offers(resource: String, type: String): Boolean = resources.any { it.name == resource && type in it.types }

    /** Whether it wants to be asked for [resource] of the title or video [id]. */
    fun offers(resource: String, type: String, id: String): Boolean = resources.any { offer ->
        offer.name == resource && type in offer.types && (offer.idPrefixes.isEmpty() || offer.idPrefixes.any { id.startsWith(it) })
    }
}

/** Something an add-on can be asked for. No [idPrefixes] means every id. */
data class AddonResource(val name: String, val types: List<String>, val idPrefixes: List<String>)

/** A list of titles an add-on has, and what it can be narrowed down by. */
data class AddonCatalog(val type: String, val id: String, val name: String, val extras: List<AddonExtra> = emptyList()) {
    /** Unique within its add-on: the same id often stands for films and for shows. */
    val key: String get() = "$type/$id"

    val canSearch: Boolean
        get() = extras.any { it.name == SEARCH } && extras.none { it.required && it.name != SEARCH }

    /** It goes on after the first titles. */
    val hasMore: Boolean get() = extras.any { it.name == SKIP }

    val genres: List<String> get() = extras.firstOrNull { it.name == GENRE }?.options.orEmpty()

    /** There is no whole list, only one for each genre. */
    val needsGenre: Boolean get() = extras.any { it.name == GENRE && it.required }

    val canBrowse: Boolean get() = extras.none { it.required && !(it.name == GENRE && it.options.isNotEmpty()) }

    companion object {
        const val SEARCH = "search"
        const val GENRE = "genre"
        const val SKIP = "skip"
    }
}

data class AddonExtra(val name: String, val required: Boolean = false, val options: List<String> = emptyList())

/** A film, show or channel as an add-on lists it. */
data class AddonTitle(
    val type: String,
    val id: String,
    val name: String,
    val poster: String? = null,
    /** The picture is not a poster but, say, a channel's logo, and is not to be cropped to one. */
    val posterIsWhole: Boolean = false,
    /** "2019", or "2008-2013" for a show. */
    val years: String? = null,
    val rating: Double? = null,
    val backdrop: String? = null,
    val plot: String? = null,
    val cast: List<String> = emptyList(),
    val directors: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    /** As the add-on puts it: "49 min". */
    val runtime: String? = null,
) {
    val isLive: Boolean get() = type == AddonTypes.TV

    val year: Int? get() = years?.take(4)?.toIntOrNull()?.takeIf { it in 1870..2200 }
}

/** An episode, or whatever else a title is made up of. */
data class AddonVideo(
    val id: String,
    val name: String?,
    val season: Int? = null,
    val number: Int? = null,
    val releasedAtMillis: Long? = null,
    val plot: String? = null,
    val picture: String? = null,
    /** Already known, and then no add-on is asked for any. */
    val streams: List<StremioStream>? = null,
) {
    /** "S1E3 · Fog Warning", as the app writes every episode. */
    val numberedName: String?
        get() = listOfNotNull(if (season != null && number != null) "S${season}E$number" else null, name?.ifBlank { null })
            .joinToString(" · ").ifEmpty { null }
}

/** [title] with everything the add-on knows about it, and its [videos], in the order to watch them in. */
data class AddonDetails(val title: AddonTitle, val videos: List<AddonVideo>, val defaultVideo: String? = null) {
    /** There are episodes to choose from. What a channel has of those is its programme guide. */
    val isSeries: Boolean get() = !title.isLive && (title.type == AddonTypes.SERIES || videos.size > 1)

    /** What to play of a title that isn't made up of episodes. */
    val itself: AddonVideo
        get() = when {
            title.isLive -> null
            else -> videos.firstOrNull { it.id == defaultVideo } ?: videos.singleOrNull()
        } ?: AddonVideo(defaultVideo?.takeUnless { title.isLive } ?: title.id, null)
}

/**
 * A single playable stream an add-on returned for a title. OpenTV keeps only streams that carry a
 * direct, ready-to-play [url] (what debrid-backed add-ons return); raw torrent (infoHash-only)
 * entries are dropped, because OpenTV plays URLs and deliberately does no torrenting itself.
 */
data class StremioStream(
    /** With the headers to ask for it with after it, if the add-on gave any (see StreamSpec). */
    val url: String,
    /** A human label for the quality/source line the add-on supplied (e.g. "4K • 12GB"). */
    val title: String,
    /** Which add-on produced this, for grouping in the picker. */
    val addonName: String,
    /** What else the add-on says of it, often several lines. */
    val details: String? = null,
    /** Streams of different episodes that belong together: the next one goes on with the same. */
    val group: String? = null,
    val subtitles: List<AddonSubtitle> = emptyList(),
)

data class AddonSubtitle(val url: String, val language: String?)
