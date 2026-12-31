/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.GuideAppearance
import app.opentv.ui.COMPACT_WIDTH_DP
import app.opentv.ui.ScreenHeader

/**
 * Settings → Display → Guide appearance: how many hours the guide shows and what of it is drawn (issues #194 and
 * #203). The small guide beside the choices changes along with them.
 */
@Composable
fun GuideAppearanceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { AppSettings.get(context) }
    val remote = settings.appMode.collectAsState().value == AppSettings.AppMode.TV

    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp)) {
        ScreenHeader(stringResource(R.string.guide_look_title)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }
        Spacer(Modifier.height(16.dp))
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val forPreview = minOf(maxWidth * 0.42f, 400.dp)
            if (maxWidth >= COMPACT_WIDTH_DP.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { Choices(settings, remote) }
                    Column(Modifier.width(forPreview).verticalScroll(rememberScrollState())) {
                        Preview(settings, remote)
                    }
                }
            } else {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Preview(settings, remote)
                    Spacer(Modifier.height(12.dp))
                    Choices(settings, remote)
                }
            }
        }
    }
}

@Composable
private fun Preview(settings: AppSettings, remote: Boolean) {
    SizePreview(
        uiPercent = settings.uiScalePercent.collectAsState().value,
        guidePercent = settings.guideScalePercent.collectAsState().value,
        isTelevision = remote,
        compactGuide = settings.compactGuide.collectAsState().value,
        appearance = settings.guideAppearance.collectAsState().value,
    )
}

@Composable
private fun Choices(settings: AppSettings, remote: Boolean) {
    val look by settings.guideAppearance.collectAsState()
    val set = settings::setGuideAppearance
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.settings_guide_span), style = MaterialTheme.typography.titleMedium)
        ChoiceChips(
            options = listOf(0, 2, 3, 4).map { hours ->
                hours to if (hours == 0) stringResource(R.string.settings_guide_span_auto) else stringResource(R.string.epg_refresh_hours, hours)
            },
            selected = look.hours,
            onSelect = { set(look.copy(hours = it)) },
        )
        ToggleRow(stringResource(R.string.settings_guide_highlight), "", look.highlight) { set(look.copy(highlight = it)) }
        ToggleRow(stringResource(R.string.grid_time_line), "", look.timeLine) { set(look.copy(timeLine = it)) }
        ToggleRow(stringResource(R.string.settings_guide_two_lines), "", look.twoLines) { set(look.copy(twoLines = it)) }
        ToggleRow(stringResource(R.string.grid_wrap_names), "", look.wrapNames) { set(look.copy(wrapNames = it)) }
        ToggleRow(stringResource(R.string.settings_guide_logos), "", look.logos) { set(look.copy(logos = it)) }
        // By touch nothing in the guide is highlighted.
        if (remote) {
            ToggleRow(stringResource(R.string.grid_outline), "", look.outline) { set(look.copy(outline = it)) }
        }
        OutlinedButton(onClick = { set(GuideAppearance()) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.settings_size_reset))
        }
    }
}
