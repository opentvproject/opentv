/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.opentv.R
import app.opentv.core.PipState
import app.opentv.core.ServiceLocator
import app.opentv.player.VideoStarting
import app.opentv.ui.onlyFreshPresses

/** Length of the parental PIN: the same four digits Settings → Parental controls asks for. */
internal const val PIN_LENGTH = 4

/**
 * A four-digit PIN pad (issue #126): on-screen keys for touch and the d-pad, and a remote's own
 * number keys typed straight in. The digits are shown as dots. Four digits submit by themselves;
 * [onSubmit] says whether they were right, and a wrong PIN clears the pad and says so.
 */
@Composable
internal fun PinPad(
    title: String,
    subtitle: String?,
    onSubmit: (String) -> Boolean,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    fun type(d: Char) {
        if (pin.length >= PIN_LENGTH) return
        wrong = false
        pin += d
        if (pin.length == PIN_LENGTH) {
            val entered = pin
            pin = ""
            if (!onSubmit(entered)) wrong = true
        }
    }

    Column(
        modifier
            .widthIn(max = 360.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(alpha = 0.88f))
            .padding(20.dp)
            .onlyFreshPresses()
            .onPreviewKeyEvent { e ->
                val digit = pinDigit(e.key)
                if (digit != null) {
                    if (e.type == KeyEventType.KeyDown) type(digit)
                    true
                } else {
                    false
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.Lock, contentDescription = null, tint = Color.White)
        Spacer(Modifier.height(8.dp))
        Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (subtitle != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                subtitle,
                color = Color.White.copy(alpha = 0.75f),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            (0 until PIN_LENGTH).joinToString("  ") { if (it < pin.length) "●" else "○" },
            color = Color.White,
            style = MaterialTheme.typography.headlineSmall,
        )
        if (wrong) {
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.parental_wrong_pin), color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(12.dp))
        for (row in listOf("123", "456", "789")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in row) {
                    PadKey(c.toString(), if (c == '1') Modifier.focusRequester(first) else Modifier) { type(c) }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PadKey("⌫") { pin = pin.dropLast(1); wrong = false }
            PadKey("0") { type('0') }
            PadKey("✕") { onCancel() }
        }
    }
}

/**
 * Choosing a new PIN: once, then again to confirm. [onSet] gets the PIN once both agree; a
 * mismatch starts over and says so.
 */
@Composable
internal fun SetPinDialog(intro: String, onSet: (String) -> Unit, onCancel: () -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var mismatch by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onCancel) {
        val chosen = first
        // Keyed on the step so the pad (and its focus) starts fresh for the confirmation.
        androidx.compose.runtime.key(chosen == null) {
            if (chosen == null) {
                PinPad(
                    title = stringResource(R.string.parental_pin_set),
                    subtitle = if (mismatch) stringResource(R.string.parental_pin_mismatch) else intro,
                    onSubmit = { first = it; mismatch = false; true },
                    onCancel = onCancel,
                )
            } else {
                PinPad(
                    title = stringResource(R.string.parental_pin_confirm),
                    subtitle = null,
                    onSubmit = { again ->
                        if (again == chosen) onSet(again) else { first = null; mismatch = true }
                        true
                    },
                    onCancel = onCancel,
                )
            }
        }
    }
}

/** Asks for the current PIN. [onSubmit] returns whether it was right. */
@Composable
internal fun EnterPinDialog(title: String, subtitle: String?, onSubmit: (String) -> Boolean, onCancel: () -> Unit) {
    Dialog(onDismissRequest = onCancel) {
        PinPad(title = title, subtitle = subtitle, onSubmit = onSubmit, onCancel = onCancel)
    }
}

/**
 * [content], once the PIN has been given. Until then nothing of it is there, so nothing plays. It is for this
 * once: whoever comes back to the page is asked again, as for a locked channel after another one.
 *
 * @param lock what the viewer is told. Empty if nobody has to give the PIN.
 * @param key of what the page shows. If something else takes its place, that is asked for anew.
 */
@Composable
internal fun PinFirst(lock: String, key: String, onCancel: () -> Unit, content: @Composable () -> Unit) {
    var open by remember(key) { mutableStateOf(lock.isEmpty()) }
    if (open) {
        content()
        return
    }
    val graph = ServiceLocator.get(LocalContext.current)
    LaunchedEffect(key) {
        // What was on until now goes all the same. It was left so that a recording has the account's one
        // stream to itself, and the question may wait there all night.
        graph.stopLiveVideo()
        VideoStarting.announce()
    }
    var asks by remember(key) { mutableStateOf(true) }
    Box(Modifier.fillMaxSize().background(Color.Black))
    if (asks && !PipState.inPip.collectAsState().value) {
        val enter = stringResource(R.string.parental_enter_pin)
        EnterPinDialog(
            title = lock,
            subtitle = enter.takeIf { it != lock },
            onSubmit = { pin -> graph.settings.verifyPin(pin).also { if (it) open = true } },
            onCancel = {
                // Not while the page fades away: it would take another press meant for the page below.
                asks = false
                onCancel()
            },
        )
    }
}

/** A remote's number key (or a keyboard's), as its digit. */
internal fun pinDigit(key: Key): Char? = when (key) {
    Key.Zero, Key.NumPad0 -> '0'
    Key.One, Key.NumPad1 -> '1'
    Key.Two, Key.NumPad2 -> '2'
    Key.Three, Key.NumPad3 -> '3'
    Key.Four, Key.NumPad4 -> '4'
    Key.Five, Key.NumPad5 -> '5'
    Key.Six, Key.NumPad6 -> '6'
    Key.Seven, Key.NumPad7 -> '7'
    Key.Eight, Key.NumPad8 -> '8'
    Key.Nine, Key.NumPad9 -> '9'
    else -> null
}
