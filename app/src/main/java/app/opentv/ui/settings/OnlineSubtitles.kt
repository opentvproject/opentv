/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.subtitles.SubtitleAccount
import app.opentv.subtitles.SubtitleException
import app.opentv.subtitles.SubtitleLanguages
import app.opentv.subtitles.SubtitleProblem
import app.opentv.ui.RemoteTextField
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Subtitles from OpenSubtitles: in which language, whether to get them unasked, and on whose account. */
@Composable
internal fun OnlineSubtitlesSection(settings: AppSettings) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val account = graph.subtitles.account ?: return
    val viewer by account.viewer.collectAsState()
    val byItself by settings.subtitlesByItself.collectAsState()
    val hardOfHearing by settings.subtitlesForHardOfHearing.collectAsState()
    var signingIn by remember { mutableStateOf(false) }

    SettingsSection(stringResource(R.string.subs_settings_title)) {
        Note(stringResource(R.string.subs_settings_note))
        LanguagePicker(settings)
        ToggleRow(
            title = stringResource(R.string.subs_by_itself_title),
            subtitle = stringResource(R.string.subs_by_itself_note),
            checked = byItself,
            onToggle = settings::setSubtitlesByItself,
        )
        ToggleRow(
            title = stringResource(R.string.subs_hearing_title),
            subtitle = stringResource(R.string.subs_hearing_note),
            checked = hardOfHearing,
            onToggle = settings::setSubtitlesForHardOfHearing,
        )
        Spacer(Modifier.height(4.dp))
        val signedIn = viewer?.takeIf { !it.mustSignInAgain }
        Note(
            when {
                signedIn != null -> stringResource(R.string.subs_signed_in_as, signedIn.userName)
                viewer != null -> stringResource(R.string.subs_sign_in_again_note)
                else -> stringResource(R.string.subs_sign_in_note)
            },
        )
        // One button that changes what it says, so that a remote's highlight stays on it.
        OutlinedButton(onClick = { if (signedIn != null) graph.scope.launch { account.signOut() } else signingIn = true }) {
            Text(stringResource(if (signedIn != null) R.string.subs_sign_out else R.string.subs_sign_in))
        }
        OpenSubtitlesCredit(MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(16.dp))
    if (signingIn) SubtitleSignInDialog(account, onDone = { signingIn = false })
}

@Composable
private fun LanguagePicker(settings: AppSettings) {
    val chosen by settings.subtitleLanguage.collectAsState()
    var open by remember { mutableStateOf(false) }
    val own = stringResource(R.string.subs_language_own, SubtitleLanguages.name(SubtitleLanguages.codeFor(Locale.getDefault())))
    val languages = remember { SubtitleLanguages.ALL.map { it to SubtitleLanguages.name(it) }.sortedBy { it.second } }
    Box(Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.subs_language) + ": " + (languages.firstOrNull { it.first == chosen }?.second ?: own), Modifier.weight(1f))
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            (listOf("" to own) + languages).forEach { (code, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { open = false; settings.setSubtitleLanguage(code) })
            }
        }
    }
}

/** On the free plan OpenSubtitles asks for this, with the link, wherever its subtitles are looked for or picked. */
@Composable
internal fun OpenSubtitlesCredit(color: Color, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val mode by remember(context) { AppSettings.get(context).appMode }.collectAsState()
    val browser = LocalUriHandler.current
    // A television hardly ever has a browser, and with a remote it would be one more thing to go past.
    val link = mode != AppSettings.AppMode.TV
    Text(
        stringResource(R.string.subs_credit),
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        textDecoration = if (link) TextDecoration.Underline else null,
        modifier = if (link) {
            modifier.clickable(role = Role.Button) { runCatching { browser.openUri("https://www.opensubtitles.com") } }.padding(vertical = 8.dp)
        } else {
            modifier
        },
    )
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Asks for the user name and password of an OpenSubtitles account. [onDone] also when the viewer thinks better of it. */
@Composable
internal fun SubtitleSignInDialog(account: SubtitleAccount, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var userName by remember { mutableStateOf(account.viewer.value?.userName.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<SubtitleException?>(null) }
    val passwordFirst = remember { userName.isNotEmpty() }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { first.requestFocus() }
    }

    fun signIn() {
        if (busy || userName.isBlank() || password.isEmpty()) return
        busy = true
        problem = null
        scope.launch {
            try {
                account.signIn(userName, password)
                onDone()
            } catch (e: SubtitleException) {
                problem = e
            } finally {
                busy = false
            }
        }
    }

    EntryDialog(stringResource(R.string.subs_sign_in), stringResource(R.string.subs_sign_in_about), onDismiss = onDone) {
        val keyboard = LocalSoftwareKeyboardController.current
        val submit = {
            // What comes of it is said below, where the keyboard is on a phone held sideways.
            keyboard?.hide()
            signIn()
        }
        RemoteTextField(
            value = userName,
            onValueChange = { userName = it },
            singleLine = true,
            label = { Text(stringResource(R.string.recset_field_username)) },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().then(if (passwordFirst) Modifier else Modifier.focusRequester(first)),
        )
        RemoteTextField(
            value = password,
            onValueChange = { password = it },
            singleLine = true,
            label = { Text(stringResource(R.string.recset_field_password)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            onSubmit = submit,
            modifier = Modifier.fillMaxWidth().then(if (passwordFirst) Modifier.focusRequester(first) else Modifier),
        )
        problem?.let {
            // The likeliest mistake: their own site takes either.
            val hint = if (it.problem == SubtitleProblem.WRONG_LOGIN && '@' in userName) " " + stringResource(R.string.subs_problem_login_email) else ""
            Text(
                subtitleProblemWords(it, signedIn = false) + hint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            OutlinedButton(onClick = onDone) { Text(stringResource(R.string.common_cancel)) }
            // Never switched off, which would take the highlight away from under a remote.
            Button(onClick = submit) {
                Text(stringResource(if (busy) R.string.subs_signing_in else R.string.subs_sign_in_button))
            }
        }
    }
}

/** A small window with something to fill in. It scrolls: on a phone on its side the keyboard leaves little room. */
@Composable
internal fun EntryDialog(title: String, note: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .widthIn(max = 480.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            Note(note)
            content()
        }
    }
}

@Composable
internal fun subtitleProblemWords(why: SubtitleException, signedIn: Boolean): String =
    subtitleProblemWords(LocalContext.current, why, signedIn)

/** What went wrong, for the viewer. [signedIn] is whether they have an account of their own already. */
internal fun subtitleProblemWords(context: Context, why: SubtitleException, signedIn: Boolean): String = when (why.problem) {
    SubtitleProblem.UNREACHABLE -> context.getString(R.string.subs_problem_unreachable)
    SubtitleProblem.WRONG_LOGIN -> context.getString(R.string.subs_problem_login)
    SubtitleProblem.TOKEN_REFUSED -> context.getString(R.string.subs_sign_in_again_note)
    SubtitleProblem.NO_MORE_TODAY -> {
        val usedUp = context.getString(if (signedIn) R.string.subs_problem_used_up else R.string.subs_problem_used_up_guest)
        why.resetsAtMillis?.let {
            usedUp + " " + context.getString(R.string.subs_problem_more_from, DateFormat.getTimeFormat(context).format(Date(it)))
        } ?: usedUp
    }
    SubtitleProblem.TOO_MANY_REQUESTS -> context.getString(R.string.subs_problem_too_many)
    SubtitleProblem.APP_REFUSED -> context.getString(R.string.subs_problem_app_refused)
    SubtitleProblem.TROUBLE -> context.getString(R.string.subs_problem_trouble)
    SubtitleProblem.UNUSABLE -> context.getString(R.string.subs_problem_unusable)
    SubtitleProblem.UNEXPECTED -> context.getString(R.string.subs_problem_other)
}
