/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.backup

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Putting a backup back, from the question whether to until its report. It isn't part of the page that a
 * backup was chosen on, because that can go: by Back, by turning the phone, or on a first run by the
 * first provider that comes back, which opens Home. Half a restore is worse than none.
 */
class Restores(private val scope: CoroutineScope, private val manager: () -> BackupManager) {

    sealed interface State {
        data object None : State

        /** The viewer sees what [file] holds, and says whether to. [copy]: it came straight from another device. */
        data class Asking(val file: BackupFile, val copy: Boolean) : State
        data object Running : State

        /** The app has to start again now, because it reads its settings when it starts. */
        data class Done(val report: BackupManager.RestoreReport, val copy: Boolean) : State
        data object Failed : State
    }

    private val _state = MutableStateFlow<State>(State.None)
    val state: StateFlow<State> = _state.asStateFlow()

    fun offer(file: BackupFile, copy: Boolean = false) {
        if (_state.value !is State.Running && _state.value !is State.Done) _state.value = State.Asking(file, copy)
    }

    fun go() {
        val (file, copy) = _state.value as? State.Asking ?: return
        _state.value = State.Running
        scope.launch {
            _state.value = try {
                State.Done(manager().restore(file), copy)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                State.Failed
            }
        }
    }

    /** No to the question, or the bad news has been read. */
    fun close() {
        if (_state.value is State.Asking || _state.value == State.Failed) _state.value = State.None
    }
}
