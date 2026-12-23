/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key

/**
 * A switch that can be seen when it is off as well. Material draws it in the colour of a hairline then,
 * and on this app's cards, from a sofa, that is nothing at all.
 */
@Composable
fun OnOffSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val off = MaterialTheme.colorScheme.onSurfaceVariant
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(uncheckedThumbColor = off, uncheckedBorderColor = off),
    )
}

/**
 * A key for how loud the device is. The system sees to that, as long as no screen takes the press:
 * a player whose buttons are hidden would only bring them up with it.
 */
internal fun isVolumeKey(key: Key): Boolean = key == Key.VolumeUp || key == Key.VolumeDown || key == Key.VolumeMute

/** One of a few to choose from. The chosen one is coloured like the chosen row of a list. */
@Composable
fun ChoiceChip(selected: Boolean, onClick: () -> Unit, label: String, modifier: Modifier = Modifier) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        modifier = modifier,
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    )
}
