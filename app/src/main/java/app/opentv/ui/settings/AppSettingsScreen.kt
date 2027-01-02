/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import app.opentv.ui.OnOffSwitch
import app.opentv.ui.RemoteTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.BufferPreset
import app.opentv.core.ContentSection
import app.opentv.core.ContentSections
import app.opentv.core.DecoderPreference
import app.opentv.core.ServiceLocator
import app.opentv.core.SizePercent
import app.opentv.core.SleepTimer
import app.opentv.core.findActivity
import app.opentv.data.work.SyncWorker
import app.opentv.ui.ScreenHeader
import app.opentv.ui.hasSystemBars
import app.opentv.ui.player.SoundDelayRow
import app.opentv.ui.player.SubtitleLookRows
import app.opentv.ui.rememberWayBack

/**
 * Display & playback preferences: the app-behaviour settings, kept apart from the guide/data
 * settings so neither screen becomes a junk drawer. Everything here writes straight to
 * [AppSettings] and takes effect immediately.
 */
@Composable
fun AppSettingsScreen(
    onBack: () -> Unit,
    onOpenCategories: () -> Unit = {},
    onOpenGuideAppearance: () -> Unit = {},
) {
    val context = LocalContext.current
    val settings = remember { AppSettings.get(context) }
    val themeMode by settings.themeMode.collectAsState()
    val playlistMode by settings.playlistMode.collectAsState()
    val colorTheme by settings.colorTheme.collectAsState()
    val pureBlack by settings.pureBlack.collectAsState()
    val fullScreen by settings.fullScreen.collectAsState()
    val askBeforeLeaving by settings.askBeforeLeaving.collectAsState()
    val appMode by settings.appMode.collectAsState()
    val channelLayout by settings.channelLayout.collectAsState()
    val liteMode by settings.liteMode.collectAsState()
    val guideIndicators by settings.guideIndicators.collectAsState()
    val descriptionFirst by settings.guideDescriptionFirst.collectAsState()
    val appearance by settings.guideAppearance.collectAsState()
    val compactGuide by settings.compactGuide.collectAsState()
    val channelNumbers by settings.channelNumbers.collectAsState()
    val guideGoesRound by settings.guideGoesRound.collectAsState()
    val captions by settings.subtitlesEnabled.collectAsState()
    val vodClock by settings.vodClock.collectAsState()
    val systemKeyboard by settings.systemKeyboard.collectAsState()
    val decoder by settings.decoderPreference.collectAsState()
    val guideHistory by settings.guideHistory.collectAsState()
    val resumeLast by settings.resumeLastChannel.collectAsState()
    val startOnFavourites by settings.startOnFavourites.collectAsState()
    val externalDefault by settings.externalPlayerDefault.collectAsState()
    val invertChannelKeys by settings.invertChannelKeys.collectAsState()
    val autoFrameRate by settings.autoFrameRate.collectAsState()
    val language by settings.languageTag.collectAsState()
    val uiScalePercent by settings.uiScalePercent.collectAsState()
    val guideScalePercent by settings.guideScalePercent.collectAsState()
    val liveEnabled by settings.liveEnabled.collectAsState()
    val moviesEnabled by settings.moviesEnabled.collectAsState()
    val seriesEnabled by settings.seriesEnabled.collectAsState()
    var languageExpanded by remember { mutableStateOf(false) }
    val languageLabel = if (language.isBlank()) {
        stringResource(R.string.settings_language_system)
    } else {
        OpenTvLanguages.firstOrNull { it.first == language }?.second ?: language
    }

    // A refresh next to each content toggle kicks a full catalogue re-sync (which now honours the
    // toggles, so a type just switched on is fetched). Runs as background work so it isn't cut short
    // if you leave this screen; a quick Toast confirms it started.
    val refreshingMessage = stringResource(R.string.settings_content_refreshing)
    val onRefreshContent: () -> Unit = {
        SyncWorker.refreshNow(context)
        Toast.makeText(context, refreshingMessage, Toast.LENGTH_SHORT).show()
    }

    // Section switches (#106). On needs no asking and syncs the section straight away. Off asks
    // first — a stray tap on the row hid a whole tab — and the last section on can't go at all.
    val sections = ContentSections.State(liveEnabled, moviesEnabled, seriesEnabled)
    var confirmHide by remember { mutableStateOf<ContentSection?>(null) }
    val lastOneMessage = stringResource(R.string.settings_content_last_one)
    val onSectionToggle: (ContentSection, Boolean) -> Unit = { section, on ->
        when {
            on -> if (settings.setSectionEnabled(section, true)) onRefreshContent()
            !ContentSections.canTurnOff(section, sections) ->
                Toast.makeText(context, lastOneMessage, Toast.LENGTH_SHORT).show()
            else -> confirmHide = section
        }
    }
    confirmHide?.let { section ->
        val name = stringResource(section.labelRes())
        AlertDialog(
            onDismissRequest = { confirmHide = null },
            title = { Text(stringResource(R.string.settings_content_hide_title, name)) },
            text = { Text(stringResource(R.string.settings_content_hide_body)) },
            confirmButton = {
                TextButton(onClick = {
                    settings.setSectionEnabled(section, false)
                    confirmHide = null
                }) { Text(stringResource(R.string.settings_content_hide_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmHide = null }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }

    // Keeps the size preview on screen while a size stepper has focus (see keepSizePreviewInView).
    val scroll = rememberScrollState()
    val sizeSpots = remember { SizeSpots() }
    var focusedStepper by remember { mutableStateOf(0) }
    LaunchedEffect(focusedStepper, uiScalePercent, guideScalePercent) {
        if (focusedStepper == 0) return@LaunchedEffect
        // Let a size change lay the screen out again first.
        delay(SIZE_RELAYOUT_DELAY_MILLIS)
        keepSizePreviewInView(scroll, sizeSpots, focusedStepper)
    }

    Column(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { sizeSpots.viewport = it.boundsInRoot() }
            .verticalScroll(scroll)
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        ScreenHeader(stringResource(R.string.settings_display_title)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }

        Spacer(Modifier.height(20.dp))

        // The mode comes first: it decides how everything else is drawn, so it is the one
        // setting worth finding before the rest.
        SettingsSection(stringResource(R.string.settings_section_mode)) {
            ThemeOption(
                stringResource(R.string.settings_mode_tv),
                appMode == AppSettings.AppMode.TV,
            ) { settings.setAppMode(AppSettings.AppMode.TV) }
            ThemeOption(
                stringResource(R.string.settings_mode_phone),
                appMode == AppSettings.AppMode.PHONE,
            ) { settings.setAppMode(AppSettings.AppMode.PHONE) }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.settings_mode_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            ToggleRow(
                title = stringResource(R.string.lite_mode_title),
                subtitle = stringResource(R.string.lite_mode_subtitle),
                checked = liteMode,
                onToggle = settings::setLiteMode,
            )
        }

        Spacer(Modifier.height(16.dp))

        SettingsSection(stringResource(R.string.settings_appearance)) {
            ThemeOption(stringResource(R.string.settings_theme_system), themeMode == AppSettings.ThemeMode.SYSTEM) {
                settings.setThemeMode(AppSettings.ThemeMode.SYSTEM)
            }
            ThemeOption(stringResource(R.string.settings_theme_dark), themeMode == AppSettings.ThemeMode.DARK) {
                settings.setThemeMode(AppSettings.ThemeMode.DARK)
            }
            ThemeOption(stringResource(R.string.settings_theme_light), themeMode == AppSettings.ThemeMode.LIGHT) {
                settings.setThemeMode(AppSettings.ThemeMode.LIGHT)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.settings_theme_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            ColorThemePicker(colorTheme, settings::setColorTheme)
            Spacer(Modifier.height(8.dp))
            ToggleRow(
                title = stringResource(R.string.settings_pure_black_title),
                subtitle = stringResource(R.string.settings_pure_black_note),
                checked = pureBlack,
                onToggle = settings::setPureBlack,
            )
            if (fullScreen || hasSystemBars()) {
                ToggleRow(
                    title = stringResource(R.string.settings_full_screen_title),
                    subtitle = stringResource(R.string.settings_full_screen_subtitle),
                    checked = fullScreen,
                    onToggle = settings::setFullScreen,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.settings_ui_size_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.onGloballyPositioned { sizeSpots.uiTop = it.positionInRoot().y },
            )
            SizeStepper(
                uiScalePercent,
                settings::setUiScalePercent,
                Modifier.onFocusChanged { if (it.hasFocus) focusedStepper = 1 else if (focusedStepper == 1) focusedStepper = 0 },
            )
            Text(
                stringResource(R.string.settings_ui_size_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.settings_guide_size_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.onGloballyPositioned { sizeSpots.guideTop = it.positionInRoot().y },
            )
            SizeStepper(
                guideScalePercent,
                settings::setGuideScalePercent,
                Modifier.onFocusChanged { if (it.hasFocus) focusedStepper = 2 else if (focusedStepper == 2) focusedStepper = 0 },
            )
            Text(
                stringResource(R.string.settings_guide_size_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            SizePreview(
                uiPercent = uiScalePercent,
                guidePercent = guideScalePercent,
                isTelevision = appMode == AppSettings.AppMode.TV,
                compactGuide = compactGuide,
                appearance = appearance,
                modifier = Modifier.onGloballyPositioned { sizeSpots.previewBottom = it.positionInRoot().y + it.size.height },
            )
        }

        Spacer(Modifier.height(16.dp))

        SettingsSection(stringResource(R.string.settings_section_typing)) {
            ToggleRow(
                title = stringResource(R.string.settings_system_keyboard),
                subtitle = stringResource(R.string.settings_system_keyboard_desc),
                checked = systemKeyboard,
                onToggle = settings::setSystemKeyboard,
            )
        }

        Spacer(Modifier.height(16.dp))

        SettingsSection(stringResource(R.string.settings_live_clock)) {
            val liveClock by settings.liveClock.collectAsState()
            AppSettings.LiveClock.entries.forEach { position ->
                val label = when (position) {
                    AppSettings.LiveClock.OFF -> R.string.settings_sleep_off
                    AppSettings.LiveClock.TOP_LEFT -> R.string.live_clock_left
                    AppSettings.LiveClock.TOP_RIGHT -> R.string.live_clock_right
                }
                ThemeOption(stringResource(label), liveClock == position) { settings.setLiveClock(position) }
            }
        }
        Spacer(Modifier.height(16.dp))

        SettingsSection(stringResource(R.string.settings_vod_clock)) {
            AppSettings.VodClock.entries.forEach { position ->
                val label = when (position) {
                    AppSettings.VodClock.OFF -> R.string.settings_sleep_off
                    AppSettings.VodClock.TOP_LEFT -> R.string.vod_clock_left
                    AppSettings.VodClock.TOP_RIGHT -> R.string.vod_clock_right
                }
                ThemeOption(stringResource(label), vodClock == position) { settings.setVodClock(position) }
            }
        }
        Spacer(Modifier.height(16.dp))

        SettingsSection(stringResource(R.string.settings_section_content)) {
            Text(
                stringResource(R.string.settings_content_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            listOf(
                ContentSection.LIVE to R.string.settings_content_live_subtitle,
                ContentSection.MOVIES to R.string.settings_content_movies_subtitle,
                ContentSection.SERIES to R.string.settings_content_series_subtitle,
            ).forEach { (section, subtitle) ->
                ContentToggleRow(
                    title = stringResource(section.labelRes()),
                    subtitle = stringResource(subtitle),
                    checked = sections.isOn(section),
                    canTurnOff = ContentSections.canTurnOff(section, sections),
                    onToggle = { onSectionToggle(section, it) },
                    onRefresh = onRefreshContent,
                )
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onOpenCategories,
                modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
            ) {
                Icon(Icons.Filled.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.settings_manage_categories_button))
            }
        }

        Spacer(Modifier.height(16.dp))

        SettingsSection(stringResource(R.string.settings_section_language)) {
            Box(Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
                OutlinedButton(
                    onClick = { languageExpanded = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(languageLabel, Modifier.weight(1f))
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                }
                DropdownMenu(
                    expanded = languageExpanded,
                    onDismissRequest = { languageExpanded = false },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.settings_language_system)) },
                        onClick = {
                            languageExpanded = false
                            changeLanguage(context, settings, "")
                        },
                    )
                    // Keep each language in its own endonym, as users expect.
                    OpenTvLanguages.forEach { (tag, name) ->
                        DropdownMenuItem(
                            text = { Text(name) },
                            onClick = {
                                languageExpanded = false
                                changeLanguage(context, settings, tag)
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.settings_language_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(16.dp))

        SettingsSection(stringResource(R.string.settings_section_guide)) {
            Text(
                stringResource(R.string.settings_playlist_mode_title),
                style = MaterialTheme.typography.titleMedium,
            )
            ThemeOption(
                stringResource(R.string.settings_playlist_mode_original),
                playlistMode == AppSettings.PlaylistMode.ORIGINAL,
            ) { settings.setPlaylistMode(AppSettings.PlaylistMode.ORIGINAL) }
            ThemeOption(
                stringResource(R.string.settings_playlist_mode_merged),
                playlistMode == AppSettings.PlaylistMode.MERGED,
            ) { settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED) }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.settings_playlist_mode_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.settings_channel_layout_title),
                style = MaterialTheme.typography.titleMedium,
            )
            ThemeOption(
                stringResource(R.string.settings_channel_layout_grid),
                channelLayout == AppSettings.ChannelLayout.GRID,
            ) { settings.setChannelLayout(AppSettings.ChannelLayout.GRID) }
            ThemeOption(
                stringResource(R.string.settings_channel_layout_list),
                channelLayout == AppSettings.ChannelLayout.LIST,
            ) { settings.setChannelLayout(AppSettings.ChannelLayout.LIST) }
            if (channelLayout == AppSettings.ChannelLayout.GRID) {
                val back = rememberWayBack()
                PageRow(
                    title = stringResource(R.string.guide_look_title),
                    subtitle = stringResource(R.string.guide_look_subtitle),
                    modifier = Modifier.focusRequester(back.focus),
                ) {
                    back.leave()
                    onOpenGuideAppearance()
                }
            } else {
                // The rest of that page is about the grid.
                ToggleRow(
                    title = stringResource(R.string.settings_guide_logos),
                    subtitle = "",
                    checked = appearance.logos,
                ) { settings.setGuideAppearance(appearance.copy(logos = it)) }
            }
            ToggleRow(
                title = stringResource(R.string.settings_compact_guide_title),
                subtitle = stringResource(R.string.settings_compact_guide_subtitle),
                checked = compactGuide,
                onToggle = settings::setCompactGuide,
            )
            ToggleRow(
                title = stringResource(R.string.settings_channel_numbers_title),
                subtitle = stringResource(R.string.settings_channel_numbers_subtitle),
                checked = channelNumbers,
                onToggle = settings::setChannelNumbers,
            )
            if (appMode == AppSettings.AppMode.TV) ToggleRow(
                title = stringResource(R.string.settings_guide_goes_round_title),
                subtitle = stringResource(R.string.settings_guide_goes_round_subtitle),
                checked = guideGoesRound,
                onToggle = settings::setGuideGoesRound,
            )
            Spacer(Modifier.height(8.dp))
            GuidePictureRows(settings)
            ToggleRow(
                title = stringResource(R.string.settings_guide_indicators_title),
                subtitle = stringResource(R.string.settings_guide_indicators_subtitle),
                checked = guideIndicators,
                onToggle = settings::setGuideIndicators,
            )
            ToggleRow(
                title = stringResource(R.string.settings_description_first_title),
                subtitle = stringResource(R.string.settings_description_first_subtitle),
                checked = descriptionFirst,
                onToggle = settings::setGuideDescriptionFirst,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.settings_guide_history_title),
                style = MaterialTheme.typography.titleMedium,
            )
            AppSettings.GuideHistory.entries.forEach { option ->
                ThemeOption(
                    stringResource(
                        when (option) {
                            AppSettings.GuideHistory.ONE_DAY -> R.string.settings_guide_history_one
                            AppSettings.GuideHistory.THREE_DAYS -> R.string.settings_guide_history_three
                            AppSettings.GuideHistory.SEVEN_DAYS -> R.string.settings_guide_history_seven
                        },
                    ),
                    guideHistory == option,
                ) { settings.setGuideHistory(option) }
            }
            Text(
                stringResource(R.string.settings_guide_history_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(16.dp))

        SettingsSection(stringResource(R.string.player_subtitles)) {
            ToggleRow(
                title = stringResource(R.string.settings_subtitles_title),
                subtitle = stringResource(R.string.settings_subtitles_subtitle),
                checked = captions,
                onToggle = settings::setSubtitlesEnabled,
            )
            SubtitleLookRows(settings, onDark = false)
        }

        Spacer(Modifier.height(16.dp))

        OnlineSubtitlesSection(settings)

        SkipSection(settings)

        Spacer(Modifier.height(16.dp))

        SettingsSection(stringResource(R.string.settings_section_playback)) {
            ToggleRow(
                title = stringResource(R.string.settings_resume_title),
                subtitle = stringResource(R.string.settings_resume_subtitle),
                checked = resumeLast,
                onToggle = settings::setResumeLastChannel,
            )
            ToggleRow(
                title = stringResource(R.string.settings_start_favourites_title),
                subtitle = stringResource(R.string.settings_start_favourites_subtitle),
                checked = startOnFavourites,
                onToggle = settings::setStartOnFavourites,
            )
            ToggleRow(
                title = stringResource(R.string.settings_ask_leaving_title),
                subtitle = stringResource(R.string.settings_ask_leaving_subtitle),
                checked = askBeforeLeaving,
                onToggle = settings::setAskBeforeLeaving,
            )
            ToggleRow(
                title = stringResource(R.string.settings_external_player_title),
                subtitle = stringResource(R.string.settings_external_player_subtitle),
                checked = externalDefault,
                onToggle = settings::setExternalPlayerDefault,
            )
            ToggleRow(
                title = stringResource(R.string.settings_invert_channel_keys_title),
                subtitle = stringResource(R.string.settings_invert_channel_keys_subtitle),
                checked = invertChannelKeys,
                onToggle = settings::setInvertChannelKeys,
            )
            // Refresh-rate switching is a television's job; a phone or tablet has nothing to switch.
            if (app.opentv.isRunningOnTelevision(context)) {
                ToggleRow(
                    title = stringResource(R.string.afr_title),
                    subtitle = stringResource(R.string.afr_subtitle),
                    checked = autoFrameRate,
                    onToggle = settings::setAutoFrameRate,
                )
            }
            Spacer(Modifier.height(8.dp))
            SoundDelayRow(settings, onDark = false)
            Text(
                stringResource(R.string.tune_sound_delay_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            BufferPresetSection(settings)
            Spacer(Modifier.height(8.dp))
            ToggleRow(
                title = stringResource(R.string.settings_decoder_title),
                subtitle = stringResource(R.string.settings_decoder_subtitle),
                checked = decoder == DecoderPreference.SOFTWARE_FIRST,
                onToggle = { enabled ->
                    settings.setDecoderPreference(
                        if (enabled) DecoderPreference.SOFTWARE_FIRST else DecoderPreference.AUTO,
                    )
                },
            )
        }

        Spacer(Modifier.height(16.dp))

        TmdbKeySection(settings)

        Spacer(Modifier.height(16.dp))

        SleepTimerSection()
    }
}

/** What happens at an intro or recap, and whether to ask an online database where they are. */
@Composable
private fun SkipSection(settings: AppSettings) {
    val context = LocalContext.current
    val repository = remember { ServiceLocator.get(context).skipRepository }
    val scope = rememberCoroutineScope()
    val mode by settings.skipMode.collectAsState()
    val lookup by settings.skipLookup.collectAsState()
    SettingsSection(stringResource(R.string.skip_section_title)) {
        AppSettings.SkipMode.entries.forEach { option ->
            val label = when (option) {
                AppSettings.SkipMode.ASK -> R.string.skip_mode_ask
                AppSettings.SkipMode.AUTOMATIC -> R.string.skip_mode_automatic
                AppSettings.SkipMode.OFF -> R.string.skip_mode_off
            }
            ThemeOption(stringResource(label), mode == option) { settings.setSkipMode(option) }
        }
        Text(
            stringResource(R.string.skip_section_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        ToggleRow(
            title = stringResource(R.string.skip_lookup_title),
            subtitle = stringResource(R.string.skip_lookup_note),
            checked = lookup,
            onToggle = { enabled -> scope.launch { repository.setLookup(enabled) } },
        )
    }
}

/**
 * How much video the player keeps buffered.
 *
 * A radio list rather than a slider: the useful answers are a handful of shapes, not a
 * number, and a number would invite a setting nobody can reason about ("47 seconds" is
 * not a decision anybody makes).
 */
@Composable
private fun BufferPresetSection(settings: AppSettings) {
    val preset by settings.bufferPreset.collectAsState()

    Text(
        stringResource(R.string.settings_buffer_title),
        style = MaterialTheme.typography.titleMedium,
    )
    BufferPreset.entries.forEach { option ->
        val label = when (option) {
            BufferPreset.DEFAULT -> R.string.settings_buffer_default
            BufferPreset.SMALL -> R.string.settings_buffer_small
            BufferPreset.MEDIUM -> R.string.settings_buffer_medium
            BufferPreset.LARGE -> R.string.settings_buffer_large
            BufferPreset.EXTRA_LARGE -> R.string.settings_buffer_extra_large
        }
        Row(
            Modifier
                .fillMaxWidth()
                .selectable(
                    selected = preset == option,
                    role = Role.RadioButton,
                    onClick = { settings.setBufferPreset(option) },
                )
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = preset == option, onClick = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
        }
    }
    Text(
        stringResource(R.string.settings_buffer_note),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * Optional TMDB back-fill. The user pastes their own free key; it is stored on-device in
 * [AppSettings] and used to fill posters/backdrops/synopsis/cast a provider left blank. Empty by
 * default, so the feature is off until opted into.
 */
@Composable
private fun TmdbKeySection(settings: AppSettings) {
    val context = LocalContext.current
    val savedKey by settings.tmdbApiKey.collectAsState()
    var field by remember(savedKey) { mutableStateOf(savedKey) }
    val savedMessage = stringResource(R.string.settings_tmdb_saved)

    SettingsSection(stringResource(R.string.settings_section_metadata)) {
        Text(
            stringResource(R.string.settings_tmdb_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        RemoteTextField(
            value = field,
            onValueChange = { field = it.trim() },
            singleLine = true,
            label = { Text(stringResource(R.string.settings_tmdb_key_label)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = {
                settings.setTmdbApiKey(field)
                Toast.makeText(context, savedMessage, Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.settings_tmdb_save)) }
            if (savedKey.isNotBlank()) {
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.settings_tmdb_active),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/**
 * The UI languages OpenTV ships translations for, each labelled with its own endonym. The tag is
 * both the stored language tag and the resource qualifier (values-<tag>), so adding a language is
 * just a new `values-xx/strings.xml` plus a line here. Three languages have a new code that Android
 * doesn't look for: Indonesian (`id`) has to be in `values-in`, Hebrew in `values-iw`, Yiddish in `values-ji`.
 */
internal val OpenTvLanguages: List<Pair<String, String>> = listOf(
    "en" to "English",
    "es" to "Español",
    "fr" to "Français",
    "de" to "Deutsch",
    "it" to "Italiano",
    "pt" to "Português",
    "pt-BR" to "Português (Brasil)",
    "nl" to "Nederlands",
    "pl" to "Polski",
    "ru" to "Русский",
    "tr" to "Türkçe",
    "ar" to "العربية",
    "zh" to "中文",
    "ja" to "日本語",
    "ko" to "한국어",
    "hi" to "हिन्दी",
    "sv" to "Svenska",
    "da" to "Dansk",
    "fi" to "Suomi",
    "nb" to "Norsk",
    "cs" to "Čeština",
    "el" to "Ελληνικά",
    "ro" to "Română",
    "hu" to "Magyar",
    "uk" to "Українська",
    "id" to "Bahasa Indonesia",
    "th" to "ไทย",
    "vi" to "Tiếng Việt",
    "bg" to "Български",
    "sk" to "Slovenčina",
    "hr" to "Hrvatski",
    "fa" to "فارسی",
)

/** Persist the chosen language and recreate the activity so the whole UI reloads translated. */
private fun changeLanguage(context: Context, settings: AppSettings, tag: String) {
    if (settings.languageTag.value == tag) return
    settings.setLanguageTag(tag)
    context.findActivity()?.recreate()
}

@Composable
private fun SleepTimerSection() {
    val deadline by SleepTimer.deadline.collectAsState()
    val remaining = deadline?.let {
        val left = it - System.currentTimeMillis()
        if (left <= 0L) 0 else ((left + 59_999L) / 60_000L).toInt()
    }

    Text(
        stringResource(R.string.settings_sleep_timer),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(8.dp))
    Card {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                if (remaining == null) stringResource(R.string.settings_sleep_off_desc)
                else stringResource(R.string.settings_sleep_on_desc, remaining),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            SleepOption(stringResource(R.string.settings_sleep_off), selected = remaining == null) { SleepTimer.clear() }
            SleepTimer.presets.forEach { mins ->
                SleepOption(stringResource(R.string.settings_sleep_minutes, mins), selected = false) { SleepTimer.armMinutes(mins) }
            }
        }
    }
}

@Composable
private fun SleepOption(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
internal fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Text(
        title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(8.dp))
    Card {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) { content() }
    }
}

@Composable
private fun ThemeOption(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

/**
 * Smaller / larger buttons around the current percentage, rather than a slider: a slider is
 * awkward on a remote, and two buttons work the same with a d-pad and a finger.
 */
@Composable
private fun SizeStepper(percent: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(
            onClick = { onChange(SizePercent.stepped(percent, up = false)) },
            enabled = percent > SizePercent.MIN,
        ) { Text(stringResource(R.string.settings_size_smaller)) }
        Text(
            stringResource(R.string.settings_size_percent, percent),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(72.dp),
        )
        OutlinedButton(
            onClick = { onChange(SizePercent.stepped(percent, up = true)) },
            enabled = percent < SizePercent.MAX,
        ) { Text(stringResource(R.string.settings_size_larger)) }
        if (percent != SizePercent.DEFAULT) {
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { onChange(SizePercent.DEFAULT) }) {
                Text(stringResource(R.string.settings_size_reset))
            }
        }
    }
}

/**
 * Where the size settings sit, in root coordinates, as last laid out (unclipped: the preview is
 * usually below the fold when this matters). Plain fields, not state:
 * they are read when a stepper takes focus, and writing them must not cause another layout.
 */
private class SizeSpots {
    var viewport: Rect = Rect.Zero
    var uiTop = 0f
    var guideTop = 0f
    var previewBottom = 0f
}

/**
 * Scrolls just far enough that the size preview's bottom is on screen while a stepper
 * ([stepper]: 1 interface, 2 guide) has focus, but never so far that the focused stepper's own
 * title goes off the top. On a TV the preview would otherwise sit below the fold, out of sight of
 * the very button changing it. Only ever scrolls down; a preview already in view stays put.
 */
private suspend fun keepSizePreviewInView(scroll: ScrollState, spots: SizeSpots, stepper: Int) {
    val viewport = spots.viewport
    if (viewport.height <= 0f) return
    val margin = 12f * (viewport.height / 540f).coerceAtLeast(1f)
    val top = if (stepper == 1) spots.uiTop else spots.guideTop
    val overflow = spots.previewBottom + margin - viewport.bottom
    val room = top - margin - viewport.top
    val by = minOf(overflow, room)
    if (by > 0f) scroll.animateScrollBy(by)
}

private const val SIZE_RELAYOUT_DELAY_MILLIS = 120L

/** Which picture moves in the guide, if there is to be one. In Lite mode there is nothing to choose. */
@Composable
private fun GuidePictureRows(settings: AppSettings) {
    val liteMode by settings.liteMode.collectAsState()
    val previewMode by settings.guidePreviewMode.collectAsState()
    val previewVideo by settings.guidePreviewVideo.collectAsState()
    val previewSound by settings.guidePreviewSound.collectAsState()
    if (liteMode) {
        Text(
            stringResource(R.string.lite_mode_guide_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Text(
        stringResource(R.string.settings_preview_channel_title),
        style = MaterialTheme.typography.titleMedium,
    )
    ThemeOption(
        stringResource(R.string.settings_preview_channel_current),
        previewMode == AppSettings.GuidePreviewMode.CURRENT_CHANNEL,
    ) { settings.setGuidePreviewMode(AppSettings.GuidePreviewMode.CURRENT_CHANNEL) }
    ThemeOption(
        stringResource(R.string.settings_preview_channel_highlighted),
        previewMode == AppSettings.GuidePreviewMode.HIGHLIGHTED_CHANNEL,
    ) { settings.setGuidePreviewMode(AppSettings.GuidePreviewMode.HIGHLIGHTED_CHANNEL) }
    Text(
        stringResource(R.string.settings_preview_channel_note),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))
    ToggleRow(
        title = stringResource(R.string.settings_live_preview_title),
        subtitle = stringResource(R.string.settings_live_preview_subtitle),
        checked = previewVideo,
        onToggle = settings::setGuidePreviewVideo,
    )
    ToggleRow(
        title = stringResource(R.string.settings_preview_sound_title),
        subtitle = stringResource(R.string.settings_preview_sound_subtitle),
        checked = previewSound,
        onToggle = settings::setGuidePreviewSound,
    )
}

@Composable
internal fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .settingsRowFocus(focused)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                onToggle(!checked)
            }
            .padding(ROW_FOCUS_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).widthIn(max = 640.dp)) {
            RowLabel(title, subtitle, focused)
        }
        Spacer(Modifier.width(16.dp))
        OnOffSwitch(checked = checked, onCheckedChange = onToggle)
    }
}

/** Looks like a [ToggleRow], but leads to a page of its own. */
@Composable
internal fun PageRow(title: String, subtitle: String, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .settingsRowFocus(focused)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onOpen)
            .padding(ROW_FOCUS_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).widthIn(max = 640.dp)) {
            RowLabel(title, subtitle, focused)
        }
        Spacer(Modifier.width(16.dp))
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = if (focused) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * A [ToggleRow] with a refresh button in front of the switch: toggle the section on/off, or tap
 * refresh to re-sync it now. Only the label column toggles on tap, so the refresh button and
 * switch stay independently focusable for d-pad users. Every tap goes through [onToggle], which
 * asks before hiding anything; the last section on draws its switch greyed out.
 */
@Composable
private fun ContentToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    canTurnOff: Boolean,
    onToggle: (Boolean) -> Unit,
    onRefresh: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f)
                .widthIn(max = 640.dp)
                .onFocusChanged { focused = it.isFocused }
                .settingsRowFocus(focused)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    onToggle(!checked)
                }
                .padding(ROW_FOCUS_PADDING),
        ) {
            RowLabel(title, subtitle, focused)
        }
        Spacer(Modifier.width(8.dp))
        // Nothing to refresh for a hidden section: it isn't synced.
        IconButton(onClick = onRefresh, enabled = checked) {
            Icon(
                Icons.Filled.Refresh,
                contentDescription = stringResource(R.string.settings_content_refresh),
            )
        }
        Spacer(Modifier.width(8.dp))
        OnOffSwitch(checked = checked, onCheckedChange = onToggle, enabled = !checked || canTurnOff)
    }
}

/** Title and subtitle of a settings row, in the focused colours when the d-pad is on it. */
@Composable
private fun RowLabel(title: String, subtitle: String, focused: Boolean) {
    Text(
        title,
        style = MaterialTheme.typography.titleMedium,
        color = if (focused) MaterialTheme.colorScheme.onPrimaryContainer else Color.Unspecified,
    )
    if (subtitle.isNotEmpty()) Text(
        subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = if (focused) MaterialTheme.colorScheme.onPrimaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * The d-pad highlight the Settings hub's rows use: a rounded, primary-tinted card with a primary
 * edge. The rows turn off the default indication, which drew a flat grey box hugging the text.
 */
@Composable
private fun Modifier.settingsRowFocus(focused: Boolean): Modifier = this
    .clip(ROW_FOCUS_SHAPE)
    .background(if (focused) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
    .then(
        if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, ROW_FOCUS_SHAPE)
        else Modifier,
    )

private val ROW_FOCUS_SHAPE = RoundedCornerShape(14.dp)
private val ROW_FOCUS_PADDING = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 10.dp)

private fun ContentSection.labelRes(): Int = when (this) {
    ContentSection.LIVE -> R.string.nav_live_tv
    ContentSection.MOVIES -> R.string.nav_movies
    ContentSection.SERIES -> R.string.nav_shows
}
