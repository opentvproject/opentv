/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import app.opentv.core.ChannelDecoder
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.repo.CatalogRepository

/** What the player needs to play [channel]. [source] is its provider, and [decoder] what the viewer wants for its picture. */
fun CatalogRepository.liveRequest(channel: Channel, source: Source?, title: String, decoder: ChannelDecoder? = null) = PlayerController.Request(
    url = channel.streamUrl,
    title = title,
    userAgent = source?.userAgent ?: Source.DEFAULT_USER_AGENT,
    isLive = true,
    channelId = channel.id,
    sourceId = channel.sourceId,
    groupKey = channel.groupKey,
    served = served(channel, source),
    decoder = decoder,
)
