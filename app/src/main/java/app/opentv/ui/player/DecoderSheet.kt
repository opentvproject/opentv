/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.ChannelDecoder
import app.opentv.data.model.Channel
import app.opentv.player.PlayerController

/**
 * Which decoder makes the picture of [channel], which stays in sight beside it: one that a box gets
 * wrong with one decoder is often fine with the other.
 *
 * @param onChanged the choice only counts from the start of a stream, so the channel has to be tuned once more.
 */
@Composable
internal fun DecoderSheet(channel: Channel, controller: PlayerController, settings: AppSettings, modifier: Modifier = Modifier, onChanged: () -> Unit) {
    var chosen by remember(channel.id) { mutableStateOf(settings.decoderFor(channel)) }
    fun choose(decoder: ChannelDecoder?) {
        if (decoder == chosen) return
        chosen = decoder
        settings.setDecoderFor(channel, decoder)
        onChanged()
    }
    SideSheet(stringResource(R.string.player_decoder_title), modifier) { first ->
        CheckRow(stringResource(R.string.player_decoder_default), chosen == null, { choose(null) }, Modifier.focusRequester(first))
        CheckRow(stringResource(R.string.player_decoder_hardware), chosen == ChannelDecoder.HARDWARE, { choose(ChannelDecoder.HARDWARE) })
        CheckRow(stringResource(R.string.player_decoder_software), chosen == ChannelDecoder.SOFTWARE, { choose(ChannelDecoder.SOFTWARE) })
        SheetNote(stringResource(R.string.player_decoder_note))
        val decoder by controller.videoDecoder.collectAsState()
        decoder?.let { SheetNote(stringResource(R.string.player_decoder_now, it)) }
    }
}
