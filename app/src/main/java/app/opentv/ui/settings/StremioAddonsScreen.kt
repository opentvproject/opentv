/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import app.opentv.ui.ScreenHeader
import android.app.Application
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import app.opentv.ui.RemoteTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Addon
import app.opentv.data.model.AddonKind
import app.opentv.data.remote.AddonException
import app.opentv.data.remote.AddonProblem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class StremioAddonsViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)

    val addons: StateFlow<List<Addon>> = graph.addons.all

    init {
        // One that was set up long ago hasn't been asked yet what it has.
        viewModelScope.launch { graph.addons.look() }
    }

    sealed interface Status {
        data object Idle : Status
        data object Checking : Status
        data class Added(val addon: Addon) : Status
        data class Failed(val problem: AddonProblem) : Status
    }

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Asks the add-on at a pasted address what it is, and sets it up if there is one. */
    fun add(typed: String) {
        if (typed.isBlank() || _status.value == Status.Checking) return
        _status.value = Status.Checking
        viewModelScope.launch {
            _status.value = try {
                Status.Added(graph.addons.add(typed))
            } catch (e: AddonException) {
                Status.Failed(e.problem)
            }
        }
    }

    fun remove(addon: Addon) = graph.addons.remove(addon.address)

    fun clearStatus() { _status.value = Status.Idle }
}

/**
 * Manage Stremio add-ons: paste a manifest URL, it's validated against the live add-on and stored
 * on-device. OpenTV bundles none and points at none — the user brings their own. A short note makes
 * the debrid model explicit: the key lives in the add-on's own personalised URL, not in OpenTV.
 */
@Composable
fun StremioAddonsScreen(onBack: () -> Unit) {
    val viewModel: StremioAddonsViewModel = viewModel()
    val addons by viewModel.addons.collectAsState()
    val status by viewModel.status.collectAsState()
    var input by remember { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current

    // Clear the field once an add-on validates and is stored — done as an effect, not during
    // composition, so it's a single clean side effect rather than a write mid-layout.
    LaunchedEffect(status) {
        if (status is StremioAddonsViewModel.Status.Added) {
            input = ""
            keyboard?.hide()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        ScreenHeader(stringResource(R.string.settings_addons_title)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.addons_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(max = 760.dp),
        )

        Spacer(Modifier.height(16.dp))

        RemoteTextField(
            value = input,
            onValueChange = {
                input = it
                if (status !is StremioAddonsViewModel.Status.Idle) viewModel.clearStatus()
            },
            label = { Text(stringResource(R.string.addons_url_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            onSubmit = { viewModel.add(input) },
            modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
        )

        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            // Never switched off, or a remote's highlight would be gone once the field is emptied.
            Button(onClick = { viewModel.add(input) }) { Text(stringResource(R.string.addons_add)) }
            Spacer(Modifier.width(14.dp))
            when (val s = status) {
                is StremioAddonsViewModel.Status.Checking -> {
                    CircularProgressIndicator(modifier = Modifier.height(20.dp).width(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.addons_checking), style = MaterialTheme.typography.bodyMedium)
                }
                is StremioAddonsViewModel.Status.Added ->
                    Text(
                        whatNext(s.addon),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.widthIn(max = 620.dp),
                    )
                is StremioAddonsViewModel.Status.Failed ->
                    Text(
                        stringResource(
                            when (s.problem) {
                                AddonProblem.UNREACHABLE -> R.string.addons_no_answer
                                else -> R.string.addons_invalid
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.widthIn(max = 620.dp),
                    )
                StremioAddonsViewModel.Status.Idle -> {}
            }
        }

        Spacer(Modifier.height(20.dp))

        if (addons.isEmpty()) {
            Text(
                stringResource(R.string.addons_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.widthIn(max = 760.dp),
            ) {
                items(addons, key = { it.address }) { addon ->
                    AddonRow(addon = addon, onRemove = { viewModel.remove(addon) })
                }
            }
        }
    }
}

/** Where to find what was just added, as it is nowhere on this page. */
@Composable
private fun whatNext(addon: Addon): String {
    val pages = addon.pages().map { stringResource(it) }
    return when {
        addon.manifest?.needsSetUp == true -> stringResource(R.string.addons_needs_setup, addon.name)
        pages.isEmpty() -> stringResource(R.string.addons_added, addon.name)
        else -> stringResource(R.string.addons_added_browse, addon.name, pages.joinToString(" / "))
    }
}

/** The pages an add-on can be chosen on. */
private fun Addon.pages(): List<Int> = AddonKind.entries.filter { lists(it).isNotEmpty() || searchable(it).isNotEmpty() }
    .map { if (it == AddonKind.MOVIES) R.string.nav_movies else R.string.nav_shows }

@Composable
private fun AddonRow(addon: Addon, onRemove: () -> Unit) {
    Card {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(addon.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    // Not the whole address, which can have a key in it.
                    addon.address.toHttpUrlOrNull()?.host.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val has = listOfNotNull(
                    stringResource(R.string.addons_has_lists, addon.pages().map { stringResource(it) }.joinToString(" / "))
                        .takeIf { addon.pages().isNotEmpty() },
                    stringResource(R.string.addons_has_streams).takeIf { addon.manifest?.offers("stream") == true },
                )
                if (has.isNotEmpty()) {
                    Text(
                        has.joinToString("  ·  "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton(onClick = onRemove) { Text(stringResource(R.string.common_remove)) }
        }
    }
}

