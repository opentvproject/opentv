/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.app.Application
import android.content.Context
import app.opentv.backup.BackupCodec
import app.opentv.backup.BackupManager
import app.opentv.core.ServiceLocator
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Profile
import app.opentv.multiview.MultiviewStore
import app.opentv.player.WatchEvent
import app.opentv.player.WatchEvent.Kind
import app.opentv.player.WatchReporter
import app.opentv.sync.SyncEngine
import app.opentv.testing.FakeHttpServer.Response
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** What lets the app into a Trakt account stays on this device, and is never written down in passing. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TraktPrivacyTest {
    private val app = RuntimeEnvironment.getApplication()

    private fun signIn(profileId: Long) = TraktAccounts(app).change(profileId) {
        TraktAccount(TraktTokens(ACCESS, REFRESH, Long.MAX_VALUE), userName = MEMBER, last = TraktResult(1, sent = 2))
    }

    @Test
    fun `neither a backup with logins nor the device sync has any of it`() = runBlocking<Unit> {
        forgetOtherTests()
        // Whatever is in the file with the settings goes into a backup. The sign-ins are not to be there.
        app.getSharedPreferences("opentv_settings", Context.MODE_PRIVATE).edit().putString("some_setting", "is-in-the-backup").commit()
        val graph = ServiceLocator.Graph(app)
        val profileId = graph.profiles.insert(Profile(name = "Ada"))
        graph.playbackPositions.upsert(PlaybackPosition.watched(profileId, "movie:1", 1_000))
        signIn(profileId)
        val engine = SyncEngine(graph)
        val bundle = engine.encode(engine.gather())
        val backups = BackupManager(
            db = graph.database, settings = graph.settings, epg = graph.epgRepository,
            pendingFile = File(app.cacheDir, "pending.json"), syncCatalogue = {}, armReminder = {},
            vodState = object : BackupManager.VodState {
                override suspend fun gather() = bundle
                override suspend fun apply(bundleJson: String) = Unit
            },
            multiviews = MultiviewStore.get(app),
        )
        val backup = BackupCodec.encode(backups.export(includeCredentials = true))
        assertThat(backup).contains("Ada")
        assertThat(backup).contains("is-in-the-backup")
        for ((what, text) in listOf("bundle" to bundle, "backup" to backup)) for (secret in listOf(ACCESS, REFRESH, MEMBER)) {
            assertWithMessage(what).that(text).doesNotContain(secret)
        }
        graph.database.close()
    }

    @Test
    fun `nothing that goes wrong puts it in the log`() = runBlocking<Unit> {
        ShadowLog.clear()
        val rig = TraktRig(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        signIn(1)
        val dune = rig.film("Dune (2021)")
        rig.played(dune, percent = 99)
        // An answer of each kind, and every one of them repeats what it was sent.
        val answers = listOf(200, 201, 400, 401, 403, 404, 409, 420, 422, 423, 500)
        for (code in answers) {
            rig.trakt.instead = { Response(code, """{"access_token":"$ACCESS","refresh_token":"$REFRESH","x":${it.body.ifEmpty { "null" }} oops""") }
            val trakt = Trakt(app, rig.trakt.config, rig.http, rig.db, rig.catalog, scope, now = { rig.now }, postGapMillis = 0)
            signIn(1)
            val before = rig.trakt.requests.size
            WatchReporter(scope, listOf(trakt.listener)).marked(dune, 1, watched = true)
            runCatching { trakt.listener.onWatch(WatchEvent(Kind.STOP, dune, 1, "s", 99_000, 100_000)) }
                .exceptionOrNull()?.let { assertWithMessage("$code").that(it.stackTraceToString()).doesNotContain("secret") }
            trakt.syncSoon(1)
            val last = withTimeout(20_000) { trakt.status(1).first { !it!!.syncing && it.last?.atMillis != 1L } }
            assertThat(last.toString()).doesNotContain("secret")
            assertThat(trakt.signIn(1).toList().toString()).doesNotContain("secret")
            trakt.signOut(1)
            withTimeout(20_000) { while (rig.trakt.requests.drop(before).none { it.path == "/oauth/revoke" || code == 401 || code == 400 }) delay(10) }
        }
        delay(200)
        val said = ShadowLog.getLogs().joinToString("\n") { "${it.tag} ${it.msg} ${it.throwable?.stackTraceToString()}" }
        assertThat(said).contains("Trakt")
        assertThat(said).doesNotContain("secret")
        scope.cancel()
        rig.close()
    }

    private companion object {
        const val ACCESS = "secret-access"
        const val REFRESH = "secret-refresh"
        const val MEMBER = "ada_at_trakt"
    }
}
