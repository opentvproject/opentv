/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.data.model.Channel
import app.opentv.data.model.ChannelNumber
import app.opentv.data.model.Source
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * HDHomeRun tuners: a box on the home network with the aerial (or cable) in it, which passes its
 * channels on to anything that asks.
 *
 * There is nothing to sign in to. The box says what it is at `/discover.json` and what it receives
 * at `/lineup.json`, and a channel is a plain MPEG-TS stream at an address that never changes
 * while the box keeps its own.
 *
 * Written from SiliconDust's own description of the two:
 * https://info.hdhomerun.com/info/http_api and, for finding one, the notes in `hdhomerun_pkt.h`.
 */
class HdHomeRunApi(
    http: OkHttpClient,
    /** Asks everything on the home network. Only a test changes it. */
    private val ask: (ByteArray) -> Flow<LanBroadcast.Answer> = { LanBroadcast.ask(it, DISCOVERY_PORT) },
    private val guide: String = "https://api.hdhomerun.com",
) {
    /** Something went wrong with a tuner, in words fit to show. */
    class HdHomeRunException(message: String, cause: Throwable? = null) : Exception(message, cause)

    data class Tuner(
        val id: String,
        val name: String,
        /** With no trailing slash. */
        val url: String,
        /** How many channels it can receive at the same time. */
        val tuners: Int?,
        /** What the maker's guide service knows it by. It changes every day, so it isn't kept. */
        internal val guideKey: String?,
    )

    // A tuner is a small machine on the same network: it answers at once or not at all.
    private val http = http.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    // ---- Finding one ----

    /** The tuners on the home network, as they answer. */
    fun nearby(): Flow<Nearby> = tuners().mapNotNull { (id, url) ->
        val tuner = try {
            describe(url)
        } catch (e: IOException) {
            null
        } catch (e: HdHomeRunException) {
            null
        }
        Nearby(id = tuner?.id ?: id, name = tuner?.name ?: DEFAULT_NAME, address = tuner?.url ?: url)
    }

    private fun tuners(): Flow<Pair<String, String>> {
        val seen = HashSet<String>()
        return ask(Packets.question()).mapNotNull { answer ->
            val (id, base) = Packets.read(answer.data) ?: return@mapNotNull null
            if (!seen.add(id)) return@mapNotNull null
            id to (base?.toHttpUrlOrNull()?.base() ?: "http://${answer.from}")
        }
    }

    /** The tuner at an address somebody typed. */
    suspend fun find(typed: String): Tuner {
        val text = typed.trim()
        val address = (if ("://" in text) text else "http://$text").toHttpUrlOrNull()
            ?: throw HdHomeRunException("That isn't an address. It should look like 192.168.1.5")
        return try {
            describe(address.base())
        } catch (e: IOException) {
            throw HdHomeRunException("No HDHomeRun tuner answered at ${address.host}. Check the address, and that this device is on the same network.", e)
        }
    }

    /** Where a saved tuner is now, if the router has given it another address. Null if it can't be found. */
    suspend fun findAgain(source: Source): Tuner? {
        val id = source.serverId?.ifBlank { null } ?: return null
        val url = tuners().firstOrNull { (found, _) -> found.equals(id, ignoreCase = true) }?.second ?: return null
        return try {
            describe(url).takeIf { it.id.equals(id, ignoreCase = true) }
        } catch (e: IOException) {
            null
        } catch (e: HdHomeRunException) {
            null
        }
    }

    // ---- What it has ----

    suspend fun describe(url: String): Tuner {
        val about = json(url, "discover.json") as? JsonObject
        val id = about?.text("DeviceID") ?: throw HdHomeRunException("What answered at that address isn't an HDHomeRun tuner.")
        // The box can be reached at the address that was just used, whatever it calls itself.
        return Tuner(
            id = id,
            name = about.text("FriendlyName") ?: DEFAULT_NAME,
            url = url,
            tuners = about.text("TunerCount")?.toIntOrNull(),
            guideKey = about.text("DeviceAuth"),
        )
    }

    /**
     * What it receives. Channels that are copy protected are left out: the box won't pass those on
     * to anything but the maker's own app.
     */
    suspend fun channels(source: Source): List<Channel> {
        val rows = json(source.url, "lineup.json") as? JsonArray ?: throw unreadable()
        return rows.mapNotNull { it as? JsonObject }.mapIndexedNotNull { index, row ->
            val number = row.text("GuideNumber") ?: return@mapIndexedNotNull null
            val tags = row.text("Tags").orEmpty().split(',').map { it.trim().lowercase() }
            if ("drm" in tags || row.text("DRM") == "1") return@mapIndexedNotNull null
            val written = ChannelNumber.parse(number)
            Channel(
                sourceId = source.id,
                streamId = number,
                name = row.text("GuideName") ?: number,
                categoryId = null,
                logoUrl = null,
                epgChannelId = null,
                number = written?.major,
                numberMinor = written?.minor,
                streamUrl = row.text("URL") ?: return@mapIndexedNotNull null,
                sortIndex = index,
            )
        }
    }

    /**
     * Where the maker keeps the guide for what this tuner receives: two days of it for everybody,
     * two weeks for those who pay them for it. The box has to be asked for its key every time.
     */
    suspend fun guideAddress(source: Source): String {
        val key = describe(source.url).guideKey
            ?: throw HdHomeRunException("This tuner is too old for the guide its maker offers.")
        return "$guide/api/xmltv".toHttpUrlOrNull()!!.newBuilder().addQueryParameter("DeviceAuth", key).build().toString()
    }

    private suspend fun json(base: String, path: String): JsonElement? = runInterruptible(Dispatchers.IO) {
        val url = base.trimEnd('/').toHttpUrlOrNull()?.newBuilder()?.addPathSegment(path)?.build() ?: throw unreadable()
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw unreadable()
            // No more than a big lineup needs: whatever is at this address may go on for ever.
            val text = response.peekBody(MAX_JSON).string()
            try {
                Json.parseToJsonElement(text)
            } catch (e: SerializationException) {
                throw unreadable()
            }
        }
    }

    private fun unreadable() = HdHomeRunException("What answered at that address isn't an HDHomeRun tuner.")

    private fun JsonObject.text(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }

    private fun HttpUrl.base(): String = newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/')

    /** The question "which tuners are there?" and its answer, as they go over the network. */
    internal object Packets {
        private const val QUESTION = 2
        private const val ANSWER = 3
        private const val TAG_TYPE = 1
        private const val TAG_ID = 2
        private const val TAG_BASE_URL = 0x2A
        private const val TUNER = 1

        fun question(): ByteArray = pack(QUESTION, listOf(TAG_TYPE to int(TUNER), TAG_ID to int(-1)))

        /** A packet: its kind, its length, the values each with a tag and a length, and a checksum. */
        fun pack(kind: Int, values: List<Pair<Int, ByteArray>>): ByteArray {
            val body = ByteArrayOutputStream()
            for ((tag, value) in values) {
                body.write(tag)
                if (value.size > 127) {
                    body.write(value.size and 0x7F or 0x80)
                    body.write(value.size shr 7)
                } else {
                    body.write(value.size)
                }
                body.write(value)
            }
            val packet = ByteBuffer.allocate(4 + body.size() + 4)
            packet.putShort(kind.toShort()).putShort(body.size().toShort()).put(body.toByteArray())
            val sum = CRC32().apply { update(packet.array(), 0, packet.position()) }.value.toInt()
            return packet.order(ByteOrder.LITTLE_ENDIAN).putInt(sum).array()
        }

        /** The id and, if it gives one, the address of the tuner that sent [packet]. Null for anything else. */
        fun read(packet: ByteArray): Pair<String, String?>? {
            if (packet.size < 8) return null
            val buffer = ByteBuffer.wrap(packet)
            val kind = buffer.short.toInt()
            val length = buffer.short.toInt() and 0xFFFF
            if (kind != ANSWER || packet.size < 4 + length + 4) return null
            val sum = CRC32().apply { update(packet, 0, 4 + length) }.value.toInt()
            if (ByteBuffer.wrap(packet, 4 + length, 4).order(ByteOrder.LITTLE_ENDIAN).int != sum) return null
            buffer.limit(4 + length)

            var tuner = false
            var id: String? = null
            var url: String? = null
            while (buffer.remaining() >= 2) {
                val tag = buffer.get().toInt() and 0xFF
                var size = buffer.get().toInt() and 0xFF
                if (size and 0x80 != 0) {
                    if (!buffer.hasRemaining()) return null
                    size = (size and 0x7F) or ((buffer.get().toInt() and 0xFF) shl 7)
                }
                if (size > buffer.remaining()) return null
                val value = ByteArray(size).also { buffer.get(it) }
                when {
                    tag == TAG_TYPE && size == 4 -> tuner = ByteBuffer.wrap(value).int == TUNER
                    tag == TAG_ID && size == 4 -> id = "%08X".format(ByteBuffer.wrap(value).int)
                    tag == TAG_BASE_URL -> url = String(value, Charsets.UTF_8).trimEnd('\u0000')
                }
            }
            return if (tuner && id != null) id to url else null
        }

        private fun int(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()
    }

    private companion object {
        const val DISCOVERY_PORT = 65_001
        const val DEFAULT_NAME = "HDHomeRun"
        const val MAX_JSON = 4L * 1024 * 1024
    }
}
