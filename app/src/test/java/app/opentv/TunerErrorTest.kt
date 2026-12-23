/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.test.core.app.ApplicationProvider
import app.opentv.player.PlaybackErrors
import app.opentv.player.StreamFormat
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An HDHomeRun tuner says in a header why it won't play a channel. "HTTP 503" would tell nobody anything. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TunerErrorTest {

    private fun refused(code: Int, headers: Map<String, List<String>>) = HttpDataSource.InvalidResponseCodeException(
        code, null, null, headers, DataSpec(Uri.parse("http://192.168.1.20:5004/auto/v1")), ByteArray(0),
    )

    private fun shown(code: Int, headers: Map<String, List<String>>): String = PlaybackErrors.describe(
        ApplicationProvider.getApplicationContext(),
        PlaybackException("Source error", refused(code, headers), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS),
    )

    private fun wait(reason: String?, errorCount: Int): Long? {
        val headers = if (reason == null) emptyMap() else mapOf("X-HDHomeRun-Error" to listOf(reason))
        return StreamFormat.loadRetryDelayMillis(refused(503, headers), 503, errorCount)
    }

    private fun afterwards(reason: String): StreamFormat.Recovery = StreamFormat.recoveryFor(
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, refused(503, mapOf("X-HDHomeRun-Error" to listOf(reason))), declaredMimeType = null,
    )

    /** The viewer used to look at a spinner for as long as it takes to ask eighteen times. */
    @Test
    fun `the tuner isn't asked again when it said why not`() {
        for (reason in listOf("807 No Video Data", "801 Unknown Channel", "803 System Busy", "811 Content Protection Required")) {
            assertThat(wait(reason, 1)).isEqualTo(C.TIME_UNSET)
            assertThat(afterwards(reason)).isEqualTo(StreamFormat.Recovery.GIVE_UP)
        }
    }

    /** Its only tuner may be on the channel that was on until now, and take a moment to come free. */
    @Test
    fun `a tuner that is taken is asked twice more`() {
        assertThat(listOf(1, 2, 3).map { wait("805 All Tuners In Use", it) }).containsExactly(500L, 1_000L, C.TIME_UNSET).inOrder()
        assertThat(afterwards("805 All Tuners In Use")).isEqualTo(StreamFormat.Recovery.GIVE_UP)
    }

    @Test
    fun `without a reason we know it is an overloaded server like any other`() {
        for (reason in listOf(null, "999 Something New")) assertThat(wait(reason, 5)).isEqualTo(8_000L)
        assertThat(afterwards("999 Something New")).isEqualTo(StreamFormat.Recovery.RESTART)
    }

    @Test
    fun `what the tuner says is put in plain words`() {
        assertThat(shown(503, mapOf("X-HDHomeRun-Error" to listOf("805 All Tuners In Use")))).contains("tuners are in use")
        assertThat(shown(503, mapOf("x-hdhomerun-error" to listOf("807 No Video Data")))).contains("Check the aerial")
        assertThat(PlaybackErrors.describeTuner("811 Content Protection Required")).contains("copy protected")
        assertThat(PlaybackErrors.describeTuner("801 Unknown Channel")).contains("Refresh the channel list")
    }

    @Test
    fun `an answer that says no more than the usual is described the usual way`() {
        val usual = shown(503, emptyMap())
        assertThat(usual).doesNotContain("tuner")
        for (reason in listOf("999 Something New", "", "busy")) {
            assertThat(shown(503, mapOf("X-HDHomeRun-Error" to listOf(reason)))).isEqualTo(usual)
        }
        assertThat(PlaybackErrors.describeTuner(null)).isNull()
    }
}
