/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

/**
 * What choosing a channel in the guide does. As a rule it plays. With "Show the description first"
 * switched on (issue #152) it plays if its description is showing, and otherwise shows it. Pure, so it
 * can be tested without Compose.
 */
internal object GuideChoicePolicy {
    enum class Action { PLAY, DESCRIBE }

    /** A tap. [described]: the pane, or on a phone the opened row, says what this channel has on now. */
    fun tap(descriptionFirst: Boolean, described: Boolean): Action =
        if (descriptionFirst && !described) Action.DESCRIBE else Action.PLAY

    /**
     * OK on a remote. Being on a channel has filled the pane already, but that cuts long texts, so what
     * counts is the box with the whole of it. It can be open here: for somebody whose second press is
     * quicker than its window.
     */
    fun ok(descriptionFirst: Boolean, boxOpen: Boolean, knowsProgramme: Boolean): Action =
        if (descriptionFirst && knowsProgramme && !boxOpen) Action.DESCRIBE else Action.PLAY
}
