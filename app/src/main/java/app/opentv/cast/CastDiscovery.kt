/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.content.Context
import app.opentv.core.LanDiscovery

/**
 * Finds Cast devices on the Wi-Fi.
 *
 * Every Chromecast, Google TV and Nest display announces itself as `_googlecast._tcp`, with its
 * owner's name for it in a text record. Android's own service discovery reads that, so no
 * Google library is involved.
 */
class CastDiscovery(context: Context) : LanDiscovery<CastDevice>(context, "_googlecast._tcp") {

    override fun read(serviceName: String, host: String, port: Int, attributes: Map<String, ByteArray?>) =
        describe(serviceName, host, port, attributes)

    override fun arrange(found: Collection<CastDevice>) =
        found.distinctBy { it.host to it.port }.sortedBy { it.name.lowercase() }

    companion object {
        /**
         * A device from its announcement. The text record's `fn` is the name its owner gave it and
         * `md` the model; without `fn` the service name (a model and a long id) has to do. Groups of
         * speakers announce themselves too, on other ports, and cannot show video: they are left out.
         */
        fun describe(serviceName: String, host: String, port: Int, attributes: Map<String, ByteArray?>): CastDevice? {
            fun text(key: String) = attributes[key]?.let { String(it, Charsets.UTF_8) }?.trim()?.takeIf { it.isNotEmpty() }
            val model = text("md")
            if (model == "Google Cast Group") return null
            val name = text("fn") ?: serviceName.substringBeforeLast('-').replace('-', ' ').ifBlank { host }
            return CastDevice(name = name, host = host, port = if (port > 0) port else CastDevice.DEFAULT_PORT, model = model)
        }
    }
}
