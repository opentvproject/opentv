/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import androidx.test.core.app.ApplicationProvider
import app.opentv.R
import app.opentv.backup.BackupCodec
import app.opentv.backup.BackupFile
import app.opentv.backup.BackupSource
import app.opentv.backup.Restores
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.SourceKind
import app.opentv.pairing.LanAddress
import app.opentv.testing.AppDriver
import app.opentv.testing.ComposeScreen
import app.opentv.trakt.forgetOtherTests
import app.opentv.ui.onboarding.AddSourceScreen
import app.opentv.ui.settings.RestoreDialogs
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Restoring a backup before there is any provider, from the first page of a phone or a television (#150). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w411dp-h891dp")
class FirstPageRestoreTest {

    @get:Rule val screen = ComposeScreen()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(app)

    // Switched off, so that nothing is asked of it.
    private val backup = BackupCodec.encode(
        BackupFile(
            createdAtMillis = 1,
            sources = listOf(BackupSource(ref = 1, name = "Quay", kind = SourceKind.XTREAM, url = "http://quay.invalid", enabled = false)),
        ),
    )

    @Before
    fun setUp() = forgetOtherTests()

    @After
    fun tearDown() = ServiceLocator.resetForTests()

    private fun says(id: Int) = app.getString(id) in screen.texts()

    /** One of the places where the app looks for backups itself on a TV box that has no file picker. */
    private fun save(text: String) = File(app.filesDir, "backups").apply { mkdirs() }.resolve(NAME).writeText(text)

    private fun open(empty: Boolean = true) {
        val sources = SourcesViewModel(app)
        screen.show {
            AddSourceScreen(sources, onFinished = {}, onCopy = if (empty) ({}) else null)
            RestoreDialogs(graph.restores)
        }
    }

    private fun choose() {
        screen.press(app.getString(R.string.restore_backup))
        screen.until("the backups") { NAME in screen.texts() }
        screen.press(NAME)
    }

    @Test
    fun `it is chosen, asked about and put back on the first page`() {
        save(backup)
        open()
        choose()
        screen.until("the question") { says(R.string.backup_restore_confirm_title) }
        screen.press(app.getString(R.string.backup_restore_button))
        screen.until("the report") { says(R.string.backup_restored_title) }
        assertThat(runBlocking { graph.database.sources().observeAll().first() }.map { it.name }).containsExactly("Quay")
    }

    @Test
    fun `a file that is none is told about, and the page stays`() {
        save("[]")
        open()
        choose()
        screen.until("what is wrong") { says(R.string.backup_not_a_backup) }
        assertThat(graph.restores.state.value).isEqualTo(Restores.State.None)
        screen.press(app.getString(R.string.common_done))
        assertThat(says(R.string.onboarding_add_provider_title)).isTrue()
        assertThat(says(R.string.restore_backup)).isTrue()
    }

    @Test
    fun `a phone opens its file picker`() {
        val picker = ComponentName("com.android.documentsui", "com.android.documentsui.picker.PickActivity")
        shadowOf(app.packageManager).run {
            addActivityIfNotPresent(picker)
            addIntentFilterForActivity(
                picker,
                IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addDataType("*/*")
                },
            )
        }
        val file = Uri.parse("content://documents.invalid/backup")
        shadowOf(app.contentResolver).registerInputStream(file, backup.byteInputStream())
        open()
        screen.press(app.getString(R.string.restore_backup))
        val asked = shadowOf(screen.activity).nextStartedActivityForResult
        assertThat(asked.intent.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT)
        shadowOf(screen.activity).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(file))
        screen.until("the question") { says(R.string.backup_restore_confirm_title) }
    }

    @Test
    fun `it isn't offered once something is set up`() {
        open(empty = false)
        assertThat(says(R.string.onboarding_add_provider_title)).isTrue()
        assertThat(says(R.string.restore_backup)).isFalse()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun `with a remote on a television, from the page with the code for a phone`() {
        // Without a network there is nothing for a phone to join, and that page says so instead.
        assumeNotNull(LanAddress.find())
        save(backup)
        AppSettings.get(app).setAppMode(AppSettings.AppMode.TV)
        AppDriver(remote = true).use { tv ->
            val button = app.getString(R.string.restore_backup)
            tv.waitFor("the first page") { tv.words.any { button in it } }
            tv.reach(button, KEYCODE_DPAD_RIGHT)
            tv.press(KEYCODE_DPAD_CENTER)
            tv.waitFor("the backups") { NAME in tv.focused }
            tv.press(KEYCODE_BACK)
            assertThat(tv.focused).contains(button)

            tv.press(KEYCODE_DPAD_CENTER)
            tv.waitFor("the backups") { NAME in tv.focused }
            tv.press(KEYCODE_DPAD_CENTER)
            tv.waitFor("the question") { tv.words.any { app.getString(R.string.backup_restore_confirm_title) in it } }
            tv.press(KEYCODE_BACK)
            assertThat(tv.focused).contains(button)
        }
    }

    private companion object {
        const val NAME = "opentv-backup-2026-12-19.json"
    }
}
