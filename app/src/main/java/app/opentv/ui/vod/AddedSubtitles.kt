/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import app.opentv.R
import app.opentv.data.repo.Addons
import app.opentv.player.ExternalSubtitle
import app.opentv.player.isExternalSubtitle
import app.opentv.subtitles.KeptSubtitle
import app.opentv.subtitles.OnlineSubtitle
import app.opentv.subtitles.SubtitleException
import app.opentv.subtitles.SubtitleLanguages
import app.opentv.subtitles.SubtitleProblem
import app.opentv.subtitles.Subtitles
import app.opentv.ui.settings.subtitleProblemWords
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The subtitle files added to the title in the film player: kept from before, brought along by the
 * viewer, or found online. It knows which of them is on, for when the title has to be started again.
 */
@Stable
internal class AddedSubtitles(
    private val context: Context,
    private val subtitles: Subtitles,
    private val scope: CoroutineScope,
    private val mediaKey: String,
    /** Has the player show a file, or one of the title's own tracks. */
    private val showFile: (ExternalSubtitle) -> Unit,
    private val showTrack: (Tracks.Group, Int) -> Unit,
) {
    /** What this device has for the title, the latest first. */
    var kept by mutableStateOf(emptyList<KeptSubtitle>())
        private set

    /** The one the player is to have among its tracks. */
    var loaded by mutableStateOf<ExternalSubtitle?>(null)
        private set

    /** The viewer has said what they want, so nothing is switched on for them any more. */
    private var chosen = false

    /** Once a title, however often the player has to start it again: every look can cost a download. */
    private var lookedByItself = false

    /** Whether there are subtitles to be found online for this. A recording has no name anyone else knows it by. */
    val canSearch = subtitles.canSearch &&
        (mediaKey.startsWith("movie:") || mediaKey.startsWith("ep:") || (Addons.isKey(mediaKey) && !Addons.isLive(mediaKey)))

    /** To be done before the title starts: the file that was on the last time is on again. */
    suspend fun restore() {
        kept = subtitles.kept(mediaKey)
        loaded = kept.firstOrNull { it.shown }?.forPlayer()
    }

    /** The viewer picked a file kept on this device. */
    fun show(subtitle: KeptSubtitle) {
        show(subtitle.forPlayer())
        scope.launch { nowOn(subtitle.file) }
    }

    fun show(file: ExternalSubtitle) {
        chosen = true
        loaded = file
        showFile(file)
    }

    /** What this device has for the title that the player hasn't been given. */
    val others: List<KeptSubtitle> get() = kept.filter { Uri.fromFile(it.file) != loaded?.uri }

    /** The one the player has was picked from its tracks. */
    fun backOn() {
        chosen = true
        loaded = loaded?.copy(shown = true)
        val file = kept.firstOrNull { Uri.fromFile(it.file) == loaded?.uri }?.file ?: return
        scope.launch { nowOn(file) }
    }

    /** The viewer switched subtitles off, or picked one of the title's own. */
    fun passOver() {
        chosen = true
        loaded = loaded?.copy(shown = false)
        scope.launch { nowOn(null) }
    }

    /** One after the other: the one that was picked last is to stay on, however quickly it went. */
    private val picks = Mutex()

    private suspend fun nowOn(file: File?) = picks.withLock {
        subtitles.show(mediaKey, file)
        kept = subtitles.kept(mediaKey)
    }

    /** Puts a file from this device on, and keeps a copy of it for the next time. */
    fun add(uri: Uri, name: String?, mimeType: String) {
        val label = name?.substringBeforeLast('.')?.trim()?.ifEmpty { null } ?: context.getString(R.string.player_subtitles)
        val extension = name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)?.filter { it.isLetterOrDigit() }?.take(4)
        scope.launch {
            val copy = withContext(Dispatchers.IO) { read(uri) }?.let { content ->
                try {
                    subtitles.keep(mediaKey, content, extension?.ifEmpty { null } ?: "sub", mimeType, label)
                } catch (e: IOException) {
                    null
                }
            }
            if (copy != null) show(copy) else show(ExternalSubtitle(uri, mimeType, label))
        }
    }

    /** Null if it can't be read, or is too large to be subtitles. */
    private fun read(uri: Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val content = ByteArray(MAX_FILE_BYTES + 1)
            var length = 0
            while (length < content.size) {
                val more = input.read(content, length, content.size - length)
                if (more < 0) break
                length += more
            }
            content.copyOf(length).takeIf { length in 1..MAX_FILE_BYTES }
        }
    }.getOrNull()

    /** Fetches one from OpenSubtitles and puts it on. */
    suspend fun fetch(subtitle: OnlineSubtitle) {
        val fetched = subtitles.fetch(mediaKey, subtitle)
        show(fetched.kept)
        tell(fetched.leftToday?.let { context.getString(R.string.subs_added_left, it) } ?: context.getString(R.string.subs_added))
    }

    /**
     * For a viewer who always wants subtitles: switches on the title's own in their language, or else
     * the best match to be found online. To be done whenever it is known what the title has.
     */
    fun switchOn(tracks: Tracks) {
        // Something kept that isn't on has been switched off here before.
        if (lookedByItself || !canSearch || chosen || kept.isNotEmpty()) return
        lookedByItself = true
        val own = tracks.ownSubtitles(subtitles.language)
        if (own != null) showTrack(own.first, own.second) else scope.launch { findByItself(tracks) }
    }

    private suspend fun findByItself(tracks: Tracks) {
        val language = subtitles.language
        try {
            val found = subtitles.findByItself(mediaKey, tracks.framesPerSecond(), stillWanted = { !chosen })
            when {
                chosen -> Unit
                found == null -> tell(context.getString(R.string.subs_none_by_itself, SubtitleLanguages.name(language)))
                else -> {
                    show(found.kept)
                    tell(context.getString(R.string.subs_found_by_itself))
                }
            }
        } catch (e: SubtitleException) {
            // Somebody who counts on them should know why there are none. The rest passes by itself.
            if (e.problem == SubtitleProblem.NO_MORE_TODAY) {
                tell(subtitleProblemWords(context, e, signedIn = subtitles.account?.viewer?.value != null))
            }
            // The title has probably stopped too, and starts again once the connection is back.
            if (e.problem == SubtitleProblem.UNREACHABLE) lookedByItself = false
        }
    }

    private fun tell(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    private fun KeptSubtitle.forPlayer() =
        ExternalSubtitle(Uri.fromFile(file), mimeType, label, language?.let(SubtitleLanguages::tag))

    private companion object {
        const val MAX_FILE_BYTES = 5 * 1024 * 1024
    }
}

/** The title's own subtitles in [language] (OpenSubtitles' code). Ones for the foreign parts alone don't count. */
@OptIn(UnstableApi::class)
internal fun Tracks.ownSubtitles(language: String): Pair<Tracks.Group, Int>? {
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_TEXT || group.isExternalSubtitle()) continue
        for (index in 0 until group.length) {
            val format = group.getTrackFormat(index)
            val forced = format.selectionFlags and C.SELECTION_FLAG_FORCED != 0
            if (!forced && group.isTrackSupported(index) && SubtitleLanguages.sameLanguage(format.language, language)) return group to index
        }
    }
    return null
}

/** How many pictures a second the title has, if it says so. */
internal fun Tracks.framesPerSecond(): Float? {
    val group = groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected } ?: return null
    return (0 until group.length).firstOrNull { group.isTrackSelected(it) }?.let { group.getTrackFormat(it).frameRate }?.takeIf { it > 0 }
}
