/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.IntentFilter
import android.provider.Settings
import android.view.KeyEvent.KEYCODE_BACK
import androidx.test.core.app.ApplicationProvider
import app.opentv.BuildConfig
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.testing.AppDriver
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The questions the app asks of its own accord, and that it can be told not to. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class QuestionsTest {
    @get:Rule val screen = ComposeScreen()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val settings = AppSettings.get(context)
    private val modeAsBefore = settings.appMode.value

    @After
    fun tearDown() {
        settings.setAskBeforeLeaving(true)
        settings.setAskAboutBackground(true)
        settings.setAppMode(modeAsBefore)
        runBlocking(Dispatchers.IO) { graph.database.clearAllTables() }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun `Back on the first page asks before it closes the app, unless told not to`() {
        runBlocking {
            val database = graph.database
            database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = "http://127.0.0.1:9/none"))
            database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
            database.channels().upsertAll(
                listOf(
                    Channel(
                        id = 1, sourceId = 1, streamId = "1", name = "News One", categoryId = "b", logoUrl = null,
                        epgChannelId = null, number = 1, streamUrl = "http://127.0.0.1:9/1", sortIndex = 1,
                    ),
                ),
            )
        }
        settings.setAppMode(AppSettings.AppMode.TV)
        val question = context.getString(R.string.exit_title)

        AppDriver(remote = true).use { app ->
            app.waitFor("the channel") { app.words.any { "News One" in it } }
            app.press(KEYCODE_BACK)
            app.waitFor("the question") { app.words.any { question in it } }
            assertThat(app.closed).isFalse()
            app.press(KEYCODE_BACK)
            assertThat(app.words.none { question in it }).isTrue()

            settings.setAskBeforeLeaving(false)
            app.settle()
            app.press(KEYCODE_BACK)
            assertThat(app.closed).isTrue()
        }
    }

    @Test
    fun `the question about the background can be answered once and for all`() {
        // Google's store doesn't let an app ask, so that build never does.
        assumeFalse(BuildConfig.PLAY_STORE)
        val packages = shadowOf(context.packageManager)
        val page = ComponentName("com.android.settings", "com.android.settings.Allow")
        packages.addActivityIfNotPresent(page)
        packages.addIntentFilterForActivity(
            page,
            IntentFilter(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { addDataScheme("package"); addCategory("android.intent.category.DEFAULT") },
        )
        assertThat(RecordingBackgroundPrompt.shouldShow(context)).isTrue()

        var gone = false
        screen.show { if (!gone) RecordingBackgroundDialog(onAllow = {}, onDismiss = { gone = true }) }
        screen.press(context.getString(R.string.rec_background_prompt_never))

        assertThat(gone).isTrue()
        assertThat(RecordingBackgroundPrompt.shouldShow(context)).isFalse()
        settings.setAskAboutBackground(true)
        assertThat(RecordingBackgroundPrompt.shouldShow(context)).isTrue()
    }
}
