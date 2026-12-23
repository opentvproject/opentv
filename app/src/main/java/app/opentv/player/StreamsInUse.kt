/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import java.util.IdentityHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The addresses being played, recorded or cast at this moment.
 *
 * A media server keeps a tuner busy for every live channel it has opened, until it is told that
 * nobody needs it any more. No single part of the app knows that: the guide hands its picture over
 * to the full-screen player, and a recording may still be running after both have gone. So each
 * says here what it is using.
 */
object StreamsInUse {
    private val byUser = IdentityHashMap<Any, String>()
    private val _urls = MutableStateFlow<Set<String>>(emptySet())
    val urls: StateFlow<Set<String>> = _urls.asStateFlow()

    /** [user] is using [url] from now on, instead of whatever it used before; null for nothing. */
    fun set(user: Any, url: String?) = synchronized(byUser) {
        if (url == null) byUser.remove(user) else byUser[user] = url
        _urls.value = byUser.values.toSet()
    }

    /** Runs [block], which uses [url] until it returns. */
    inline fun <T> during(url: String, block: () -> T): T {
        val user = Any()
        set(user, url)
        return try {
            block()
        } finally {
            set(user, null)
        }
    }
}
