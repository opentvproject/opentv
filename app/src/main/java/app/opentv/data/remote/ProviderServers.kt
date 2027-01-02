/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import android.util.Log
import app.opentv.data.model.Source
import app.opentv.data.model.servers
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Which server is asked of a provider that has several for the same login (#303).
 *
 * They are one provider, with one list and one guide. All that is stored has the address of the first in it,
 * whichever is in use. So favourites, what has been watched and booked recordings stay as they are when another
 * takes over, and nothing has to be loaded again. Only what goes out is sent to the one in use: see [inUse] and [at].
 *
 * It stays in use until it fails. Then all of them are asked, and the first to let us in is used from there on.
 */
class ProviderServers(
    private val memory: Memory,
    /** The time in milliseconds, from any point on. */
    private val clock: () -> Long,
    /** Whether the server at [Source.url] answers, and takes the login. It has to have made up its mind after some seconds. */
    private val letsIn: suspend (Source) -> Boolean,
) {
    /** Keeps which server is in use, by the provider's id. */
    interface Memory {
        operator fun get(sourceId: Long): String?
        operator fun set(sourceId: Long, server: String?)
    }

    private val turns = ConcurrentHashMap<Long, Mutex>()

    /** When each provider's servers were last asked. */
    private val askedAt = ConcurrentHashMap<Long, Long>()

    /** [source] with the address of the server to ask. */
    fun inUse(source: Source): Source {
        if (source.otherUrls == null) return source
        val server = memory[source.id] ?: return source
        return if (server in source.servers) source.copy(url = server) else source
    }

    /** Where the stream stored under [address] is to be had now. */
    fun at(source: Source, address: String): String {
        if (source.otherUrls == null) return address
        val from = source.servers.map { it.trimEnd('/') }.filter { address.startsWith("$it/") }.maxByOrNull { it.length } ?: return address
        return inUse(source).url.trimEnd('/') + address.substring(from.length)
    }

    /**
     * To be called when something has gone wrong with the server at [failed]. If that is because it is gone, looks for
     * another that isn't. True if there is another one in use now.
     */
    suspend fun goOn(source: Source, failed: String): Boolean {
        // One that isn't stored yet has each of its servers tried out by hand.
        if (source.otherUrls == null || source.id == 0L) return false
        return turns.getOrPut(source.id) { Mutex() }.withLock {
            val current = inUse(source).url
            // Someone else has noticed it in the meantime.
            if (current != failed) return@withLock true
            // A channel that is off the air isn't the server's fault, and is tried more than once.
            if (askedAt[source.id]?.let { clock() - it < ASK_AGAIN_MILLIS } == true) return@withLock false
            val found = firstToAnswer(source, current)
            askedAt[source.id] = clock()
            if (found == null || found == current) return@withLock false
            Log.i(TAG, "Provider ${source.id} goes on with server ${source.servers.indexOf(found) + 1} of ${source.servers.size}")
            memory[source.id] = found
            true
        }
    }

    /** Begins with the first again: the servers of a provider were changed, or the provider is gone. */
    fun forget(sourceId: Long) {
        memory[sourceId] = null
        askedAt -= sourceId
    }

    /** Makes sure of the one in use, before something that can't go on with another by itself. */
    suspend fun check(source: Source) {
        goOn(source, inUse(source).url)
    }

    /** The first of them that lets us in. Null if none does: then it is rather this device that has no connection. */
    private suspend fun firstToAnswer(source: Source, current: String): String? = coroutineScope {
        val answers = Channel<Answer>(Channel.UNLIMITED)
        fun ask(server: String) = launch {
            answers.send(Answer(server.takeIf { letsIn(source.copy(url = it, otherUrls = null)) }))
        }
        val others = source.servers.filter { it != current }
        var awaited = 1 + others.size
        // It should stay in use as long as it is there, even if it isn't the fastest.
        val own = ask(current)
        withTimeoutOrNull(HEAD_START_MILLIS) { own.join() }
        var found: String? = null
        answers.tryReceive().getOrNull()?.let {
            awaited--
            found = it.server
        }
        if (found == null) others.forEach(::ask)
        while (found == null && awaited-- > 0) found = answers.receive().server
        coroutineContext.cancelChildren()
        found
    }

    /** [server] has let us in. Null if one hasn't. */
    private class Answer(val server: String?)

    companion object {
        private const val TAG = "ProviderServers"
        private const val HEAD_START_MILLIS = 1_500L
        private const val ASK_AGAIN_MILLIS = 10_000L

        /** For as long as the app runs, and no longer. */
        fun forNow(): Memory = object : Memory {
            private val used = ConcurrentHashMap<Long, String>()
            override fun get(sourceId: Long) = used[sourceId]
            override fun set(sourceId: Long, server: String?) {
                if (server == null) used -= sourceId else used[sourceId] = server
            }
        }
    }
}
