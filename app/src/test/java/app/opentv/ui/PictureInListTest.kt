/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.opentv.testing.ComposeScreen
import coil3.compose.AsyncImage
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PictureInListTest {

    @get:Rule
    val screen = ComposeScreen()

    /**
     * Coming back from a channel scrolls the guide to it, which composes the rows there on the spot.
     * As each row begins, Compose tells whoever is listening what has changed, and some answer by
     * changing state of their own (moving focus does). A picture that begins loading while its row is
     * still being composed makes Compose do that once more inside the row; the same state has then
     * changed both inside and outside it, and Compose gives up with "Unsupported concurrent change
     * during composition". That closed the app up to 0.15.8.
     */
    @Test
    fun `the list can jump to rows with pictures while other state is changing`() {
        val jump = mutableIntStateOf(0)
        val answer = mutableStateOf(Any())
        var listening = false
        val listener = Snapshot.registerApplyObserver { _, _ -> if (listening) answer.value = Any() }
        var outcome: Result<Int>? = null
        try {
            screen.show {
                val list = rememberLazyListState()
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    items(100) {
                        AsyncImage(android.R.drawable.star_on, contentDescription = null, Modifier.size(40.dp))
                    }
                }
                LaunchedEffect(jump.intValue) {
                    if (jump.intValue == 0) return@LaunchedEffect
                    listening = true
                    answer.value = Any()
                    outcome = runCatching { list.scrollToItem(50) }.map { list.firstVisibleItemIndex }
                    listening = false
                }
            }
            jump.intValue = 1
            screen.settle()
        } finally {
            listener.dispose()
        }
        assertThat(outcome?.exceptionOrNull()).isNull()
        assertThat(outcome?.getOrNull()).isEqualTo(50)
    }
}
