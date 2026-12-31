/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import android.app.Application
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.StreamKind
import app.opentv.data.model.shownName
import app.opentv.data.repo.GuideSearch
import app.opentv.reminders.Reminders
import app.opentv.ui.rememberWayBack
import app.opentv.ui.reminders.rememberNotificationPermissionAsker
import coil3.compose.AsyncImage
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Guide search: programmes, not channels. Its own small view model so the channel search, which
 * runs on every keystroke against the channel table only, is untouched by the heavier guide scan.
 */
class GuideSearchViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)
    private val input = MutableStateFlow("")

    fun setQuery(text: String) { input.value = text }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    val results: StateFlow<List<GuideSearch.Hit>> =
        input.map { it.trim() }
            // A little longer than the channel search: this one scans the guide.
            .debounce(300)
            .distinctUntilChanged()
            .combine(graph.catalogRepository.observeVisible(), ::Pair)
            .combine(combine(graph.settings.searchIncludeHidden, graph.catalogRepository.observeHiddenLanguages(StreamKind.LIVE), ::Pair), ::Pair)
            .flatMapLatest { (search, hidden) ->
                val (q, visible) = search
                val (includeHidden, languages) = hidden
                var found = emptyList<GuideSearch.Hit>()
                graph.epgRepository.searchProgrammes(q, System.currentTimeMillis(), visible, includeHidden = includeHidden, languages = languages)
                    .onEach { found = it }
                    .catch { emit(found) }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}

/**
 * One programme in the results. On now: OK watches the channel. Later: OK offers a reminder (or an
 * auto-switch), or watching the channel now.
 */
@Composable
fun GuideSearchRow(hit: GuideSearch.Hit, onWatch: (Channel) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val askNotifications = rememberNotificationPermissionAsker()
    var focused by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val wayBack = rememberWayBack()
    val programme = hit.programme
    val now = System.currentTimeMillis()
    val live = programme.isLiveAt(now)

    Row(
        Modifier
            .fillMaxWidth()
            .focusRequester(wayBack.focus)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
            .then(
                if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp))
                else Modifier,
            )
            .clickable { if (live) { wayBack.leave(); onWatch(hit.channel) } else menuOpen = true }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = hit.channel.logoUrl,
            contentDescription = null,
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(programme.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (live) stringResource(R.string.guide_search_on_now, hit.channel.shownName)
                else stringResource(R.string.guide_search_when, airingLabel(programme.startUtcMillis, now), hit.channel.shownName),
                style = MaterialTheme.typography.bodyMedium,
                color = if (live) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            programme.description?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    if (menuOpen) {
        fun remind(autoTune: Boolean) {
            menuOpen = false
            askNotifications()
            scope.launch {
                val booked = Reminders.book(context, hit.channel, programme, autoTune)
                Toast.makeText(
                    context,
                    if (booked) context.getString(R.string.guide_reminder_set, programme.title)
                    else context.getString(R.string.guide_search_already_reminded),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        Dialog(onDismissRequest = { menuOpen = false }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 480.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(20.dp),
            ) {
                Text(programme.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    stringResource(R.string.guide_search_when, airingLabel(programme.startUtcMillis, now), hit.channel.shownName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                programme.description?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(14.dp))
                RecordActionRow(stringResource(R.string.guide_remind_me), primary = true) { remind(autoTune = false) }
                RecordActionRow(stringResource(R.string.guide_auto_switch)) { remind(autoTune = true) }
                RecordActionRow(stringResource(R.string.guide_watch_channel)) {
                    menuOpen = false
                    onWatch(hit.channel)
                }
                RecordActionRow(stringResource(R.string.common_cancel)) { menuOpen = false }
            }
        }
    }
}

/** "21:00" today, "Tue 21:00" on another day: what a viewer needs to tell two airings apart. */
private fun airingLabel(startUtcMillis: Long, nowMillis: Long): String {
    val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(startUtcMillis))
    val a = Calendar.getInstance().apply { timeInMillis = startUtcMillis }
    val b = Calendar.getInstance().apply { timeInMillis = nowMillis }
    val sameDay = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    if (sameDay) return time
    val day = java.text.SimpleDateFormat("EEE", java.util.Locale.getDefault()).format(Date(startUtcMillis))
    return "$day $time"
}
