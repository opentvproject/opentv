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
import app.opentv.trakt.TraktSignInState
import app.opentv.trakt.TraktStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Drives the Trakt page, for the profile that is in use when it opens. */
class TraktViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)
    private val trakt = graph.trakt
    private val profileId = graph.settings.activeProfileId.value

    data class Page(
        /** Null when nobody is signed in. */
        val status: TraktStatus?,
        /** Under way, or how it ended. Null when the viewer isn't signing in. */
        val signIn: TraktSignInState?,
        /** Whose account this is. Null when there is only one profile, and so no question. */
        val profileName: String?,
    )

    private val signIn = MutableStateFlow<TraktSignInState?>(null)
    private var signingIn: Job? = null

    /** Null for the moment it takes to look. */
    val page: StateFlow<Page?> =
        combine(trakt?.status(profileId) ?: emptyFlow(), signIn, graph.profiles.observeAll()) { status, signIn, profiles ->
            Page(status, signIn, profiles.takeIf { it.size > 1 }?.find { it.id == profileId }?.name)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun signIn() {
        val trakt = trakt ?: return
        signingIn?.cancel()
        signingIn = viewModelScope.launch {
            trakt.signIn(profileId).collect { state -> signIn.value = state.takeIf { it != TraktSignInState.SignedIn } }
        }
    }

    fun cancelSignIn() {
        signingIn?.cancel()
        signIn.value = null
    }

    fun signOut() { trakt?.signOut(profileId) }
    fun syncNow() { trakt?.syncSoon(profileId) }
    fun setSend(on: Boolean) { trakt?.setSend(profileId, on) }
    fun setBringIn(on: Boolean) { trakt?.setBringIn(profileId, on) }
}
