/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.repo.PrefixFilter
import app.opentv.data.repo.PrefixFilterUndo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Drives "Hide by prefix": pick tags, review exactly what would be hidden, then apply.
 *
 * The plan the user reviews is the plan that is applied. It is not recomputed at apply time, so a sync
 * that lands while the confirmation is open cannot widen what gets hidden.
 */
class PrefixFilterViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)
    private val catalog = graph.catalogRepository
    private val settings = graph.settings

    enum class Stage { PICK, CONFIRM, DONE }

    data class UiState(
        val loading: Boolean = true,
        val groups: List<PrefixFilter.Group> = emptyList(),
        val selected: Set<String> = emptySet(),
        val plan: PrefixFilter.Plan = PrefixFilter.Plan(emptyList(), emptyList(), emptyMap()),
        val stage: Stage = Stage.PICK,
        val applying: Boolean = false,
        val hiddenChannels: Int = 0,
        val switchedOffCategories: Int = 0,
        /** What the last filter run changed and can still undo; 0/0 when there is nothing to undo. */
        val undoChannels: Int = 0,
        val undoCategories: Int = 0,
        val undoing: Boolean = false,
        /** Channels brought back by the undo just done, for a one-line confirmation. Null otherwise. */
        val restoredChannels: Int? = null,
        /** The last Hide was refused because its undo record could not be written. */
        val saveFailed: Boolean = false,
    ) {
        val canUndo: Boolean get() = undoChannels > 0 || undoCategories > 0
    }

    private var index: PrefixFilter.Index? = null
    private var categories: List<Category> = emptyList()

    private val undoStore = PrefixFilterUndo(File(app.noBackupFilesDir, "prefix_filter_undo.txt"))

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val record = withContext(Dispatchers.IO) { undoStore.load() }
            _state.update {
                it.copy(
                    undoChannels = record?.channelIds?.size ?: 0,
                    undoCategories = record?.categoryKeys?.size ?: 0,
                )
            }
            reload()
        }
    }

    private suspend fun reload() {
        val rows = catalog.liveChannelsForPrefixFilter()
        categories = catalog.liveCategories()
        // Parsing every name is the slow part on a small device, so it happens here, off the main thread,
        // and only once: ticking a tag afterwards just compares codes against this index.
        val built = withContext(Dispatchers.Default) { PrefixFilter.index(rows, settings.offCategories.value) }
        index = built
        val groups = withContext(Dispatchers.Default) { built.groups() }
        _state.update { it.copy(loading = false, groups = groups, selected = emptySet(), plan = planFor(emptySet())) }
    }

    /** Reverses the last filter run only, then shows the restored tags in the picker again. */
    fun undo() {
        val s = _state.value
        if (s.undoing || s.applying || !s.canUndo) return
        _state.update { it.copy(undoing = true) }
        viewModelScope.launch {
            // Undoing and forgetting the record happen together or not at all. Leaving the screen half-way
            // used to keep a record of a run already undone, and a later Undo would then unhide channels
            // the user had hidden on purpose since.
            val record = withContext(NonCancellable + Dispatchers.IO) {
                undoStore.load()?.also {
                    catalog.undoPrefixFilter(it)
                    undoStore.clear()
                }
            }
            // The download of the categories just switched back on runs in the repository's own scope and
            // is not awaited, as the other screens that switch categories on do: it can take minutes, and
            // a run started meanwhile must not have its new undo record cleared when this one finishes.
            if (record != null && record.categoryKeys.isNotEmpty()) {
                viewModelScope.launch { catalog.resyncSourcesOf(record.categoryKeys) }
            }
            reload()
            _state.update {
                it.copy(
                    undoing = false,
                    stage = Stage.PICK,
                    undoChannels = 0,
                    undoCategories = 0,
                    // No record (cleared elsewhere, or unreadable): nothing was restored, so say nothing
                    // rather than "0 channels restored".
                    restoredChannels = record?.channelIds?.size,
                )
            }
        }
    }

    fun toggle(code: String) = _state.update { s ->
        val next = if (code in s.selected) s.selected - code else s.selected + code
        s.copy(selected = next, plan = planFor(next))
    }

    fun selectAll() = _state.update { s ->
        val all = s.groups.map { it.code }.toSet()
        s.copy(selected = all, plan = planFor(all))
    }

    fun clear() = _state.update { it.copy(selected = emptySet(), plan = planFor(emptySet())) }

    /** Moves to the confirmation list. Nothing is written yet. Refused while an undo is still running. */
    fun review() = _state.update {
        if (it.plan.isEmpty || it.undoing) it else it.copy(stage = Stage.CONFIRM, saveFailed = false)
    }

    fun backToPicker() = _state.update { it.copy(stage = Stage.PICK) }

    /** Writes the reviewed plan, once. */
    fun apply() {
        val s = _state.value
        if (s.applying || s.undoing || s.stage != Stage.CONFIRM || s.plan.isEmpty) return
        _state.update { it.copy(applying = true, saveFailed = false) }
        viewModelScope.launch {
            // Recorded first: if the app dies partway through, the half-applied run can still be undone.
            // If the record can't be written, nothing is hidden: a change with no way back is worse than
            // no change.
            val done = withContext(NonCancellable) {
                catalog.applyPrefixFilter(s.plan) { planned ->
                    withContext(Dispatchers.IO) { undoStore.save(planned) }
                }?.also { applied ->
                    // Then rewritten with what was really done, which can be less than planned: a category
                    // that gained a channel since the review is spared. If this write fails the first
                    // record stays; it lists nothing that was hidden or off before the run.
                    if (!applied.isEmpty) withContext(Dispatchers.IO) { undoStore.save(applied) }
                }
            }
            if (done == null) {
                _state.update { it.copy(applying = false, saveFailed = true) }
                return@launch
            }
            _state.update {
                it.copy(
                    applying = false,
                    stage = Stage.DONE,
                    hiddenChannels = done.channelIds.size,
                    switchedOffCategories = done.categoryKeys.size,
                    // Nothing done leaves the previous record, and its Undo, as it was.
                    undoChannels = if (done.isEmpty) it.undoChannels else done.channelIds.size,
                    undoCategories = if (done.isEmpty) it.undoCategories else done.categoryKeys.size,
                    restoredChannels = null,
                )
            }
        }
    }

    private fun planFor(selected: Set<String>) =
        index?.plan(categories, selected) ?: PrefixFilter.Plan(emptyList(), emptyList(), emptyMap())
}
