/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.parser.LanguageDetector
import app.opentv.data.repo.LanguageFilter
import app.opentv.ui.ScreenHeader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

class LanguageFilterViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)
    val hidden: StateFlow<Set<String>> = graph.settings.hiddenLanguages

    private val _stats = MutableStateFlow<List<LanguageFilter.Stat>?>(null)
    val stats: StateFlow<List<LanguageFilter.Stat>?> = _stats.asStateFlow()

    init {
        viewModelScope.launch {
            val found = runCatching { graph.catalogRepository.languageCensus() }.getOrDefault(emptyList())
            // One that was hidden once still needs its switch when nothing in it is left.
            val gone = hidden.value - found.mapTo(HashSet()) { it.language }
            _stats.value = found + gone.sorted().map { LanguageFilter.Stat(it, channels = 0, movies = 0, shows = 0, samples = emptyList()) }
        }
    }

    fun setHidden(language: String, hidden: Boolean) = graph.settings.setLanguageHidden(language, hidden)
}

/**
 * Hide channels, movies and shows by language. A standing rule, not a one-off: it applies to content that
 * syncs in later too, and switching a language back on restores everything at once.
 */
@Composable
fun LanguageFilterScreen(
    onBack: () -> Unit,
    viewModel: LanguageFilterViewModel = viewModel(),
) {
    val stats by viewModel.stats.collectAsState()
    val hidden by viewModel.hidden.collectAsState()
    BackHandler { onBack() }

    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp)) {
        ScreenHeader(
            stringResource(R.string.language_filter_title),
            icon = Icons.Filled.Language,
            subtitle = stringResource(R.string.language_filter_subtitle),
        ) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }
        Spacer(Modifier.height(16.dp))

        val rows = stats
        when {
            rows == null -> Text(
                stringResource(R.string.language_filter_loading),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            rows.isEmpty() -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.language_filter_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(
                Modifier.fillMaxWidth().weight(1f).widthIn(max = 760.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(rows, key = { it.language }) { stat ->
                    LanguageRow(stat, hidden = LanguageDetector.isHidden(stat.language, hidden)) {
                        viewModel.setHidden(stat.language, it)
                    }
                }
            }
        }
    }
}

/** The name of a language, or of a script, that [LanguageDetector] came up with. */
@Composable
internal fun languageLabel(code: String): String = when (code) {
    LanguageDetector.SCRIPT_CYRILLIC -> stringResource(R.string.language_filter_script_cyrillic)
    LanguageDetector.SCRIPT_ARABIC -> stringResource(R.string.language_filter_script_arabic)
    LanguageDetector.SCRIPT_HAN -> stringResource(R.string.language_filter_script_han)
    // Locale lookups are not free and a recomposition happens on every focus move; the name cannot change.
    else -> remember(code) {
        Locale(code).getDisplayLanguage(Locale.getDefault())
            .replaceFirstChar { it.titlecase(Locale.getDefault()) }
            .ifBlank { code }
    }
}

@Composable
private fun LanguageRow(stat: LanguageFilter.Stat, hidden: Boolean, onHiddenChange: (Boolean) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.hasFocus }
            // Always present, only its colour changes: a modifier chain that changes shape on focus
            // re-lays out the row on every D-pad move (docs/ARCHITECTURE.md, focus rules).
            .border(
                2.dp,
                if (focused) MaterialTheme.colorScheme.primary else Color.Transparent,
                RoundedCornerShape(12.dp),
            ),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(languageLabel(stat.language), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                // Films and shows are only there once somebody has wanted to see some: no "0" as long as nobody has.
                val counts = listOf(
                    R.string.language_filter_channels to stat.channels,
                    R.string.language_filter_movies to stat.movies,
                    R.string.language_filter_shows to stat.shows,
                ).filter { (_, count) -> count > 0 }.map { (label, count) -> stringResource(label, count) }
                if (counts.isNotEmpty()) {
                    Text(
                        counts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (stat.samples.isNotEmpty()) {
                    Text(
                        remember(stat.samples) { stat.samples.joinToString(" · ") },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            // Switch on = shown, matching the category screen.
            Switch(checked = !hidden, onCheckedChange = { onHiddenChange(!it) })
        }
    }
}
