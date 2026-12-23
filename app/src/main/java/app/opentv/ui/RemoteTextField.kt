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
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import app.opentv.core.AppSettings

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
    /** What the keyboard's own button does besides closing the keyboard, where that is Go, Done or Search. */
    onSubmit: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    // Compose keeps the cursor of a plain text by itself, but starts it in front of the first letter,
    // where there is nothing to delete. What is already in a box is typed on at its end.
    val typing = remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    var inUse by remember { mutableStateOf(false) }
    val field = when {
        typing.value.text == value -> typing.value
        // The page made something else of what was typed.
        inUse -> typing.value.copy(text = value)
        // Filled in by the page.
        else -> TextFieldValue(value, TextRange(value.length))
    }
    SideEffect { typing.value = field }
    val onFieldChange = { new: TextFieldValue ->
        val changed = new.text != typing.value.text
        typing.value = new
        if (changed) onValueChange(new.text)
    }
    // In an Arabic or Persian app an address still runs from left to right. Told nothing, Compose goes by
    // the app's language alone and puts the slash a path begins with at its end.
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    val textStyle = LocalTextStyle.current.copy(
        textDirection = TextDirection.Content,
        textAlign = if (rightToLeft) TextAlign.Right else TextAlign.Left,
    )
    // What the user said, not what the device calls itself: plenty of boxes with a remote pass
    // themselves off as tablets.
    val mode by remember(context) { AppSettings.get(context).appMode }.collectAsState()
    if (mode != AppSettings.AppMode.TV) {
        // Enter on a real keyboard counts when it is let go. Acted on as it goes down, the page may
        // have changed by the time it comes up, and then it also presses what has the focus there.
        // For the same reason it only counts if it went down in here: the box above moves on to this
        // one while it is still held.
        var held by remember { mutableStateOf(false) }
        val enter = Modifier.onPreviewKeyEvent { event ->
            val isEnter = event.key == Key.Enter || event.key == Key.NumPadEnter
            if (isEnter && event.type == KeyEventType.KeyDown) held = true
            if (isEnter && event.type == KeyEventType.KeyUp) {
                if (held) onSubmit?.invoke()
                held = false
            }
            isEnter
        }
        OutlinedTextField(
            value = field,
            onValueChange = onFieldChange,
            modifier = modifier.onFocusChanged { inUse = it.isFocused }.then(if (onSubmit == null) Modifier else enter),
            textStyle = textStyle,
            label = label,
            placeholder = placeholder,
            supportingText = supportingText,
            trailingIcon = trailingIcon,
            singleLine = singleLine,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = KeyboardActions(
                onDone = onSubmit?.let { { it() } },
                onGo = onSubmit?.let { { it() } },
                onSearch = onSubmit?.let { { it() } },
            ),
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

    fun submit() {
        stopEditing()
        onSubmit?.invoke()
    }

    fun next() {
        stopEditing()
        focusManager.moveFocus(FocusDirection.Down)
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
                value = field,
                onValueChange = onFieldChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(fieldFocus)
                    .focusProperties { canFocus = editing }
                    .onFocusChanged {
                        inUse = it.isFocused
                        if (!it.isFocused && editing) editing = false
                    }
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
                            Key.DirectionCenter -> {
                                if (event.type == KeyEventType.KeyUp) keyboard?.show()
                                true
                            }
                            // From a real keyboard, or a remote with one on its back.
                            Key.Enter, Key.NumPadEnter -> {
                                if (event.type == KeyEventType.KeyUp) {
                                    if (keyboardOptions.imeAction == ImeAction.Next) next() else submit()
                                }
                                true
                            }
                            else -> false
                        }
                    },
                textStyle = textStyle,
                label = label,
                placeholder = placeholder,
                supportingText = supportingText,
                singleLine = singleLine,
                visualTransformation = visualTransformation,
                keyboardOptions = keyboardOptions,
                keyboardActions = KeyboardActions(
                    onDone = { submit() },
                    onGo = { submit() },
                    onNext = { next() },
                    onPrevious = { stopEditing() },
                    onSearch = { submit() },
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
