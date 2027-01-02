/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.parser

import app.opentv.data.model.SourceKind
import app.opentv.data.repo.SourceRepository
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The server field of a provider's login, which may hold several addresses (#303).
 *
 * Some providers name more than one server for the same login, in case one is down. People paste them as they
 * find them: on a line each, in a row with spaces or commas between them, numbered, or with nothing between them.
 */
object ServerAddresses {
    /**
     * Every server in [raw], in order. A single address is taken as it is, however odd it looks, so that whoever
     * mistyped it is told about that.
     */
    fun split(raw: String): List<String> {
        val parts = raw.replace(ADDRESS_START, " $0").split(SEPARATOR).filter { it.isNotEmpty() }
        if (parts.size < 2) return listOf(tidy(raw))
        // With other words around them, only what is marked as one is taken for an address. It may be a whole letter
        // from the provider, and what looks like a server in there could be the password.
        val servers = if (parts.all(::isServer)) parts else parts.filter { "://" in it && isServer(it) }
        return servers.map(::tidy).distinct().ifEmpty { listOf(tidy(raw)) }
    }

    /** [typed] with [pasted] after it: as another address if both are one, or else as the rest of what was begun. */
    fun joined(typed: String, pasted: String): String {
        val more = oneLine(pasted)
        val another = isServer(typed.trim().substringAfterLast(' ')) && isServer(more.trim().substringBefore(' '))
        return if (another) "${typed.trimEnd()} ${more.trim()}" else typed + more
    }

    /** A box for typing in has one line. What was on several goes side by side. */
    fun oneLine(text: String): String = text.replace(LINE_END, " ")

    private fun tidy(address: String) = SourceRepository.normaliseUrl(address, SourceKind.XTREAM)

    private fun isServer(part: String): Boolean = ("://" in part || HOST.matches(part)) && tidy(part).toHttpUrlOrNull() != null

    private val ADDRESS_START = Regex("""(?i)https?://""")

    /** Arabic, Persian, Chinese and Japanese keyboards have commas and semicolons of their own. */
    private val SEPARATOR = Regex("""[\s\p{Z},;|،؛，、；]+""")
    private val LINE_END = Regex("""\s*[\r\n]+\s*""")

    /** `example.com`, `example.com:8080/iptv`, `192.168.1.5`, `nas:8080`. */
    private val HOST = Regex("""[\p{L}\p{N}_-]+(\.[\p{L}\p{N}_-]+)*(\.[\p{L}\p{N}-]{2,}|\.\d+|:\d+)(:\d+)?(/.*)?""")
}
