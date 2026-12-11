/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.view.KeyEvent

/**
 * Speaking a search instead of spelling it out with the d-pad (#32).
 *
 * The listening is done by whatever speech recogniser the device already has — on Android TV and
 * Google TV that is the system one, on a phone usually Google's — through the plain
 * [RecognizerIntent.ACTION_RECOGNIZE_SPEECH] activity. OpenTV runs no recogniser and sends
 * nothing anywhere itself. A box without one (some Fire TV sticks, de-Googled ROMs) simply shows
 * no microphone button.
 */
object VoiceSearch {

    /** The request handed to the recogniser: one best guess, free speech (names, not commands). */
    fun intent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)

    /**
     * Whether any activity on the device answers [intent]. Needs the matching `<queries>` entry in
     * the manifest: from Android 11 the package manager hides apps the manifest did not ask about.
     */
    fun isAvailable(context: Context): Boolean =
        runCatching {
            context.packageManager.queryIntentActivities(intent(), 0).isNotEmpty()
        }.getOrDefault(false)

    /**
     * The remote keys that ask for a spoken search: a dedicated Search key, and the microphone
     * key on remotes whose system lets the app have it (most keep it for their assistant).
     */
    fun isVoiceSearchKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_SEARCH || keyCode == KeyEvent.KEYCODE_VOICE_ASSIST

    /**
     * The search text in a recogniser's results, or null when it heard nothing usable. The first
     * result is the recogniser's best guess. It is tidied the way a deep-linked query is: no
     * control characters, single spaces, and no longer than [DeepLinks.MAX_QUERY].
     */
    fun queryFrom(results: List<String?>?): String? =
        results?.firstOrNull()
            ?.filter { !it.isISOControl() }
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(DeepLinks.MAX_QUERY)
            ?.takeIf { it.isNotEmpty() }
}
