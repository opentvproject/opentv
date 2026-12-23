/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import app.opentv.data.model.SkipKind
import app.opentv.data.remote.server.JellyfinJson.children
import app.opentv.data.remote.server.JellyfinJson.flag
import app.opentv.data.remote.server.JellyfinJson.int
import app.opentv.data.remote.server.JellyfinJson.millis
import app.opentv.data.remote.server.JellyfinJson.text
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What is said to a server, and read back from it, when something is about to be played. */
internal object JellyfinPlayback {

    /**
     * Most a converted stream may use. High enough that an ordinary 1080p file whose only trouble
     * is its sound keeps its picture as it is, which costs the server next to nothing.
     */
    private const val CONVERTED_BITRATE = 20_000_000

    /**
     * For a channel as it is broadcast: more than a broadcast needs, so it is never the reason to
     * convert one. Not boundless, because a server that has to convert one anyway may use it all.
     */
    private const val BROADCAST_BITRATE = 60_000_000

    /**
     * Asks how an item can be played. With [convert] the only answer wanted is a converted stream.
     * With [live] the server opens the channel there and then, and it stays open until it is closed.
     *
     * @param undecodable kinds of video this device can't show, which have to be converted anyway.
     * @param sound for a radio station, which has no picture.
     */
    fun request(
        server: JellyfinServer,
        live: Boolean,
        convert: Boolean,
        undecodable: Set<String> = emptySet(),
        sound: Boolean = false,
    ): JsonObject = buildJsonObject {
        server.userId?.let { put("UserId", it) }
        terms(server, convert, undecodable, sound)
        put("EnableTranscoding", true)
        put("AllowVideoStreamCopy", true)
        put("AllowAudioStreamCopy", true)
        put("AutoOpenLiveStream", live)
        if (server.isEmby) put("IsPlayback", live)
    }

    /** Opens a channel that [request] was only told how to open. */
    fun open(
        server: JellyfinServer,
        itemId: String,
        session: String?,
        media: JsonObject,
        convert: Boolean,
        undecodable: Set<String>,
        sound: Boolean,
    ): JsonObject = buildJsonObject {
        put("OpenToken", media.text("OpenToken"))
        server.userId?.let { put("UserId", it) }
        session?.let { put("PlaySessionId", it) }
        // A number in Emby's documentation, and a string of letters and numbers on Jellyfin.
        val number = itemId.toLongOrNull()
        if (server.isEmby && number != null) put("ItemId", number) else put("ItemId", itemId)
        terms(server, convert, undecodable, sound)
    }

    private fun JsonObjectBuilder.terms(server: JellyfinServer, convert: Boolean, undecodable: Set<String>, sound: Boolean) {
        put("MaxStreamingBitrate", if (convert) CONVERTED_BITRATE else BROADCAST_BITRATE)
        put("EnableDirectPlay", !convert)
        put("EnableDirectStream", !convert)
        put("DeviceProfile", if (sound) soundProfile(convert) else profile(server, convert, undecodable))
    }

    /**
     * The same for a radio station. The server judges those by the audio part of a profile alone, and
     * without one finds no way to play them. Converted it is MP3 without an end: Jellyfin's HLS
     * addresses for sound only work for something that has one.
     */
    private fun soundProfile(convert: Boolean): JsonObject = buildJsonObject {
        put("Name", ServerAuth.PRODUCT)
        putJsonArray("DirectPlayProfiles") {
            if (!convert) addJsonObject {
                put("Type", "Audio")
                put("Container", "ts,mpegts,mp3,aac,ogg,flac")
            }
        }
        putJsonArray("TranscodingProfiles") {
            addJsonObject {
                put("Type", "Audio")
                put("Context", "Streaming")
                put("Protocol", "http")
                put("Container", "mp3")
                put("AudioCodec", "mp3")
                put("MaxAudioChannels", "2")
            }
        }
    }

    /**
     * What this app can play, for the server to decide by.
     *
     * Converted means H.264 and AAC in HLS, which every Android device plays. A picture that is
     * already H.264 and no more than 1080p is passed on as it is. As is, only a plain transport
     * stream will do: the parts of a channel that is HLS to begin with can't be fetched through
     * the server's address for it, so the server has to turn that into an HLS stream of its own.
     */
    private fun profile(server: JellyfinServer, convert: Boolean, undecodable: Set<String>): JsonObject = buildJsonObject {
        put("Name", ServerAuth.PRODUCT)
        put("MaxStreamingBitrate", if (convert) CONVERTED_BITRATE else BROADCAST_BITRATE)
        putJsonArray("DirectPlayProfiles") {
            if (!convert) addJsonObject {
                put("Type", "Video")
                put("Container", "ts,mpegts")
                // "Anything but these", so that a channel the server hasn't looked into yet still counts.
                if (undecodable.isNotEmpty()) put("VideoCodec", undecodable.joinToString(",", prefix = "-"))
            }
        }
        putJsonArray("TranscodingProfiles") {
            addJsonObject {
                put("Type", "Video")
                put("Context", "Streaming")
                put("Protocol", "hls")
                put("Container", "ts")
                put("VideoCodec", "h264")
                put("AudioCodec", "aac")
                put("MaxAudioChannels", "6")
                put("MinSegments", 2)
                // Text subtitles inside the file come along as tracks of the HLS stream.
                if (server.isEmby) put("ManifestSubtitles", "vtt") else put("EnableSubtitlesInManifest", true)
            }
        }
        putJsonArray("CodecProfiles") {
            addJsonObject {
                put("Type", "Video")
                put("Codec", "h264")
                putJsonArray("Conditions") {
                    atMost("VideoBitDepth", 8)
                    atMost("VideoLevel", 42)
                    atMost("Width", 1920)
                    atMost("Height", 1080)
                }
            }
        }
        putJsonArray("SubtitleProfiles") {
            addJsonObject {
                put("Format", "vtt")
                put("Method", "Hls")
            }
        }
    }

    private fun JsonArrayBuilder.atMost(property: String, value: Int) = addJsonObject {
        put("Condition", "LessThanEqual")
        put("Property", property)
        put("Value", value.toString())
        put("IsRequired", false)
    }

    /**
     * The address of a stream the server converts as it plays, or null if it won't.
     *
     * This is the address the server itself gives. Jellyfin leaves its HLS addresses out of its
     * documentation, and says that what isn't in there isn't for other programs to put together.
     */
    fun convertedUrl(server: JellyfinServer, media: JsonObject?): String? =
        server.plain(media.text("TranscodingUrl"))?.takeIf { it.substringBefore('?').endsWith(".m3u8", ignoreCase = true) }

    /** The address of a channel that has been opened, or null if there is no way to play it. */
    fun liveUrl(
        server: JellyfinServer,
        itemId: String,
        session: String?,
        media: JsonObject,
        convert: Boolean,
        sound: Boolean = false,
    ): String? {
        val extension = JellyfinRows.extension(media.text("Container"))
        val asIs = !convert && extension != "hls" && (media.flag("SupportsDirectPlay") || media.flag("SupportsDirectStream"))
        if (!asIs) return server.plain(media.text("TranscodingUrl"))
        // Emby gives the address of this too. Jellyfin only documents how to make it.
        return server.plain(media.text("DirectStreamUrl")) ?: server.url(
            if (sound) "Audio" else "Videos",
            itemId,
            "stream.${extension ?: "ts"}",
            query = mapOf(
                "static" to true,
                "mediaSourceId" to media.text("Id"),
                "liveStreamId" to media.text("LiveStreamId"),
                "playSessionId" to session,
            ),
        ).toString()
    }

    /** Subtitle files beside the video. Pictures of subtitles are left out: no player here takes those from a file. */
    fun subtitles(server: JellyfinServer, itemId: String, media: JsonObject?): List<ServerSubtitle> =
        media.children("MediaStreams")
            .filter { it.text("Type") == "Subtitle" && it.flag("IsExternal") && it.flag("IsTextSubtitleStream") }
            .mapNotNull { file ->
                val index = file.int("Index") ?: return@mapNotNull null
                val (extension, mimeType) = when (val codec = file.text("Codec")?.lowercase()) {
                    "vtt", "webvtt" -> "vtt" to "text/vtt"
                    "ass", "ssa" -> codec to "text/x-ssa"
                    "ttml" -> "ttml" to "application/ttml+xml"
                    // SubRip, or something rarer, which the server can turn into it.
                    else -> "srt" to "application/x-subrip"
                }
                val version = media.text("Id") ?: itemId
                ServerSubtitle(
                    url = server.url("Videos", itemId, version, "Subtitles", "$index", "Stream.$extension").toString(),
                    mimeType = mimeType,
                    language = file.text("Language"),
                    label = file.text("DisplayTitle") ?: file.text("Title"),
                )
            }

    /** Jellyfin's skip times: stretches of the title, each with a start and an end. */
    fun segments(answer: JsonObject?): List<ServerSkip> = answer.children("Items").mapNotNull { row ->
        val kind = when (row.text("Type")) {
            "Intro" -> SkipKind.INTRO
            "Recap" -> SkipKind.RECAP
            "Outro" -> SkipKind.CREDITS
            else -> return@mapNotNull null
        }
        skip(kind, row.millis("StartTicks") ?: 0, row.millis("EndTicks"))
    }

    /**
     * Emby's skip times: marks among the chapters where the intro starts, where it ends, and where
     * the credits start. The credits run to the end of the title, so its length has to be known.
     */
    fun marks(title: JsonObject?): List<ServerSkip> {
        val chapters = title.children("Chapters")
        fun at(mark: String): Long? =
            chapters.firstOrNull { it.text("MarkerType") == mark }?.let { it.millis("StartPositionTicks") ?: 0 }
        return listOfNotNull(
            at("IntroStart")?.let { skip(SkipKind.INTRO, it, at("IntroEnd")) },
            at("CreditsStart")?.let { skip(SkipKind.CREDITS, it, title.millis("RunTimeTicks")) },
        )
    }

    private fun skip(kind: SkipKind, start: Long, end: Long?): ServerSkip? =
        if (end != null && end > start) ServerSkip(kind, start, end) else null
}
