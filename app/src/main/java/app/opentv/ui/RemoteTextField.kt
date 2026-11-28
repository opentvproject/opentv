/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.VisualTransformation
import app.opentv.isRunningOnTelevision

/**
 * The app's text box. On a phone or tablet it is a plain [OutlinedTextField].
 *
 * On a TV a stock text field is miserable with a remote: landing on it throws the on-screen keyboard
 * up whether or not you meant to type, and its focus ring is too faint to see from the sofa. So here
 * the remote first lands on the box, which lights up, and moves on with up/down like any other
 * row. Only pressing select opens it for typing; Back, the keyboard's done key, or up/down close it.
 * The trailing button (paste, show password) sits beside the box so the remote can reach it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    singleLine: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val context = LocalContext.current
    val isTelevision = remember(context) { isRunningOnTelevision(context) }
    if (!isTelevision) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            label = label,
            placeholder = placeholder,
            supportingText = supportingText,
            trailingIcon = trailingIcon,
            singleLine = singleLine,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
        )
        return
    }

    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val fieldFocus = remember { FocusRequester() }
    val restFocus = remember { FocusRequester() }
    // editing: the keyboard has the box. resting: the remote is on the box but not typing.
    var editing by remember { mutableStateOf(false) }
    var resting by remember { mutableStateOf(false) }

    fun stopEditing() {
        if (!editing) return
        editing = false
        keyboard?.hide()
        runCatching { restFocus.requestFocus() }
    }

    LaunchedEffect(editing) {
        if (editing) {
            runCatching { fieldFocus.requestFocus() }
            keyboard?.show()
        }
    }

    // The keyboard swallows the Back press that dismisses it, so the box never hears about it.
    // Watch the keyboard itself: once it has been up and goes away, typing is over.
    val imeVisible = WindowInsets.isImeVisible
    var imeWasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible, editing) {
        if (!editing) {
            imeWasVisible = false
        } else if (imeVisible) {
            imeWasVisible = true
        } else if (imeWasVisible) {
            stopEditing()
        }
    }

    val primary = MaterialTheme.colorScheme.primary
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(fieldFocus)
                    .focusProperties { canFocus = editing }
                    .onFocusChanged { if (!it.isFocused && editing) editing = false }
                    .onPreviewKeyEvent { event ->
                        when (event.key) {
                            Key.Back, Key.Escape -> {
                                if (event.type == KeyEventType.KeyUp) stopEditing()
                                true
                            }
                            Key.DirectionUp, Key.DirectionDown -> {
                                if (event.type == KeyEventType.KeyDown) {
                                    stopEditing()
                                    focusManager.moveFocus(
                                        if (event.key == Key.DirectionUp) FocusDirection.Up else FocusDirection.Down,
                                    )
                                }
                                true
                            }
                            // Keyboard gone but the box still open: select brings it back.
                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                if (event.type == KeyEventType.KeyUp) keyboard?.show()
                                true
                            }
                            else -> false
                        }
                    },
                label = label,
                placeholder = placeholder,
                supportingText = supportingText,
                singleLine = singleLine,
                visualTransformation = visualTransformation,
                keyboardOptions = keyboardOptions,
                keyboardActions = KeyboardActions(
                    onDone = { stopEditing() },
                    onGo = { stopEditing() },
                    onNext = { stopEditing() },
                    onPrevious = { stopEditing() },
                    onSearch = { stopEditing() },
                    onSend = { stopEditing() },
                ),
                colors = if (resting) {
                    OutlinedTextFieldDefaults.colors(
                        unfocusedBorderColor = primary,
                        unfocusedLabelColor = primary,
                        unfocusedContainerColor = primary.copy(alpha = 0.28f),
                    )
                } else {
                    OutlinedTextFieldDefaults.colors()
                },
            )
            // What the remote lands on. It sits over the field so select opens it for typing.
            Box(
                Modifier
                    .matchParentSize()
                    .focusRequester(restFocus)
                    .focusProperties { canFocus = !editing }
                    .onFocusChanged { resting = it.isFocused }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { editing = true },
            )
        }
        trailingIcon?.invoke()
    }
}
