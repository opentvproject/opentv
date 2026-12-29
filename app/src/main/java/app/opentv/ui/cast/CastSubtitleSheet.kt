/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.cast

import android.net.Uri
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Tracks
import app.opentv.R
import app.opentv.cast.CastManager
import app.opentv.cast.CastState
import app.opentv.cast.CastSubtitle
import app.opentv.cast.CastSubtitles
import app.opentv.cast.CastTrack
import app.opentv.core.ServiceLocator
import app.opentv.player.ExternalSubtitle
import app.opentv.player.PlayerController
import app.opentv.player.PlayerTuning
import app.opentv.player.isExternalSubtitle
import app.opentv.subtitles.KeptSubtitle
import app.opentv.subtitles.SubtitleLanguages
import app.opentv.ui.player.ActionRow
import app.opentv.ui.player.CheckRow
import app.opentv.ui.player.SheetNote
import app.opentv.ui.player.SideSheet
import app.opentv.ui.player.SubtitleLookRows
import app.opentv.ui.player.ValueRow
import app.opentv.ui.player.secondsLabel
import app.opentv.ui.vod.AddedSubtitles

/** What is open at the side of [CastOverlay]. The page below has to know: going back closes that first. */
@Stable
internal class CastSheet {
    enum class Page { SUBTITLES, TUNING }

    var page by mutableStateOf<Page?>(null)

    /** False if there was nothing to close. */
    fun close(): Boolean = (page != null).also { page = null }
}

/**
 * The subtitles of a film for as long as it is on a television. They are chosen there as they are here:
 * what is added is kept with the film, and what is on when it comes back to the phone is on there too.
 */
@Stable
internal class SubtitlesAway(
    private val manager: CastManager,
    private val controller: PlayerController,
    private val added: AddedSubtitles,
    private val onFind: () -> Unit,
    /** Asks for a file from this device. */
    val onAddFile: () -> Unit,
) {
    /** Null if there are none to be found online for this. */
    val find: (() -> Unit)? get() = onFind.takeIf { added.canSearch }

    /** The film has subtitles of its own, and the phone can show them. */
    var hasOwn = false
        private set

    /** One of the title's own that was picked meanwhile. */
    private class Own(val label: String?, val language: String?)
    private var picked: Own? = null

    /** What there is, and which is on, as the film goes. */
    fun going(): Pair<CastSubtitles, CastSubtitle?> {
        picked = null
        val own = controller.tracks.value.groups.filter { it.type == C.TRACK_TYPE_TEXT && !it.isExternalSubtitle() }
        hasOwn = own.isNotEmpty()
        val files = (listOfNotNull(added.loaded?.forCast()) + added.kept.map { it.forCast() }).distinctBy { it.address }
        val on = added.loaded?.takeIf { it.shown }?.forCast()
        val ownOn = own.firstNotNullOfOrNull { group -> (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat) }
        return CastSubtitles(files, on, controller.subtitleDelayMillis.value) to
            // Which of the server's files that is is known by its name.
            ownOn?.takeIf { on == null }?.let { CastSubtitle("", "", it.label, it.language) }
    }

    fun off() {
        picked = null
        manager.showSubtitle(null)
        controller.disableText()
        added.passOver()
    }

    fun show(file: CastSubtitle) {
        picked = null
        val kept = added.kept.firstOrNull { it.forCast().address == file.address }
        when {
            // Takes it to the television by itself.
            kept != null -> added.show(kept)
            added.loaded?.forCast()?.address == file.address -> {
                added.backOn()
                manager.showSubtitle(file)
            }
            else -> {
                picked = Own(file.label, file.language)
                added.passOver()
                manager.showSubtitle(file)
            }
        }
    }

    fun show(track: CastTrack) {
        picked = Own(track.label, track.language)
        added.passOver()
        manager.showSubtitle(track)
    }

    /** The film plays here again. */
    fun back() = controller.setSubtitleDelay(manager.subtitles.value.delayMillis)

    /** What the film has of its own is known now, here. */
    fun known(tracks: Tracks) {
        val wanted = picked ?: return
        if (tracks.groups.isEmpty()) return
        picked = null
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT || group.isExternalSubtitle()) continue
            val index = (0 until group.length).firstOrNull {
                val format = group.getTrackFormat(it)
                group.isTrackSupported(it) && (format.label == wanted.label || wanted.label == null) && (format.language == wanted.language || wanted.language == null)
            } ?: continue
            return controller.selectTrack(group, index)
        }
    }
}

internal fun ExternalSubtitle.forCast() = CastSubtitle(uri.toString(), mimeType, label, language)
private fun KeptSubtitle.forCast() = CastSubtitle(Uri.fromFile(file).toString(), mimeType, label, language?.let(SubtitleLanguages::tag))

/** The subtitles there are for what is on the television, and what can be done about them. */
@Composable
internal fun CastSubtitleSheet(state: CastState.Casting, sheet: CastSheet, film: SubtitlesAway?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val manager = graph.castManager
    val files by manager.subtitles.collectAsState()
    val own = state.status.ownTexts
    val ownOn = own.firstOrNull { it.number in state.status.tracksOn }?.takeIf { files.on == null }
    // A television with DLNA draws them its own way, and doesn't take any wishes.
    val looks = state.device.dlna == null
    when (sheet.page) {
        null -> Unit
        CastSheet.Page.SUBTITLES -> SideSheet(stringResource(R.string.player_subtitles), modifier.testTag("cast-subtitle-sheet")) { first ->
            fun pick(what: () -> Unit) {
                what()
                sheet.close()
            }
            CheckRow(
                stringResource(R.string.player_subtitles_off), checked = files.on == null && ownOn == null,
                onToggle = { pick { if (film != null) film.off() else manager.showSubtitle(null) } }, modifier = Modifier.focusRequester(first),
            )
            if (film != null) {
                film.find?.let { find -> ActionRow(stringResource(R.string.subs_menu), "") { pick(find) } }
                ActionRow(stringResource(R.string.player_add_external_subtitle), "") { pick(film.onAddFile) }
            }
            if (film != null || looks) ActionRow(stringResource(R.string.tune_subtitles_title), "") { sheet.page = CastSheet.Page.TUNING }
            own.forEachIndexed { index, track ->
                CheckRow(nameOf(track.label, track.language, index), checked = track == ownOn, onToggle = { pick { if (film != null) film.show(track) else manager.showSubtitle(track) } })
            }
            files.files.forEachIndexed { index, file ->
                CheckRow(nameOf(file.label, file.language, own.size + index), checked = file == files.on, onToggle = { pick { film?.show(file) } })
            }
            if (film?.hasOwn == true && own.isEmpty()) SheetNote(stringResource(R.string.cast_subtitles_inside))
        }
        CastSheet.Page.TUNING -> SideSheet(stringResource(R.string.tune_subtitles_title), modifier) { first ->
            // Those that come with the stream are shown when the stream says.
            if (film != null && ownOn == null) {
                ValueRow(
                    label = stringResource(R.string.tune_subtitle_timing),
                    value = secondsLabel(files.delayMillis),
                    onStep = {
                        manager.delaySubtitles(
                            PlayerTuning.stepped(files.delayMillis, it, PlayerTuning.SUBTITLE_STEP_MILLIS, PlayerTuning.SUBTITLE_LIMIT_MILLIS),
                        )
                    },
                    modifier = Modifier.focusRequester(first),
                )
                SheetNote(stringResource(R.string.tune_subtitle_timing_note))
                Spacer(Modifier.height(4.dp))
            }
            // Nor can a Chromecast be told how high to put them.
            if (looks) SubtitleLookRows(graph.settings, hasHeight = false)
        }
    }
}

@Composable
private fun nameOf(label: String?, language: String?, index: Int): String =
    label?.ifBlank { null } ?: language?.takeIf { it.isNotBlank() && it != "und" }?.let { tag ->
        java.util.Locale.forLanguageTag(tag).displayLanguage.ifBlank { tag }
    } ?: "${stringResource(R.string.player_subtitles)} ${index + 1}"
