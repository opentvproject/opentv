/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import app.opentv.ui.RemoteTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import android.content.Context
import android.widget.Toast
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.BufferPreset
import app.opentv.core.DecoderPreference
import app.opentv.core.SizePercent
import app.opentv.core.SleepTimer
import app.opentv.core.findActivity
import app.opentv.data.work.SyncWorker
import app.opentv.ui.ScreenHeader

/**
 * Display & playback preferences: the app-behaviour settings, kept apart from the guide/data
 * settings so neither screen becomes a junk drawer. Everything here writes straight to
 * [AppSettings] and takes effect immediately.
 */
@Composable
fun AppSettingsScreen(
    onBack: () -> Unit,
    onOpenCategories: () -> Unit = {},
) {
    val context = LocalContext.current
    val settings = remember { AppSettings.get(context) }
    val themeMode by settings.themeMode.collectAsState()
    val playlistMode by settings.playlistMode.collectAsState()
    val colorTheme by settings.colorTheme.collectAsState()
    val appMode by settings.appMode.collectAsState()
    val channelLayout by settings.channelLayout.collectAsState()
    val previewMode by settings.guidePreviewMode.collectAsState()
    val previewVideo by settings.guidePreviewVideo.collectAsState()
    val previewSound by settings.guidePreviewSound.collectAsState()
    val guideIndicators by settings.guideIndicators.collectAsState()
    val captions by settings.subtitlesEnabled.collectAsState()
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

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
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
            Text(stringResource(R.string.settings_color_theme_title), style = MaterialTheme.typography.titleMedium)
            ColorThemeOption(
                stringResource(R.string.settings_color_theme_blue), Color(0xFF7C93FF),
                colorTheme == AppSettings.ColorTheme.BLUE,
            ) { settings.setColorTheme(AppSettings.ColorTheme.BLUE) }
            ColorThemeOption(
                stringResource(R.string.settings_color_theme_forest), Color(0xFF5F9870),
                colorTheme == AppSettings.ColorTheme.FOREST,
            ) { settings.setColorTheme(AppSettings.ColorTheme.FOREST) }
            ColorThemeOption(
                stringResource(R.string.settings_color_theme_amber), Color(0xFFC39134),
                colorTheme == AppSettings.ColorTheme.AMBER,
            ) { settings.setColorTheme(AppSettings.ColorTheme.AMBER) }
            ColorThemeOption(
                stringResource(R.string.settings_color_theme_rose), Color(0xFFB96873),
                colorTheme == AppSettings.ColorTheme.ROSE,
            ) { settings.setColorTheme(AppSettings.ColorTheme.ROSE) }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.settings_ui_size_title), style = MaterialTheme.typography.titleMedium)
            SizeStepper(uiScalePercent, settings::setUiScalePercent)
            Text(
                stringResource(R.string.settings_ui_size_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.settings_guide_size_title), style = MaterialTheme.typography.titleMedium)
            SizeStepper(guideScalePercent, settings::setGuideScalePercent)
            Text(
                stringResource(R.string.settings_guide_size_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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

        SettingsSection(stringResource(R.string.settings_section_content)) {
            Text(
                stringResource(R.string.settings_content_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            ContentToggleRow(
                title = stringResource(R.string.nav_live_tv),
                subtitle = stringResource(R.string.settings_content_live_subtitle),
                checked = liveEnabled,
                onToggle = settings::setLiveEnabled,
                onRefresh = onRefreshContent,
            )
            ContentToggleRow(
                title = stringResource(R.string.nav_movies),
                subtitle = stringResource(R.string.settings_content_movies_subtitle),
                checked = moviesEnabled,
                onToggle = settings::setMoviesEnabled,
                onRefresh = onRefreshContent,
            )
            ContentToggleRow(
                title = stringResource(R.string.nav_shows),
                subtitle = stringResource(R.string.settings_content_series_subtitle),
                checked = seriesEnabled,
                onToggle = settings::setSeriesEnabled,
                onRefresh = onRefreshContent,
            )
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
            Spacer(Modifier.height(8.dp))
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
            ToggleRow(
                title = stringResource(R.string.settings_guide_indicators_title),
                subtitle = stringResource(R.string.settings_guide_indicators_subtitle),
                checked = guideIndicators,
                onToggle = settings::setGuideIndicators,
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

        SettingsSection(stringResource(R.string.settings_section_playback)) {
            ToggleRow(
                title = stringResource(R.string.settings_subtitles_title),
                subtitle = stringResource(R.string.settings_subtitles_subtitle),
                checked = captions,
                onToggle = settings::setSubtitlesEnabled,
            )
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

        OpenSubtitlesSection(settings)

        Spacer(Modifier.height(16.dp))

        SleepTimerSection()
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
 * Optional automatic subtitles. Plenty of providers re-encode their VOD and drop every subtitle
 * track, leaving the captions toggle with nothing to select; with a key and this switch on,
 * OpenTV looks one up for films that arrive without any.
 *
 * Off by default even once a key is saved. It is an outbound request to a third party about what
 * is being watched, so it should be something the user turns on, never something that quietly
 * starts happening after an update.
 */
@Composable
private fun OpenSubtitlesSection(settings: AppSettings) {
    val context = LocalContext.current
    val savedKey by settings.openSubtitlesApiKey.collectAsState()
    val autoFetch by settings.autoFetchSubtitles.collectAsState()
    var field by remember(savedKey) { mutableStateOf(savedKey) }
    val savedMessage = stringResource(R.string.settings_opensubtitles_saved)

    SettingsSection(stringResource(R.string.settings_section_subtitles)) {
        Text(
            stringResource(R.string.settings_opensubtitles_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        RemoteTextField(
            value = field,
            onValueChange = { field = it.trim() },
            singleLine = true,
            label = { Text(stringResource(R.string.settings_opensubtitles_key_label)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = {
                settings.setOpenSubtitlesApiKey(field)
                Toast.makeText(context, savedMessage, Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.settings_opensubtitles_save)) }
            if (savedKey.isNotBlank()) {
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.settings_opensubtitles_active),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        ToggleRow(
            title = stringResource(R.string.settings_auto_subtitles),
            subtitle = stringResource(R.string.settings_auto_subtitles_desc),
            checked = autoFetch,
            onToggle = settings::setAutoFetchSubtitles,
        )
    }
}

/**
 * The UI languages OpenTV ships translations for, each labelled with its own endonym. The tag is
 * both the stored language tag and the resource qualifier (values-<tag>), so adding a language is
 * just a new `values-xx/strings.xml` plus a line here.
 */
private val OpenTvLanguages: List<Pair<String, String>> = listOf(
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
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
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
private fun SizeStepper(percent: Int, onChange: (Int) -> Unit) {
    Row(
        Modifier.padding(vertical = 4.dp),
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

@Composable
private fun ColorThemeOption(label: String, swatch: Color, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .size(20.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(swatch),
        )
        Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onToggle(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).widthIn(max = 640.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = onToggle)
    }
}

/**
 * A [ToggleRow] with a refresh button in front of the switch: toggle the content type on/off, or
 * tap refresh to re-sync it now. Only the label column toggles on tap, so the refresh button and
 * switch stay independently focusable for d-pad users.
 */
@Composable
private fun ContentToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
    onRefresh: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f)
                .widthIn(max = 640.dp)
                .clickable { onToggle(!checked) },
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        IconButton(onClick = onRefresh) {
            Icon(
                Icons.Filled.Refresh,
                contentDescription = stringResource(R.string.settings_content_refresh),
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onToggle)
    }
}
