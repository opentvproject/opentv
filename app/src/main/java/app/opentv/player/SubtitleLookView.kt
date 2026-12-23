/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.graphics.Color
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import app.opentv.core.SubtitleLook

/** Draws this view's subtitles the way [look] says. Safe to call again whenever it changes. */
@OptIn(UnstableApi::class)
fun SubtitleView.applyLook(look: SubtitleLook) {
    if (!look.custom) {
        setApplyEmbeddedStyles(true)
        setApplyEmbeddedFontSizes(true)
        setUserDefaultStyle()
        setUserDefaultTextSize()
        setBottomPaddingFraction(SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
        return
    }
    // A chosen colour has to win over the stream's own; otherwise the stream keeps its styling
    // (a colour per speaker, italics) and only the size and the rest change.
    setApplyEmbeddedStyles(look.colour == SubtitleLook.Colour.AS_SENT)
    setApplyEmbeddedFontSizes(false)
    setStyle(look.captionStyle())
    setFractionalTextSize(look.textSizeFraction())
    setBottomPaddingFraction(look.heightPercent / 100f)
}

/** Text size as a fraction of the picture's height. */
@OptIn(UnstableApi::class)
fun SubtitleLook.textSizeFraction(): Float = SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * sizePercent / 100f

@OptIn(UnstableApi::class)
internal fun SubtitleLook.captionStyle() = CaptionStyleCompat(
    colour.argb,
    background.argb,
    Color.TRANSPARENT,
    when (edge) {
        SubtitleLook.Edge.NONE -> CaptionStyleCompat.EDGE_TYPE_NONE
        SubtitleLook.Edge.OUTLINE -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
        // The box behind the words would throw the shadow as well, on itself, and a see-through one
        // came out almost black. On a dark box a dark shadow can't be seen anyway.
        SubtitleLook.Edge.SHADOW ->
            if (background == SubtitleLook.Background.NONE) CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
            else CaptionStyleCompat.EDGE_TYPE_NONE
    },
    Color.BLACK,
    null,
)
