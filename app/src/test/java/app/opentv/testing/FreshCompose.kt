/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.testing

import android.view.Choreographer
import androidx.compose.ui.platform.AndroidUiDispatcher
import kotlin.coroutines.ContinuationInterceptor
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowDisplay
import org.robolectric.util.ReflectionHelpers

/**
 * To be called before a test makes its first screen. Compose draws through one dispatcher and one
 * frame timer for the whole process, while Robolectric starts the main thread and its clock again for
 * every test. An earlier test can leave both so that no later screen gets beyond its first frame:
 *
 * - What was still waiting on the main thread is thrown away. If that was the dispatcher's turn (a
 *   picture had just finished loading, say), it goes on waiting for it and never asks again.
 * - The timer lets no frame through that is earlier than its last, and the clock is back at the start.
 *
 * And it can leave a display without a size. Robolectric makes the display for whoever asks first. If
 * something of the earlier test still runs (a player, say) and asks between the two, no size is set yet.
 *
 * Whether any of that happens depends on the order the tests run in, and on how busy the computer is.
 */
internal fun startComposeAfresh() {
    @Suppress("DEPRECATION")
    if (ShadowDisplay.getDefaultDisplay().width == 0) {
        // The app's own idea of the screen: Robolectric has it right. The system's is empty as well, if that
        // something has asked for it too, and what came out of it was a small phone.
        val own = RuntimeEnvironment.getApplication().resources
        RuntimeEnvironment.setQualifiers(RuntimeEnvironment.getQualifiers(own.configuration, own.displayMetrics))
    }
    val compose = AndroidUiDispatcher.Main[ContinuationInterceptor] as AndroidUiDispatcher
    ReflectionHelpers.setField(compose.choreographer, "mFrameScheduled", false)
    ReflectionHelpers.setField(compose.choreographer, "mLastFrameTimeNanos", Long.MIN_VALUE)
    // The turn that it is waiting for.
    ReflectionHelpers.getField<Choreographer.FrameCallback>(compose, "dispatchCallback").doFrame(System.nanoTime())
}

/**
 * To be called after a time in which the frames waited for the clock. The one that Compose asked for then
 * would never come: its timer is from the first test, and after every test the clock forgets who waits.
 */
internal fun askComposeForItsFrame() {
    val timer = (AndroidUiDispatcher.Main[ContinuationInterceptor] as AndroidUiDispatcher).choreographer
    ReflectionHelpers.setField(timer, "mFrameScheduled", false)
    timer.postFrameCallback {}
}
