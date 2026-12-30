/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.diagnostics.CrashNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class StartNotice { ENDED, LITE_MODE }

/**
 * What the app has to tell when it opens, one thing at a time: that it ended unexpectedly the last time, or
 * that this device went into Lite mode by itself and why its guide looks different. Any other window that comes
 * up by itself goes into [next] and waits for this one: on top of it, it would get the press that was meant for it.
 */
@Composable
fun StartNotices(settings: AppSettings, onShowNote: () -> Unit, next: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    var notice by rememberSaveable { mutableStateOf<StartNotice?>(null) }
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val ended = withContext(Dispatchers.IO) {
            val notes = CrashNotes.of(context)
            runCatching { notes.askAndroid(context) }
            notes.shouldTell(System.currentTimeMillis())
        }
        if (ended) {
            notice = StartNotice.ENDED
        } else if (settings.liteModeUntold) {
            settings.liteModeUntold = false
            notice = StartNotice.LITE_MODE
        }
        asked = true
    }
    when (notice) {
        StartNotice.ENDED -> Notice(
            title = stringResource(R.string.crash_notice_title),
            body = stringResource(R.string.crash_notice_body),
            main = stringResource(R.string.crash_notice_show),
            onMain = {
                notice = null
                onShowNote()
            },
            other = stringResource(R.string.epg_suggestion_dismiss),
            onOther = { notice = null },
            onClose = { notice = null },
        )
        StartNotice.LITE_MODE -> Notice(
            title = stringResource(R.string.lite_mode_notice_title),
            body = stringResource(R.string.lite_mode_notice_body, stringResource(R.string.settings_display_title)),
            main = stringResource(R.string.mv_phone_notice_ok),
            onMain = { notice = null },
            other = stringResource(R.string.lite_mode_notice_off),
            onOther = {
                settings.setLiteMode(false)
                notice = null
            },
            onClose = { notice = null },
        )
        null -> if (asked) next()
    }
}

@Composable
private fun Notice(
    title: String,
    body: String,
    main: String,
    onMain: () -> Unit,
    other: String,
    onOther: () -> Unit,
    onClose: () -> Unit,
) {
    val first = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(body) } },
        confirmButton = {
            TextButton(onClick = onMain, modifier = Modifier.focusRequester(first)) { Text(main) }
            LaunchedEffect(Unit) { first.requestFocus() }
        },
        dismissButton = { TextButton(onClick = onOther) { Text(other) } },
    )
}
