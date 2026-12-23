/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sync

import android.app.Application
import app.opentv.backup.BackupCodec
import app.opentv.backup.BackupManager
import app.opentv.backup.NasBackups
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.recording.NfsConfig
import app.opentv.testing.FakeNfs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Several devices that meet on a NAS. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class NasSyncTest {
    private val graph = ServiceLocator.get(RuntimeEnvironment.getApplication())
    private val settings = graph.settings
    private val nas = FakeNfs()

    @After
    fun tearDown() = runBlocking<Unit> {
        settings.setNfs(NfsConfig("", "", "OpenTV", ""))
        settings.setRecordingTarget(AppSettings.RecordingTarget.INTERNAL)
        settings.setSmbConfig("", "", "", "", "")
        graph.recordingRepository.all().forEach { graph.recordingRepository.delete(it.id) }
        nas.close()
    }

    private fun setUp() = settings.setNfs(NfsConfig(nas.host, "/volume1/video", "TV", ""))

    @Test
    fun `devices leave what they have watched for each other, and their recordings`() = runBlocking<Unit> {
        assertThat(NasSync(graph).sync()).isEqualTo(NasSync.Result.NotConfigured)
        setUp()
        assertThat(NasSync(graph).sync()).isEqualTo(NasSync.Result.Success(merged = 0, peers = 0))
        val own = "${settings.syncDeviceId}.json"
        assertThat(nas.names("TV/OpenTV/sync")).containsExactly(own)

        val recording = "nfs://${nas.host}/%2Fvolume1%2Fvideo/TV/News.ts"
        val engine = SyncEngine(graph)
        val theirs = engine.decode(nas.file("TV/OpenTV/sync/$own")!!.decodeToString()).copy(
            recordings = listOf(SyncRecording(filePath = recording, title = "News", channelName = "Harbour", streamUrl = "", userAgent = "", sizeBytes = 5)),
        )
        nas.put("TV/OpenTV/sync/another.json", engine.encode(theirs).toByteArray())
        nas.put("TV/OpenTV/sync/broken.json", "{".toByteArray())

        assertThat(NasSync(graph).sync()).isEqualTo(NasSync.Result.Success(merged = 1, peers = 1))
        assertThat(graph.recordingRepository.all().map { it.filePath }).containsExactly(recording)
        // Handed on, for a third one.
        assertThat(NasSync(graph).sync()).isEqualTo(NasSync.Result.Success(merged = 0, peers = 1))
        assertThat(nas.file("TV/OpenTV/sync/$own")!!.decodeToString()).contains(recording)

        nas.refuses = true
        assertThat(NasSync(graph).sync()).isInstanceOf(NasSync.Result.Failed::class.java)
    }

    @Test
    fun `backups are saved on the NAS, and found there by every device`() = runBlocking<Unit> {
        assertThat(NasBackups(settings).isSetUp).isFalse()
        setUp()
        val backups = NasBackups(settings)
        assertThat(backups.list()).isEmpty()

        val text = BackupCodec.encode(BackupManager.from(RuntimeEnvironment.getApplication()).export(includeCredentials = false))
        val first = backups.save(text, "Ada's TV / Küche", 1_798_000_000_000)
        val second = backups.save(text, "Телевизор", 1_798_100_000_000)
        assertThat(first).endsWith(" Ada s TV Küche.json")
        assertThat(backups.list()).containsExactly(second, first).inOrder()
        assertThat(BackupCodec.encode(backups.read(first))).isEqualTo(text)
    }

    /** Recordings on the one go on to be played when new ones go to the other. */
    @Test
    fun `the share that recordings go to is the one that is used`() {
        settings.setSmbConfig("smb.invalid", "video", "", "", "")
        setUp()
        assertThat(app.opentv.recording.Nas.config(settings)).isInstanceOf(app.opentv.recording.SmbConfig::class.java)
        settings.setRecordingTarget(AppSettings.RecordingTarget.NFS)
        assertThat(app.opentv.recording.Nas.config(settings)).isEqualTo(settings.nfs.value)
        settings.setSmbConfig("", "", "", "", "")
        settings.setRecordingTarget(AppSettings.RecordingTarget.INTERNAL)
        assertThat(app.opentv.recording.Nas.config(settings)).isEqualTo(settings.nfs.value)
    }
}
