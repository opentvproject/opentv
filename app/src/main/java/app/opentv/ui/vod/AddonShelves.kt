/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.opentv.core.ServiceLocator
import app.opentv.data.model.AddonCatalog
import app.opentv.data.model.AddonTitle
import app.opentv.data.remote.AddonException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A list of an add-on, as far as it has been fetched. */
internal data class AddonShelf(
    val titles: List<AddonTitle> = emptyList(),
    val loading: Boolean = false,
    /** Nothing comes after the last one. */
    val ended: Boolean = false,
    val problem: AddonException? = null,
) {
    val isEmpty: Boolean get() = ended && titles.isEmpty()
}

/**
 * The lists of the add-ons on Movies and Shows. They are fetched one by one as they come into sight,
 * and kept while the pages are: going back from a title finds everything where it was.
 */
internal class AddonShelves(app: Application) : AndroidViewModel(app) {

    /** A list, or the part of it for one genre, or what it has for a search. */
    data class Which(val address: String, val list: AddonCatalog, val genre: String? = null, val search: String? = null)

    private class Slot {
        val shelf = MutableStateFlow(AddonShelf())
        var openedAt = 0L
        var fetching: Job? = null

        /** How many the add-on has sent, which it counts by itself: some of them may have been the same. */
        var received = 0
    }

    private val addons = ServiceLocator.get(app).addons
    private val slots = HashMap<Which, Slot>()

    private fun slot(which: Which) = slots.getOrPut(which) { Slot() }

    fun shelf(which: Which): StateFlow<AddonShelf> = slot(which).shelf

    /** Fetches the beginning, unless that was done lately. */
    fun open(which: Which) {
        val slot = slot(which)
        val now = SystemClock.elapsedRealtime()
        if (slot.fetching?.isActive == true || (slot.openedAt != 0L && now - slot.openedAt < FRESH_MILLIS)) return
        slot.openedAt = now
        slot.received = 0
        fetch(which, slot)
    }

    fun more(which: Which) {
        val slot = slot(which)
        val shelf = slot.shelf.value
        if (slot.fetching?.isActive != true && !shelf.ended && shelf.problem == null && shelf.titles.isNotEmpty()) fetch(which, slot)
    }

    /** Tries whatever failed of one add-on once more. */
    fun retry(address: String) {
        for ((which, slot) in slots) {
            if (which.address == address && slot.shelf.value.problem != null) fetch(which, slot)
        }
    }

    /** Drops what was found for earlier searches, or is being looked for. */
    fun searching(address: String, search: String?) {
        slots.entries.removeAll { (which, slot) ->
            (which.address == address && which.search != null && which.search != search).also { if (it) slot.fetching?.cancel() }
        }
    }

    private fun fetch(which: Which, slot: Slot) {
        slot.shelf.update { it.copy(loading = true, problem = null) }
        slot.fetching = viewModelScope.launch {
            try {
                val titles = addons.titles(which.address, which.list, which.genre, which.search, slot.received)
                slot.shelf.update { shelf ->
                    val before = if (slot.received == 0) emptyList() else shelf.titles
                    val known = before.mapTo(HashSet()) { it.type to it.id }
                    val new = titles.filter { known.add(it.type to it.id) }
                    AddonShelf(before + new, ended = new.isEmpty() || !which.list.hasMore)
                }
                slot.received += titles.size
            } catch (e: AddonException) {
                slot.shelf.update { it.copy(loading = false, problem = e) }
            }
        }
    }

    private companion object {
        /** A television is on for days, and what is popular changes. */
        const val FRESH_MILLIS = 60 * 60 * 1000L
    }
}
