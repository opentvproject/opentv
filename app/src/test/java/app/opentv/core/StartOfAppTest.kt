/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.app.Application
import android.os.SystemClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** Work on every channel there is doesn't fall into the seconds in which Android clears nothing away (#236). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class StartOfAppTest {

    @After
    fun tearDown() {
        StartOfApp.at = null
    }

    @Test
    fun `what comes right after the start waits for the rest of it`() = runTest {
        StartOfApp.at = SystemClock.elapsedRealtime()
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_200))
        StartOfApp.isOver()
        assertThat(currentTime).isEqualTo(1_800)
    }

    @Test
    fun `what comes later doesn't wait at all`() = runTest {
        StartOfApp.at = SystemClock.elapsedRealtime()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        StartOfApp.isOver()
        assertThat(currentTime).isEqualTo(0)
    }
}
