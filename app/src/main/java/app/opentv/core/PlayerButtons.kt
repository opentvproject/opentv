/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

/**
 * What a remappable button can do in the full-screen live player.
 *
 * Every one of these is also reachable another way (the control bar, a dedicated remote key), so
 * no mapping can put a feature out of reach.
 *
 * @property repeats whether holding the button down does it again and again. Right for stepping
 *   through channels or back through time; wrong for a switch, which would flip back and forth.
 * @property needsPicture whether it acts on what is playing, and so has nothing to do while a
 *   PIN-locked channel is waiting for its PIN.
 */
enum class PlayerAction(val repeats: Boolean = false, val needsPicture: Boolean = false) {
    PREVIOUS_CHANNEL(repeats = true),
    NEXT_CHANNEL(repeats = true),
    CHANNEL_LIST,
    QUALITY(needsPicture = true),
    SHOW_CONTROLS,
    REWIND(repeats = true, needsPicture = true),
    FORWARD(repeats = true, needsPicture = true),
    LAST_CHANNEL,
    PLAY_PAUSE(needsPicture = true),
    INFO,
    NOTHING;

    /**
     * Whether a press should do this now. [isRepeat] is a button being held down; [locked] is a
     * PIN-locked channel waiting for its PIN, when the player still holds the channel before it.
     */
    fun allowed(isRepeat: Boolean, locked: Boolean): Boolean =
        (repeats || !isRepeat) && !(needsPicture && locked)
}

/**
 * The remote buttons whose job in the full-screen live player can be chosen, and what each does
 * until it is. A short OK is reserved: it opens the control bar and answers
 * the player's prompts, and Back is the way out.
 *
 * @property worksWithControls whether it keeps its job while the control bar is up. Left and right
 *   do not: they move along the bar.
 */
enum class PlayerButton(
    internal val storageKey: String,
    val defaultAction: PlayerAction,
    val worksWithControls: Boolean,
) {
    UP("player_button_up", PlayerAction.PREVIOUS_CHANNEL, worksWithControls = true),
    DOWN("player_button_down", PlayerAction.NEXT_CHANNEL, worksWithControls = true),
    LEFT("player_button_left", PlayerAction.CHANNEL_LIST, worksWithControls = false),
    RIGHT("player_button_right", PlayerAction.QUALITY, worksWithControls = false),
    MENU("player_button_menu", PlayerAction.INFO, worksWithControls = true),
    OK("player_button_ok", PlayerAction.SHOW_CONTROLS, worksWithControls = false);

    internal val holdKey get() = "${storageKey}_hold"

    /** The stored choice, or the default when there is none or it is not one this version knows. */
    fun actionFromStoredValue(value: String?): PlayerAction =
        PlayerAction.entries.firstOrNull { it.name == value } ?: defaultAction
}

/**
 * Only an explicit hold binding delays the normal action. Some remotes send repeats early,
 * others send no repeats at all. Use the event timestamps on release as a fallback, and
 * consume the rest of a hold even if its action just opened a list.
 */
internal class PlayerPress(
    val button: PlayerButton,
    private val tap: PlayerAction,
    private val hold: PlayerAction,
    private val timeoutMillis: Long,
) {
    private var handled = false

    fun resolve(elapsedMillis: Long, released: Boolean, longPress: Boolean, cancelled: Boolean): PlayerAction? {
        if (handled) return null
        val held = longPress || elapsedMillis >= timeoutMillis
        if (!cancelled && !held && !released) return null
        handled = true
        return when {
            cancelled -> null
            held -> hold
            else -> tap
        }
    }
}
