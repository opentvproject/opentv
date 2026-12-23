/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import android.content.Context
import androidx.media3.common.MimeTypes
import app.opentv.core.AppSettings
import app.opentv.core.SearchFold
import app.opentv.data.repo.CatalogRepository
import app.opentv.data.repo.TitleIdentity
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** A subtitle file just fetched, and how many more there can be today if that was said. */
data class FetchedSubtitle(val kept: KeptSubtitle, val leftToday: Int?)

/**
 * Subtitle files for the film or episode in the player: the ones kept on this device, and the ones
 * on OpenSubtitles.
 */
class Subtitles internal constructor(
    private val catalog: CatalogRepository,
    private val shelf: SubtitleShelf,
    private val settings: AppSettings,
    private val client: OpenSubtitlesClient?,
    /** Null, like [canSearch] is false, in a copy of the app built without a key for OpenSubtitles. */
    val account: SubtitleAccount?,
) {
    val canSearch: Boolean get() = client != null && account != null

    /** The language to look for, in OpenSubtitles' code: the viewer's choice, or else the app's own. */
    val language: String
        get() = settings.subtitleLanguage.value.takeIf { it in SubtitleLanguages.ALL } ?: SubtitleLanguages.codeFor(Locale.getDefault())

    fun lookIn(language: String) = settings.setSubtitleLanguage(language)

    // ---- Kept on this device ------------------------------------------------------------------

    suspend fun kept(mediaKey: String): List<KeptSubtitle> = shelf.of(mediaKey, nameOf(mediaKey))

    /** Keeps a file the viewer brought along. */
    suspend fun keep(mediaKey: String, content: ByteArray, extension: String, mimeType: String, label: String): KeptSubtitle =
        shelf.keep(mediaKey, nameOf(mediaKey), content, extension, mimeType, label)

    /** Remembers which of the kept ones is on, if any, for the next time the title is watched. */
    suspend fun show(mediaKey: String, file: File?) = shelf.show(mediaKey, file)

    private suspend fun nameOf(mediaKey: String): String =
        catalog.identifyStored(listOf(mediaKey))[mediaKey]?.let { "${it.title}/${it.season ?: ""}/${it.episode ?: ""}" }.orEmpty()

    // ---- On OpenSubtitles ---------------------------------------------------------------------

    /** What a title would be looked for as. Null for something that is neither a film nor an episode. */
    suspend fun title(mediaKey: String): TitleIdentity? = catalog.identifyStored(listOf(mediaKey))[mediaKey]

    /**
     * What there is for a title, the best first.
     *
     * @param otherName what the viewer would rather look for than the provider's name for it.
     * @param framesPerSecond of the picture, if known: subtitles for another speed drift.
     */
    suspend fun search(
        mediaKey: String,
        language: String,
        otherName: String? = null,
        framesPerSecond: Float? = null,
    ): List<OnlineSubtitle> = look(mediaKey, language, otherName, framesPerSecond).subtitles

    /** @property surely false if they were found by name and may belong to something else called the same. */
    private class Found(val subtitles: List<OnlineSubtitle>, val title: TitleIdentity?, val surely: Boolean)

    private suspend fun look(mediaKey: String, language: String, otherName: String?, framesPerSecond: Float?): Found {
        val nothing = Found(emptyList(), null, surely = false)
        // With the provider's own details of the film, which often have its public number in them.
        val title = catalog.identify(mediaKey) ?: return nothing
        val query = SubtitleQuery(language, title.isMovie, season = title.season, episode = title.episode)

        suspend fun ask(query: SubtitleQuery, surely: Boolean): Found? {
            val found = searchAs(query).ifEmpty { return null }
            return Found(ranked(found, settings.subtitlesForHardOfHearing.value, framesPerSecond), title, surely)
        }

        if (otherName != null) return ask(query.copy(name = otherName), surely = false) ?: nothing
        val imdbId = title.imdbId ?: if (title.tmdbId == null) catalog.imdbIdFor(mediaKey, title) else null
        if (imdbId != null || title.tmdbId != null) {
            ask(query.copy(imdbId = imdbId, tmdbId = title.tmdbId), surely = true)?.let { return it }
        }
        // Providers get the number wrong often enough for the name to be worth a try as well.
        val named = query.copy(name = title.title, year = title.year)
        ask(named, surely = false)?.let { return it.sorted(title) }
        if (title.isMovie && title.year != null) ask(named.copy(year = null), surely = false)?.let { return it.sorted(title) }
        return nothing
    }

    private suspend fun searchAs(query: SubtitleQuery): List<OnlineSubtitle> {
        val client = client ?: return emptyList()
        val pass = account?.passInHand()
        return try {
            client.search(query, pass)
        } catch (e: SubtitleException) {
            // Looking is free for everybody. Only a download has to be in somebody's name.
            if (e.problem != SubtitleProblem.TOKEN_REFUSED || pass == null) throw e
            account?.turnedDown(pass)
            client.search(query, null)
        }
    }

    /** Puts what goes by the same name first: a search for "The Kid" also finds "The Karate Kid". */
    private fun Found.sorted(title: TitleIdentity) = Found(subtitles.sortedBy { !it.isFor(title) }, title, surely)

    /** Fetches one, which counts as a download, and has it on for this title from now on. */
    suspend fun fetch(mediaKey: String, subtitle: OnlineSubtitle): FetchedSubtitle {
        val client = client ?: throw SubtitleException(SubtitleProblem.APP_REFUSED)
        val account = account ?: throw SubtitleException(SubtitleProblem.APP_REFUSED)
        // It is counted the moment it is asked for. Somebody who leaves the film meanwhile has it the next time.
        val fetched = withContext(NonCancellable) {
            val ticket = account.asViewer { client.ticket(subtitle.fileId, it) }
            val content = client.file(ticket)
            val kept = try {
                shelf.keep(
                    mediaKey, nameOf(mediaKey), content, "srt", MimeTypes.APPLICATION_SUBRIP,
                    label = labelOf(subtitle),
                    language = subtitle.language,
                    fileId = subtitle.fileId,
                )
            } catch (e: IOException) {
                // No room left on the device, most likely.
                throw SubtitleException(SubtitleProblem.UNEXPECTED)
            }
            FetchedSubtitle(kept, ticket.leftToday)
        }
        currentCoroutineContext().ensureActive()
        return fetched
    }

    /** With the copy it was made for, to tell several apart. */
    private fun labelOf(subtitle: OnlineSubtitle): String {
        val release = subtitle.release.let { if (it.length > LONGEST_RELEASE) it.take(LONGEST_RELEASE).trimEnd() + "…" else it }
        return listOf(SubtitleLanguages.name(subtitle.language), release).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /**
     * Finds and fetches one for a title without asking the viewer. Null if there is none that is
     * sure to fit: a wrong one is worse than none for somebody who didn't choose it.
     *
     * @param stillWanted asked before anything is spent on it.
     */
    suspend fun findByItself(mediaKey: String, framesPerSecond: Float?, stillWanted: () -> Boolean): FetchedSubtitle? {
        val found = look(mediaKey, language, otherName = null, framesPerSecond)
        val best = found.subtitles.firstOrNull {
            !it.machineMade && !it.foreignPartsOnly && (found.surely || it.isFor(found.title!!))
        }
        return best?.takeIf { stillWanted() }?.let { fetch(mediaKey, it) }
    }

    companion object {
        private const val LONGEST_RELEASE = 48

        internal fun of(context: Context, http: OkHttpClient, catalog: CatalogRepository, settings: AppSettings): Subtitles {
            val client = OpenSubtitlesConfig.of(context)?.let { OpenSubtitlesClient(http, it) }
            return Subtitles(
                catalog, SubtitleShelf(File(context.filesDir, "subtitles")), settings, client,
                client?.let { SubtitleAccount(context, it) },
            )
        }
    }
}

/**
 * Best first: made by a person, whole, for a film running at the same speed, with or without sounds
 * described as the viewer likes, and then the ones most others chose.
 */
internal fun ranked(found: List<OnlineSubtitle>, forHardOfHearing: Boolean, framesPerSecond: Float?): List<OnlineSubtitle> =
    found.sortedWith(
        compareBy<OnlineSubtitle> { it.machineMade }
            .thenBy { it.foreignPartsOnly }
            .thenBy { !sameSpeed(it.framesPerSecond, framesPerSecond) }
            .thenBy { it.hardOfHearing != forHardOfHearing }
            .thenByDescending { it.downloads },
    )

/**
 * A film made at 24 pictures a second is shown at 25 where television runs at that rate, and is over
 * 4 % sooner. All the other rates in use come down to the same length. Not knowing counts as the same.
 */
private fun sameSpeed(one: Float?, other: Float?): Boolean {
    fun isFast(rate: Float) = abs(rate - 25f) < 0.3f || abs(rate - 50f) < 0.6f
    return one == null || other == null || one <= 0 || other <= 0 || isFast(one) == isFast(other)
}

/** Whether this is filed under [title]'s own name, and for a film the year as well. */
internal fun OnlineSubtitle.isFor(title: TitleIdentity): Boolean {
    val filed = this.title ?: return false
    if (SearchFold.plain(filed) != SearchFold.plain(title.title)) return false
    // For an episode it is the year of the episode, which may be long after the show began.
    return !title.isMovie || year == null || title.year == null || abs(year - title.year) <= 1
}
