/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.core.isTelevisionDevice
import app.opentv.pairing.QrCodes
import app.opentv.trakt.TraktProblem
import app.opentv.trakt.TraktResult
import app.opentv.trakt.TraktSignInState
import app.opentv.trakt.TraktStatus
import app.opentv.ui.OnOffSwitch
import app.opentv.ui.ScreenHeader
import app.opentv.ui.formatDuration
import app.opentv.ui.isCompactWidth
import kotlinx.coroutines.delay

/** Settings → Trakt: signing in with a code, what goes which way, and how the last sync went. */
@Composable
fun TraktScreen(onBack: () -> Unit, viewModel: TraktViewModel = viewModel()) {
    val page by viewModel.page.collectAsState()

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        // Up here because a remote can only scroll to things that can be pressed, and this has to be seen.
        ScreenHeader(stringResource(R.string.trakt_title), subtitle = stringResource(R.string.trakt_not_endorsed)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }
        Spacer(Modifier.height(20.dp))
        page?.let { (status, signIn, profileName) ->
            // What had the focus goes when one of these takes the place of another. This gives it to the next.
            val first = remember { FocusRequester() }
            LaunchedEffect(signIn == null, signIn.isOver(), status?.mustSignInAgain) { runCatching { first.requestFocus() } }
            Column(
                Modifier.verticalScroll(rememberScrollState()).widthIn(max = 760.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when {
                    signIn != null -> SigningIn(signIn, first, onAgain = viewModel::signIn, onCancel = viewModel::cancelSignIn)
                    status == null -> SignedOut(profileName, first, onSignIn = viewModel::signIn)
                    else -> SignedIn(status, profileName, first, viewModel)
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun SignedOut(profileName: String?, first: FocusRequester, onSignIn: () -> Unit) {
    Text(stringResource(R.string.trakt_about), style = MaterialTheme.typography.bodyLarge)
    if (profileName != null) Note(stringResource(R.string.trakt_profile, profileName))
    Button(onClick = onSignIn, modifier = Modifier.focusRequester(first)) { Text(stringResource(R.string.trakt_sign_in)) }
}

// ---- Signing in -------------------------------------------------------------------------------

/** Whether it has ended without the viewer being signed in. */
private fun TraktSignInState?.isOver() =
    this is TraktSignInState.Failed || this == TraktSignInState.Denied || this == TraktSignInState.GaveUp

@Composable
private fun SigningIn(state: TraktSignInState, first: FocusRequester, onAgain: () -> Unit, onCancel: () -> Unit) {
    when (state) {
        is TraktSignInState.ShowCode -> Code(state)
        is TraktSignInState.Failed -> Text(problemWords(state.problem, state.code), style = MaterialTheme.typography.bodyLarge)
        TraktSignInState.Denied -> Text(stringResource(R.string.trakt_denied), style = MaterialTheme.typography.bodyLarge)
        TraktSignInState.GaveUp -> Text(stringResource(R.string.trakt_gave_up), style = MaterialTheme.typography.bodyLarge)
        TraktSignInState.AskingForCode, TraktSignInState.SignedIn -> Text(stringResource(R.string.trakt_asking), style = MaterialTheme.typography.bodyLarge)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.isOver()) {
            Button(onClick = onAgain, modifier = Modifier.focusRequester(first)) { Text(stringResource(R.string.common_try_again)) }
            OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
        } else {
            OutlinedButton(onClick = onCancel, modifier = Modifier.focusRequester(first)) { Text(stringResource(R.string.common_cancel)) }
        }
    }
}

@Composable
private fun Code(state: TraktSignInState.ShowCode) {
    val context = LocalContext.current
    val isTelevision = remember { context.isTelevisionDevice() }
    // A phone can't scan its own screen.
    val qr = if (isCompactWidth()) null else remember(state.link) { QrCodes.render(state.link, 600) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        if (qr != null) {
            Image(
                bitmap = qr.asImageBitmap(),
                contentDescription = stringResource(R.string.trakt_code_qr),
                modifier = Modifier
                    .size(240.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White)
                    .padding(12.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.trakt_code_address), style = MaterialTheme.typography.bodyLarge)
            Text(state.address.substringAfter("://"), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.trakt_code_enter), style = MaterialTheme.typography.bodyLarge)
            Text(
                state.code,
                style = MaterialTheme.typography.displaySmall,
                // Read from across a room. Large already, so it stays on one line whatever size of text the viewer likes.
                fontSize = with(LocalDensity.current) { (if (qr == null) 38.dp else 48.dp).toSp() },
                letterSpacing = 0.15.em,
                maxLines = 1,
                color = MaterialTheme.colorScheme.primary,
            )
            if (qr != null) Note(stringResource(R.string.trakt_code_scan))
            TimeLeft(state.endsAtElapsedMillis)
            if (!isTelevision) {
                Button(onClick = { context.open(state) }) { Text(stringResource(R.string.trakt_code_open)) }
            }
        }
    }
}

private fun Context.open(state: TraktSignInState.ShowCode) {
    val page = Intent(Intent.ACTION_VIEW, Uri.parse(state.link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(page) }.onFailure {
        val address = state.address.substringAfter("://")
        Toast.makeText(this, getString(R.string.trakt_code_no_browser, address), Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun TimeLeft(endsAtElapsedMillis: Long) {
    var left by remember(endsAtElapsedMillis) { mutableLongStateOf(endsAtElapsedMillis - SystemClock.elapsedRealtime()) }
    LaunchedEffect(endsAtElapsedMillis) {
        while (left > 0) {
            delay(1_000)
            left = endsAtElapsedMillis - SystemClock.elapsedRealtime()
        }
    }
    Note(stringResource(R.string.trakt_code_time_left, formatDuration(left)))
}

// ---- Signed in --------------------------------------------------------------------------------

@Composable
private fun SignedIn(status: TraktStatus, profileName: String?, first: FocusRequester, viewModel: TraktViewModel) {
    Column {
        if (status.mustSignInAgain) {
            Text(stringResource(R.string.trakt_problem_sign_in_again), style = MaterialTheme.typography.bodyLarge)
        } else {
            Text(
                status.userName?.let { stringResource(R.string.trakt_signed_in_as, it) } ?: stringResource(R.string.trakt_signed_in),
                style = MaterialTheme.typography.titleLarge,
            )
        }
        if (profileName != null) Note(stringResource(R.string.trakt_profile, profileName))
    }
    if (status.mustSignInAgain) {
        Button(onClick = viewModel::signIn, modifier = Modifier.focusRequester(first)) {
            Text(stringResource(R.string.trakt_sign_in_again))
        }
    } else {
        SwitchRow(
            stringResource(R.string.trakt_send), stringResource(R.string.trakt_send_note),
            status.send, viewModel::setSend, Modifier.focusRequester(first),
        )
        SwitchRow(
            stringResource(R.string.trakt_bring_in), stringResource(R.string.trakt_bring_in_note),
            status.bringIn, viewModel::setBringIn,
        )
        ButtonWithNote(if (status.syncing) stringResource(R.string.trakt_syncing) else lastResult(status.last)) {
            // With both switched off there is nothing for it to do.
            Button(onClick = viewModel::syncNow, enabled = status.send || status.bringIn) {
                Text(stringResource(R.string.trakt_sync_now))
            }
        }
    }
    ButtonWithNote(stringResource(R.string.trakt_sign_out_note)) {
        OutlinedButton(onClick = viewModel::signOut) { Text(stringResource(R.string.trakt_sign_out)) }
    }
}

/** The note goes beside the button if there is room for it, and below if not. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ButtonWithNote(note: String, button: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        button()
        Box(Modifier.align(Alignment.CenterVertically)) { Note(note) }
    }
}

/** One stop for the remote: OK anywhere on it flips the switch. */
@Composable
private fun SwitchRow(title: String, note: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val onFocus = MaterialTheme.colorScheme.onPrimaryContainer
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(if (focused) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .border(2.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Transparent, shape)
            // Without the usual glow, which would wash out the words.
            .toggleable(checked, remember { MutableInteractionSource() }, indication = null, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (focused) onFocus else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                note,
                style = MaterialTheme.typography.bodyMedium,
                color = if (focused) onFocus else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(16.dp))
        OnOffSwitch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun lastResult(last: TraktResult?): String = when {
    last == null -> stringResource(R.string.trakt_sync_never)
    last.problem != null -> stringResource(R.string.trakt_sync_failed, ago(last.atMillis)).oneStop() + " " + problemWords(last.problem, last.code)
    last.sent == 0 && last.broughtIn == 0 -> stringResource(R.string.trakt_sync_nothing_new, ago(last.atMillis)).oneStop()
    else -> stringResource(R.string.trakt_sync_result, ago(last.atMillis), last.sent, last.broughtIn).oneStop()
}

/** Dates end with a full stop in some languages ("20 дек."), and then the sentence needs none of its own. */
private fun String.oneStop() = replace("..", ".")

@Composable
private fun problemWords(problem: TraktProblem, code: Int?): String = when (problem) {
    TraktProblem.UNREACHABLE -> stringResource(R.string.trakt_problem_unreachable)
    TraktProblem.SIGN_IN_AGAIN -> stringResource(R.string.trakt_problem_sign_in_again)
    TraktProblem.TOO_MANY_REQUESTS -> stringResource(R.string.trakt_problem_too_many)
    TraktProblem.ACCOUNT_FULL -> stringResource(R.string.trakt_problem_account_full)
    TraktProblem.ACCOUNT_LOCKED -> stringResource(R.string.trakt_problem_account_locked)
    TraktProblem.APP_REFUSED -> stringResource(R.string.trakt_problem_app_refused, code ?: 0)
    TraktProblem.TROUBLE -> stringResource(R.string.trakt_problem_trouble, code ?: 0)
    TraktProblem.UNEXPECTED ->
        if (code == null) stringResource(R.string.trakt_problem_other) else stringResource(R.string.trakt_problem_unexpected, code)
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
