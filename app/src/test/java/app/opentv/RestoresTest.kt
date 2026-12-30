/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import app.opentv.backup.BackupFile
import app.opentv.backup.BackupPref
import app.opentv.backup.BackupSource
import app.opentv.backup.NasBackups
import app.opentv.backup.BackupFallback
import app.opentv.backup.Restores
import app.opentv.core.ServiceLocator
import app.opentv.data.model.SourceKind
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class RestoresTest {

    private val graph = ServiceLocator.get(RuntimeEnvironment.getApplication())

    // Switched off, so that nothing is asked of it.
    private val file = BackupFile(
        createdAtMillis = 1,
        sources = listOf(BackupSource(ref = 1, name = "Quay", kind = SourceKind.XTREAM, url = "http://quay.invalid", enabled = false)),
        preferences = mapOf("smb_host" to BackupPref("string", JsonPrimitive("nas.invalid"))),
    )

    @After
    fun tidy() = runBlocking<Unit> {
        graph.settings.setSmbConfig("", "", "", "", "")
        // A restore puts the built-in guides in, switched off, and the next test takes one of them for its own.
        ServiceLocator.resetForTests()
    }

    @Test
    fun `it is asked about first, then done, and says what it did`() = runBlocking<Unit> {
        val restores = Restores(graph.scope) { app.opentv.backup.BackupManager.from(RuntimeEnvironment.getApplication()) }
        restores.go()
        assertThat(restores.state.value).isEqualTo(Restores.State.None)

        restores.offer(file, copy = true)
        assertThat(restores.state.value).isEqualTo(Restores.State.Asking(file, copy = true))
        restores.close()
        assertThat(restores.state.value).isEqualTo(Restores.State.None)
        assertThat(graph.database.sources().observeAll().first()).isEmpty()

        restores.offer(file)
        restores.go()
        val done = withTimeout(20_000) { restores.state.first { it is Restores.State.Done } } as Restores.State.Done
        assertThat(done.report.providersAdded).isEqualTo(1)
        assertThat(graph.database.sources().observeAll().first().map { it.name }).containsExactly("Quay")
        // The app has to start again now. Until it has, nothing else is put back, and the report stays.
        restores.offer(file)
        restores.close()
        assertThat(restores.state.value).isEqualTo(done)
    }

    @Test
    fun `a failure is told and can be put away`() = runBlocking<Unit> {
        val restores = Restores(graph.scope) { error("no room") }
        restores.offer(file)
        restores.go()
        withTimeout(20_000) { restores.state.first { it == Restores.State.Failed } }
        restores.close()
        assertThat(restores.state.value).isEqualTo(Restores.State.None)
    }

    @Test
    fun `a backup on the share is named after its device and its time`() {
        val name = NasBackups.fileName("Lounge/TV: \"big\" one", 1_766_491_200_000)
        assertThat(name).matches("opentv-backup-20[0-9-]{8}-[0-9]{4} Lounge TV big one[.]json")
        assertThat(BackupFallback.isBackupName(name)).isTrue()
        assertThat(NasBackups.fileName("???", 0)).matches("opentv-backup-19[0-9-]{8}-[0-9]{4}[.]json")
    }
}
