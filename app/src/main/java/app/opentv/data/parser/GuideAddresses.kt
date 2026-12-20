/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.parser

/**
 * A guide address field that may hold several addresses.
 *
 * Playlists often name more than one guide in their header —
 * `url-tvg="https://a/epg1.xml.xz,https://b/epg2.xml.gz"` — and people paste the same into the
 * guide field. Read as one address it is a link to nothing (HTTP 404, #115). Split here, each is
 * downloaded and they make one guide together.
 */
object GuideAddresses {
    /** Every address in [raw], in order: split at commas or spaces that start a new http(s) link. */
    fun split(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.trim()
            .split(SEPARATOR)
            .map { it.trim().trimEnd(',').trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    /** A comma or whitespace run that is followed by the start of another web address. */
    private val SEPARATOR = Regex("""[\s,]+(?=(?i:https?)://)""")
}
