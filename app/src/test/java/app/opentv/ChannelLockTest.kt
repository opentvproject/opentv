/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.content.Context
import app.opentv.backup.BackupCodec
import app.opentv.core.AppSettings
import app.opentv.data.model.Channel
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * PIN-locked channels (issue #126): a locked channel asks for the PIN, the PIN unlocks it and its
 * other copies, and tuning anything else locks it again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChannelLockTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private lateinit var settings: AppSettings

    private val bbcHd = channel(id = 1, streamId = "101")
    private val bbcSd = channel(id = 2, streamId = "102")
    private val news = channel(id = 3, streamId = "103")
    private val otherProvider = channel(id = 4, streamId = "101", sourceId = 2)

    private fun channel(id: Long, streamId: String, sourceId: Long = 1) = Channel(
        id = id, sourceId = sourceId, streamId = streamId, name = "ch$id",
        categoryId = "1", logoUrl = null, epgChannelId = null, number = null, streamUrl = "http://x/$id",
    )

    @Before
    fun reset() {
        settings = AppSettings.get(context)
        settings.clearPin()
        settings.setChannelsLocked(listOf(bbcHd, bbcSd, news, otherProvider), false)
        settings.noteTuned(-1)
    }

    @Test
    fun `a lock needs a PIN to mean anything`() {
        settings.setChannelsLocked(listOf(bbcHd), true)
        assertThat(settings.isChannelLocked(bbcHd)).isTrue()
        assertThat(settings.needsPin(bbcHd)).isFalse()

        settings.setPin("1234")
        assertThat(settings.needsPin(bbcHd)).isTrue()
        assertThat(settings.needsPin(news)).isFalse()
    }

    @Test
    fun `a lock is per provider stream, not per stream id alone`() {
        settings.setPin("1234")
        settings.setChannelsLocked(listOf(bbcHd), true)
        assertThat(settings.needsPin(otherProvider)).isFalse()
        assertThat(settings.lockedChannels.value).containsExactly("1|101")
    }

    @Test
    fun `the PIN unlocks the channel and its copies until something else is tuned`() {
        settings.setPin("1234")
        settings.setChannelsLocked(listOf(bbcHd, bbcSd), true)

        settings.unlockChannel(listOf(bbcHd.id, bbcSd.id))
        settings.noteTuned(bbcSd.id)  // switching quality stays on the same channel
        assertThat(settings.needsPin(bbcHd)).isFalse()
        assertThat(settings.needsPin(bbcSd)).isFalse()

        settings.noteTuned(news.id)
        assertThat(settings.needsPin(bbcHd)).isTrue()
        assertThat(settings.needsPin(bbcSd)).isTrue()
    }

    @Test
    fun `locked channels are carried in a backup and renumbered with their provider`() {
        assertThat(AppSettings.SOURCE_SCOPED_SET_KEYS).contains("locked_channels")
        assertThat(BackupCodec.renumber("1|101", mapOf(1L to 7L))).isEqualTo("7|101")
    }
}
