/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import app.opentv.core.SubtitleLook
import app.opentv.data.remote.server.ServerSubtitle
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request

/** A subtitle file that can go to the television with a film. */
data class CastSubtitle(
    /** Where it is: `file:`, `content:`, `http:` or `https:`. */
    val address: String,
    /** A Media3 MIME type, as for the phone's own player. */
    val mimeType: String,
    val label: String? = null,
    /** A language tag, if known. */
    val language: String? = null,
) {
    companion object {
        @OptIn(UnstableApi::class)
        fun of(file: ServerSubtitle) =
            // As the phone's own player writes the language, so that one that is on there is found again here.
            CastSubtitle(file.url, file.mimeType, file.label, file.language?.let(Util::normalizeLanguageCode))
    }
}

/** The subtitle files there are for what is on the television. */
data class CastSubtitles(
    val files: List<CastSubtitle> = emptyList(),
    /** The one of [files] that is on. */
    val on: CastSubtitle? = null,
    /** By how much it is shown later than it says in the file; sooner, below zero. */
    val delayMillis: Int = 0,
    /** The one that was meant to be on, and couldn't be read. */
    val unreadable: CastSubtitle? = null,
)

/**
 * The subtitle files of one cast, by number. A media server can have dozens for a film: each is only
 * read once the television asks for it, or once it is to be shown.
 */
class CastTexts(private val open: (CastSubtitle) -> InputStream) {
    private val files = ArrayList<CastSubtitle>()
    private val read = ConcurrentHashMap<Int, Lazy<SubtitleLines>>()

    /** The number of [file], which it keeps for as long as the cast goes on. */
    @Synchronized
    fun numberOf(file: CastSubtitle): Int {
        val known = files.indexOf(file)
        if (known < 0) files += file
        return FIRST + if (known < 0) files.lastIndex else known
    }

    @Synchronized
    private fun file(number: Int): CastSubtitle? = files.getOrNull(number - FIRST)

    /** What it says in file [number]. Blocks, and throws an [IOException] if that can't be read. */
    internal fun lines(number: Int): SubtitleLines {
        val file = file(number) ?: throw IOException("No such file")
        return read.getOrPut(number) {
            lazy {
                val content = try {
                    open(file).use { it.readAtMost(MOST_BYTES) }
                } catch (e: RuntimeException) {
                    // Somebody else's file, and no longer ours to read.
                    throw IOException("Not readable", e)
                }
                SubtitleLines.read(content ?: throw IOException("Too large for subtitles"), file.mimeType)
            }
        }.value
    }

    companion object {
        /** Well above the numbers that a television gives to what it finds in a stream itself. */
        const val FIRST = 1_000
        private const val MOST_BYTES = 5 * 1024 * 1024

        /** Opens files where the phone's player would: on this device, or with [http]. */
        fun of(context: Context, http: OkHttpClient) = CastTexts { file ->
            if (file.address.startsWith("http", ignoreCase = true)) {
                val response = http.newCall(Request.Builder().url(file.address).build()).execute()
                if (!response.isSuccessful) response.use { throw IOException("Answered ${it.code}") }
                response.body?.byteStream() ?: throw IOException("Empty")
            } else context.contentResolver.openInputStream(Uri.parse(file.address)) ?: throw IOException("Not there")
        }

        /** Null if there is more. */
        private fun InputStream.readAtMost(most: Int): ByteArray? {
            val content = java.io.ByteArrayOutputStream()
            val part = ByteArray(16 * 1024)
            while (true) {
                val n = read(part)
                if (n < 0) return content.toByteArray()
                content.write(part, 0, n)
                if (content.size() > most) return null
            }
        }
    }
}

/** [look] in the words of Google Cast. Null for one who leaves it to the device: a television has settings for that too. */
internal fun textStyle(look: SubtitleLook): JsonObject? {
    if (!look.custom) return null
    return buildJsonObject {
        put("foregroundColor", rgba(look.colour.argb))
        put("backgroundColor", rgba(look.background.argb))
        put(
            "edgeType",
            when (look.edge) {
                SubtitleLook.Edge.NONE -> "NONE"
                SubtitleLook.Edge.OUTLINE -> "OUTLINE"
                SubtitleLook.Edge.SHADOW -> "DROP_SHADOW"
            },
        )
        put("edgeColor", "#000000FF")
        put("fontScale", look.sizePercent / 100.0)
        put("fontGenericFamily", "SANS_SERIF")
    }
}

/** `#RRGGBBAA`. */
private fun rgba(argb: Int): String = "#%06X%02X".format(argb and 0xFFFFFF, argb ushr 24)
