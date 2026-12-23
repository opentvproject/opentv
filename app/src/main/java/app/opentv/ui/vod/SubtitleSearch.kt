/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.data.repo.TitleIdentity
import app.opentv.subtitles.OnlineSubtitle
import app.opentv.subtitles.SubtitleAccount
import app.opentv.subtitles.SubtitleException
import app.opentv.subtitles.SubtitleLanguages
import app.opentv.subtitles.SubtitleProblem
import app.opentv.subtitles.Subtitles
import app.opentv.ui.RemoteTextField
import app.opentv.ui.player.ActionRow
import app.opentv.ui.player.SheetNote
import app.opentv.ui.player.SheetRow
import app.opentv.ui.player.SideSheet
import app.opentv.ui.settings.EntryDialog
import app.opentv.ui.settings.OpenSubtitlesCredit
import app.opentv.ui.settings.SubtitleSignInDialog
import app.opentv.ui.settings.subtitleProblemWords
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Looking for subtitles from the film player: what for, and what came of it. The player keeps this
 * rather than the sheet that shows it, so opening the sheet again shows what was found before.
 */
@Stable
internal class SubtitleSearch(
    private val subtitles: Subtitles,
    val added: AddedSubtitles,
    private val scope: CoroutineScope,
    private val mediaKey: String,
    private val framesPerSecond: () -> Float?,
    /** One was picked and is on. */
    private val onDone: () -> Unit,
) {
    sealed interface Found {
        data object Looking : Found
        data class These(val subtitles: List<OnlineSubtitle>) : Found
        data class Nothing(val why: SubtitleException) : Found
    }

    /** Why the subtitles with this number could not be fetched. */
    class Refused(val fileId: Long, val why: SubtitleException)

    var found by mutableStateOf<Found>(Found.Looking)
        private set
    var language by mutableStateOf(subtitles.language)
        private set
    var title by mutableStateOf<TitleIdentity?>(null)
        private set

    /** What the viewer would rather look for than the provider's name for it. */
    var otherName by mutableStateOf<String?>(null)
        private set

    /** The number of the one being fetched. */
    var fetching by mutableStateOf<Long?>(null)
        private set
    var refused by mutableStateOf<Refused?>(null)
        private set
    var choosingLanguage by mutableStateOf(false)

    private var search: Job? = null

    /** The sheet is being opened. */
    fun open() {
        choosingLanguage = false
        refused = null
        scope.launch { title = subtitles.title(mediaKey) }
        val nothingNew = found is Found.These && language == subtitles.language
        language = subtitles.language
        if (!nothingNew) look()
    }

    fun look() {
        search?.cancel()
        found = Found.Looking
        refused = null
        search = scope.launch {
            found = try {
                Found.These(subtitles.search(mediaKey, language, otherName, framesPerSecond()))
            } catch (e: SubtitleException) {
                Found.Nothing(e)
            }
        }
    }

    fun lookIn(code: String) {
        choosingLanguage = false
        if (code == language) return
        language = code
        subtitles.lookIn(code)
        look()
    }

    fun lookFor(name: String) {
        otherName = name.trim().takeUnless { it.isEmpty() || it == title?.title }
        look()
    }

    fun choose(subtitle: OnlineSubtitle) {
        if (fetching != null) return
        val copy = added.kept.firstOrNull { it.fileId == subtitle.fileId }
        if (copy != null) {
            added.show(copy)
            onDone()
            return
        }
        fetching = subtitle.fileId
        refused = null
        scope.launch {
            try {
                added.fetch(subtitle)
                onDone()
            } catch (e: SubtitleException) {
                refused = Refused(subtitle.fileId, e)
            } finally {
                fetching = null
            }
        }
    }

    /** Somebody signed in, so there may be downloads again. */
    fun signedIn() {
        refused = null
    }

    /** Back from the list of languages to what was found. False if there is nothing to go back to. */
    fun back(): Boolean = choosingLanguage.also { choosingLanguage = false }
}

/** Down the side of the picture: what there is for this title, to pick one from. */
@Composable
internal fun SubtitleSearchSheet(search: SubtitleSearch, account: SubtitleAccount, modifier: Modifier = Modifier) {
    var renaming by remember { mutableStateOf(false) }
    var signingIn by remember { mutableStateOf(false) }

    // Each page starts at its own top, and has the highlight on its own first row.
    key(search.choosingLanguage) {
        if (search.choosingLanguage) {
            LanguagePage(search, modifier)
        } else {
            FoundPage(search, account, onRename = { renaming = true }, onSignIn = { signingIn = true }, modifier)
        }
    }
    if (renaming) {
        OtherNameDialog(
            name = search.otherName ?: search.title?.title.orEmpty(),
            onDone = { renaming = false; search.lookFor(it) },
            onDismiss = { renaming = false },
        )
    }
    if (signingIn) SubtitleSignInDialog(account, onDone = { signingIn = false })
}

@Composable
private fun LanguagePage(search: SubtitleSearch, modifier: Modifier) {
    SideSheet(stringResource(R.string.subs_language), modifier) { first ->
        // The likely ones on top, so that hardly anybody has to go looking through all of them.
        val likely = remember { listOf(search.language, SubtitleLanguages.codeFor(Locale.getDefault()), "en").distinct() }
        val others = remember { (SubtitleLanguages.ALL - likely.toSet()).sortedBy { SubtitleLanguages.name(it) } }
        (likely + others).forEachIndexed { index, code ->
            SubtitleRow(
                SubtitleLanguages.name(code), details = "", selected = code == search.language,
                modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
            ) { search.lookIn(code) }
        }
    }
}

@Composable
private fun FoundPage(
    search: SubtitleSearch,
    account: SubtitleAccount,
    onRename: () -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier,
) {
    val viewer by account.viewer.collectAsState()
    val found = search.found
    val best = remember { FocusRequester() }
    // With a remote, what was found gets the highlight, unless the viewer has gone somewhere since.
    var moved by remember { mutableStateOf(false) }
    LaunchedEffect(found) {
        if (found is SubtitleSearch.Found.Looking) {
            moved = false
        } else {
            // After the sheet has taken the highlight for its first row.
            delay(80)
            if (!moved) runCatching { best.requestFocus() }
        }
    }
    val signedIn = viewer?.mustSignInAgain == false
    val before = remember { signedIn }
    LaunchedEffect(signedIn) {
        if (signedIn == before) return@LaunchedEffect
        // The row that was pressed for it goes, and would take the highlight with it.
        search.signedIn()
        delay(80)
        runCatching { best.requestFocus() }
    }

    SideSheet(
        stringResource(R.string.subs_title),
        modifier.onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) moved = true; false },
    ) { first ->
        OpenSubtitlesCredit(Color.White.copy(alpha = 0.7f), Modifier.padding(horizontal = 4.dp))
        Spacer(Modifier.height(4.dp))
        ActionRow(stringResource(R.string.subs_language), SubtitleLanguages.name(search.language), Modifier.focusRequester(first)) {
            search.choosingLanguage = true
        }
        search.title?.let { title ->
            SubtitleRow(nameOf(title, search.otherName), stringResource(R.string.subs_other_name), selected = false, onClick = onRename)
        }
        Spacer(Modifier.height(4.dp))
        if (viewer?.mustSignInAgain == true) {
            SheetNote(stringResource(R.string.subs_sign_in_again_note))
            ActionRow(stringResource(R.string.subs_sign_in), "", onClick = onSignIn)
        }
        when (found) {
            SubtitleSearch.Found.Looking -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.padding(horizontal = 14.dp).size(20.dp), color = Color.White, strokeWidth = 2.dp)
                SheetNote(stringResource(R.string.subs_looking))
            }
            is SubtitleSearch.Found.Nothing -> {
                SheetNote(subtitleProblemWords(found.why, signedIn))
                ActionRow(stringResource(R.string.common_try_again), "", Modifier.focusRequester(best)) {
                    // This row goes as soon as it is pressed.
                    runCatching { first.requestFocus() }
                    search.look()
                }
            }
            is SubtitleSearch.Found.These -> {
                if (found.subtitles.isEmpty()) {
                    SheetNote(stringResource(R.string.subs_none, SubtitleLanguages.name(search.language)))
                }
                These(search, found.subtitles, best, signedIn, onSignIn)
                if (viewer == null && search.refused == null) {
                    Spacer(Modifier.height(4.dp))
                    SheetNote(stringResource(R.string.subs_sign_in_note))
                    ActionRow(stringResource(R.string.subs_sign_in), "", onClick = onSignIn)
                }
            }
        }
    }
}

@Composable
private fun These(
    search: SubtitleSearch,
    subtitles: List<OnlineSubtitle>,
    best: FocusRequester,
    signedIn: Boolean,
    onSignIn: () -> Unit,
) {
    // Found by name, it may be of another film altogether.
    val title = search.title?.title?.takeIf { search.otherName == null }
    subtitles.take(MOST_SHOWN).forEachIndexed { index, subtitle ->
        key(subtitle.fileId) {
            val copy = search.added.kept.firstOrNull { it.fileId == subtitle.fileId }
            SubtitleRow(
                subtitle.release,
                details = (if (copy != null) stringResource(R.string.subs_on_device) + " · " else "") + detailsOf(subtitle, title),
                selected = copy?.shown == true,
                busy = search.fetching == subtitle.fileId,
                modifier = if (index == 0) Modifier.focusRequester(best) else Modifier,
            ) { search.choose(subtitle) }
            search.refused?.takeIf { it.fileId == subtitle.fileId }?.let { Trouble(it.why, signedIn, onSignIn) }
        }
    }
}

/** Why the row above could not be had. */
@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Trouble(why: SubtitleException, signedIn: Boolean, onSignIn: () -> Unit) {
    val inView = remember { BringIntoViewRequester() }
    LaunchedEffect(why) {
        withFrameNanos { }
        inView.bringIntoView()
    }
    Column(
        Modifier.bringIntoViewRequester(inView).padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            subtitleProblemWords(why, signedIn),
            style = MaterialTheme.typography.bodyLarge,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 14.dp),
        )
        if (!signedIn && why.problem == SubtitleProblem.NO_MORE_TODAY) {
            SubtitleRow(
                stringResource(R.string.subs_sign_in), stringResource(R.string.subs_sign_in_note), selected = false, onClick = onSignIn,
            )
        }
    }
}

@Composable
private fun detailsOf(subtitle: OnlineSubtitle, title: String?): String = buildList {
    if (subtitle.title != null && !subtitle.title.equals(title, ignoreCase = true)) {
        add(subtitle.title + (subtitle.year?.let { " ($it)" } ?: ""))
    }
    if (subtitle.machineMade) add(stringResource(R.string.subs_machine))
    if (subtitle.foreignPartsOnly) add(stringResource(R.string.subs_foreign_parts))
    if (subtitle.hardOfHearing) add(stringResource(R.string.subs_hard_of_hearing))
    add(stringResource(R.string.subs_downloads, NumberFormat.getIntegerInstance().format(subtitle.downloads)))
}.joinToString(" · ")

private fun nameOf(title: TitleIdentity, otherName: String?): String = buildString {
    append(otherName ?: title.title)
    if (title.season != null && title.episode != null) append(" · S").append(title.season).append("E").append(title.episode)
    else if (otherName == null && title.year != null) append(" (").append(title.year).append(")")
}

/** A row with a smaller line under it. */
@Composable
private fun SubtitleRow(
    name: String,
    details: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    SheetRow(onClick, modifier) { content ->
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = content, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (details.isNotEmpty()) {
                Text(details, style = MaterialTheme.typography.bodyMedium, color = content.copy(alpha = 0.75f))
            }
        }
        if (busy || selected) Spacer(Modifier.width(10.dp))
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = content, strokeWidth = 2.dp)
        else if (selected) Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.common_selected), tint = content)
    }
}

/** Providers call films all sorts of things. This is for when that isn't what the rest of the world does. */
@Composable
private fun OtherNameDialog(name: String, onDone: (String) -> Unit, onDismiss: () -> Unit) {
    var typed by remember { mutableStateOf(name) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { first.requestFocus() }
    }
    EntryDialog(stringResource(R.string.subs_other_name), stringResource(R.string.subs_other_name_note), onDismiss) {
        RemoteTextField(
            value = typed,
            onValueChange = { typed = it },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            onSubmit = { onDone(typed) },
            modifier = Modifier.fillMaxWidth().focusRequester(first),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
            Button(onClick = { onDone(typed) }) { Text(stringResource(R.string.subs_search)) }
        }
    }
}

/** More than anybody goes through, and each is a row the sheet has to draw. */
private const val MOST_SHOWN = 40
