/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.work.SyncWorker
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every go at the background refresh downloads all there is, so it has to be worth another. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class RefreshRetryTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val sources get() = ServiceLocator.get(app).database.sources()
    private val added = mutableListOf<Long>()

    /** Nothing answers at any of these. */
    private suspend fun add(kind: SourceKind) {
        added += sources.insert(
            Source(
                name = kind.name, kind = kind, url = "http://127.0.0.1:9", username = "u", password = "p",
                authToken = "t", serverId = "1", serverUserId = "2",
            ),
        )
    }

    /** The database outlives a test, and a provider that another one left in it would count here. */
    @Before
    fun setUp() = runBlocking<Unit> { withContext(Dispatchers.IO) { ServiceLocator.get(app).database.clearAllTables() } }

    @After
    fun tidyUp() = runBlocking<Unit> { added.forEach { sources.delete(it) } }

    @Test
    fun `a server or tuner at home that is out of reach is left for the next time`() = runBlocking<Unit> {
        add(SourceKind.JELLYFIN)
        add(SourceKind.EMBY)
        add(SourceKind.HDHOMERUN)
        assertThat(SyncWorker.refreshAll(app)).isTrue()
    }

    @Test
    fun `a provider that is out of reach is worth another go`() = runBlocking<Unit> {
        add(SourceKind.JELLYFIN)
        add(SourceKind.XTREAM)
        assertThat(SyncWorker.refreshAll(app)).isFalse()
    }
}
