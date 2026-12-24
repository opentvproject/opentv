/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

/**
 * Who can be heard in this app, and what that means for the other apps on the device (issue #151).
 *
 * Android leaves it to the apps to take turns: whoever starts to play asks for the sound ("audio focus"), and
 * whoever had it is told. A player can do that by itself, but then each of them counts as an app of its own:
 * Multiview's tiles would silence each other, and a preview without sound somebody's music. So everything
 * with a picture asks as one, and that is seen to here.
 *
 *  - **Only what can be heard asks.** When nothing can any more, the sound is given back. On its way from one
 *    to another in here, from tile to tile or from the preview to full screen, it is never let go of.
 *  - **Another app takes it.** What is on falls silent at once, and pauses if its screen has a button to go
 *    on. If the sound was only needed for a while, for a call say, it goes on by itself afterwards.
 *  - **Something short is said over it.** It is turned down. Since Android 8 the device does that itself.
 *  - **The sound is refused.** It plays all the same, as everything did before anybody asked: the viewer has
 *    just put it on, and there are boxes that refuse everyone.
 *
 * The radio has rules of its own ([app.opentv.radio.RadioSession]). It and a picture never play at once.
 * Main thread only.
 */
class SoundKeeper(private val focus: SoundFocus) {

    /** A player that can be heard. */
    interface Voice {
        /** Whether it stops for another app, and the viewer can set it going again. If not, its picture goes on. */
        val pauses: Boolean

        /** 1 is as loud as the device is set to, 0 is silent. */
        fun setLoudness(loudness: Float)

        /** The sound is another app's now, and this has fallen silent. */
        fun onTaken()

        /** It was only for a while. For those that were playing when it was taken. */
        fun onBack()
    }

    /** What plays, and is to be heard whenever the sound is ours. */
    private val voices = LinkedHashSet<Voice>()

    /** What played when the sound was taken for a while. It may have paused since. */
    private val waiting = LinkedHashSet<Voice>()

    /** We have asked, and haven't given back since. */
    private var asked = false
    private var ours = false

    /** Taken, but only for a while: Android says when it is ours again. */
    private var lent = false
    private var loudness = 1f

    init {
        focus.onChange = ::onFocus
    }

    /** [voice] has been put on, goes on after a pause, or is to be heard from now on. */
    fun start(voice: Voice) {
        voices += voice
        // Whoever presses play during a call wants to hear it. Without that button it waits for the end.
        if (!ours && (voice.pauses || !lent)) ask()
        voice.setLoudness(loudness)
    }

    /** [voice] has paused, whoever wanted that. */
    fun pause(voice: Voice) {
        voices -= voice
        giveBackIfUnused()
    }

    /** [voice] is over, or isn't to be heard any more. */
    fun stop(voice: Voice) {
        voices -= voice
        waiting -= voice
        giveBackIfUnused()
    }

    private fun ask() {
        asked = true
        ours = focus.request()
        lent = false
        waiting.clear()
        setLoudness(1f)
    }

    private fun giveBackIfUnused() {
        if (!asked || voices.isNotEmpty() || waiting.isNotEmpty()) return
        focus.release()
        asked = false
        ours = false
        lent = false
        loudness = 1f
    }

    private fun onFocus(change: SoundFocus.Change) {
        // The news can still be on its way when the last of us has gone.
        if (!asked) return
        when (change) {
            SoundFocus.Change.GAINED -> {
                ours = true
                lent = false
                setLoudness(1f)
                val back = waiting.toList()
                waiting.clear()
                back.forEach(Voice::onBack)
            }
            SoundFocus.Change.LOST -> {
                ours = false
                lent = false
                waiting.clear()
                fallSilent()
            }
            SoundFocus.Change.INTERRUPTED -> {
                ours = false
                lent = true
                waiting += voices
                fallSilent()
            }
            SoundFocus.Change.QUIETER -> if (ours) setLoudness(QUIET)
        }
    }

    private fun fallSilent() {
        setLoudness(0f)
        voices.toList().forEach(Voice::onTaken)
    }

    private fun setLoudness(loudness: Float) {
        this.loudness = loudness
        voices.forEach { it.setLoudness(loudness) }
    }

    private companion object {
        const val QUIET = 0.2f
    }
}
