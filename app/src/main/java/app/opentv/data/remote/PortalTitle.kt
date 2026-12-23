/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * A film or an episode on a Stalker portal, and the address it is stored under here:
 * `stalker://5/vod/2301?cmd=…`. Nothing plays that. It says what the portal has to be asked for when
 * somebody wants to watch, as its real addresses only last for one viewing.
 */
data class PortalTitle(
    val sourceId: Long,
    /** The portal's id for the film, or for the show an episode is of. */
    val id: String,
    /** What the portal turns into a link. */
    val cmd: String? = null,
    /** Which episode of its season; 0 for a film. */
    val number: Int = 0,
    /** The portal's own ids for an episode, where it gives each one its own. */
    val seasonId: String? = null,
    val episodeId: String? = null,
    /** The portal has one or more files for the title, and wants to be asked for one of those. */
    val inFiles: Boolean = false,
) {
    val address: String
        get() = buildString {
            append(SCHEME).append(sourceId).append(PATH).append(encode(id))
            var sign = '?'
            fun add(name: String, value: String?) {
                if (value.isNullOrEmpty()) return
                append(sign).append(name).append('=').append(encode(value))
                sign = '&'
            }
            add("season", seasonId)
            add("episode", episodeId)
            add("number", number.takeIf { it > 0 }?.toString())
            add("files", if (inFiles) "1" else null)
            add("cmd", cmd)
        }

    companion object {
        private const val SCHEME = "stalker://"
        private const val PATH = "/vod/"

        /** The title that is stored under [address], or null if that is something else. */
        fun of(address: String): PortalTitle? {
            val rest = address.takeIf { it.startsWith(SCHEME) }?.removePrefix(SCHEME) ?: return null
            val sourceId = rest.substringBefore(PATH, "").toLongOrNull() ?: return null
            val what = rest.substringAfter(PATH)
            val asked = what.substringAfter('?', "").split('&').filter { '=' in it }
                .associate { it.substringBefore('=') to decode(it.substringAfter('=')) }
            return PortalTitle(
                sourceId = sourceId,
                id = decode(what.substringBefore('?')).ifEmpty { return null },
                cmd = asked["cmd"],
                number = asked["number"]?.toIntOrNull() ?: 0,
                seasonId = asked["season"],
                episodeId = asked["episode"],
                inFiles = asked["files"] == "1",
            )
        }

        private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")
        private fun decode(text: String) = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)
    }
}

/** The lists a portal has besides its channels. Many keep their shows among the films and have no second one. */
enum class PortalShelf(val type: String) { FILMS("vod"), SHOWS("series") }

/** One entry of such a list: a film, or a show with those of its episodes that the list names. */
class PortalItem private constructor(val id: String, val film: Movie?, val show: Series?, val episodes: List<Episode>) {
    constructor(film: Movie) : this(film.streamId, film, null, emptyList())
    constructor(show: Series, episodes: List<Episode>) : this(show.seriesId, null, show, episodes)
}

/** A page of a list. [total] is how many entries all of its pages have together. */
class PortalPage(val total: Int, val perPage: Int, val items: List<PortalItem>) {
    /** How many pages there are. */
    val pages: Int get() = if (perPage <= 0) 1 else (total + perPage - 1) / perPage
}

/** An address that plays a film or an episode now, and the subtitle files that go with it. */
class PortalLink(val url: String, val subtitles: List<Subtitle> = emptyList()) {
    class Subtitle(val url: String, val language: String?)
}
