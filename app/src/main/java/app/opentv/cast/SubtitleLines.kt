/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.graphics.Typeface
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.io.IOException
import java.util.Locale

/**
 * What a subtitle file says and when, whichever kind it was. A Chromecast only reads WebVTT, and a
 * television that has DLNA hardly ever anything but SRT, so it is written down again for them.
 */
internal class SubtitleLines(private val lines: List<Line>) {

    /** @property text may have `<i>`, `<b>` and `<u>` in it, and nothing else that means something. */
    class Line(val startMillis: Long, val endMillis: Long, val text: String, val atTop: Boolean = false)

    /** All of it as WebVTT, [shiftMillis] later than it says in the file. */
    fun webVtt(shiftMillis: Long = 0): String = buildString {
        append("WEBVTT\n\n")
        for (line in shifted(shiftMillis)) {
            append(clock(line.startMillis, '.')).append(" --> ").append(clock(line.endMillis, '.'))
            if (line.atTop) append(" line:5%")
            append('\n').append(line.text).append("\n\n")
        }
    }

    /** All of it as SRT, for televisions. */
    fun srt(shiftMillis: Long = 0): String = buildString {
        // Some only take it for UTF-8 with this in front.
        append('\uFEFF')
        shifted(shiftMillis).forEachIndexed { index, line ->
            append(index + 1).append("\r\n")
            append(clock(line.startMillis, ',')).append(" --> ").append(clock(line.endMillis, ',')).append("\r\n")
            // They don't know the ways round a sign that WebVTT has.
            append(line.text.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replace("\n", "\r\n")).append("\r\n\r\n")
        }
    }

    private fun shifted(by: Long): List<Line> = lines.mapNotNull { line ->
        val end = line.endMillis + by
        if (end <= 0) null else Line((line.startMillis + by).coerceAtLeast(0), end, line.text, line.atTop)
    }

    companion object {
        /**
         * Reads a file of a kind that the phone's own player knows ([mimeType] is Media3's name for it).
         * Throws an [IOException] if there is nothing to be read in it.
         */
        @OptIn(UnstableApi::class)
        fun read(content: ByteArray, mimeType: String): SubtitleLines {
            val format = Format.Builder().setSampleMimeType(mimeType).build()
            val factory = DefaultSubtitleParserFactory()
            if (!factory.supportsFormat(format)) throw IOException("Not subtitles: $mimeType")
            val lines = ArrayList<Line>()
            try {
                factory.create(format).parse(content, SubtitleParser.OutputOptions.allCues()) { shown ->
                    if (shown.startTimeUs == C.TIME_UNSET) return@parse
                    val start = shown.startTimeUs / 1_000
                    val end = if (shown.durationUs == C.TIME_UNSET) start + UNTIL_SAID_MILLIS else start + shown.durationUs / 1_000
                    if (end <= start) return@parse
                    // What is at the top of the picture is apart from the rest, which is one block.
                    for ((atTop, cues) in shown.cues.groupBy(::isAtTop)) {
                        val text = cues.mapNotNull { it.text?.let(::written)?.ifEmpty { null } }.joinToString("\n")
                        if (text.isNotEmpty()) lines += Line(start, end, text, atTop)
                    }
                }
            } catch (e: RuntimeException) {
                // Media3 says so when a file isn't what its name says.
                throw IOException("Not readable as $mimeType", e)
            }
            if (lines.isEmpty()) throw IOException("No subtitles in it")
            return SubtitleLines(lines.sortedBy { it.startMillis })
        }

        @OptIn(UnstableApi::class)
        private fun isAtTop(cue: Cue): Boolean = when (cue.lineType) {
            Cue.LINE_TYPE_FRACTION -> cue.line in 0f..0.4f
            // Counted from the top. From the bottom it is less than nothing.
            Cue.LINE_TYPE_NUMBER -> cue.line in 0f..4f
            else -> false
        }

        /** [text] with its slanted, bold and underlined parts marked, and without the empty lines that would end it. */
        private fun written(text: CharSequence): String {
            val marked = StringBuilder()
            var at = 0
            while (at < text.length) {
                val next = if (text is Spanned) text.nextSpanTransition(at, text.length, Any::class.java) else text.length
                val marks = if (text is Spanned) marksOf(text, at, next) else ""
                marks.forEach { marked.append('<').append(it).append('>') }
                for (i in at until next) when (val c = text[i]) {
                    '&' -> marked.append("&amp;")
                    '<' -> marked.append("&lt;")
                    '>' -> marked.append("&gt;")
                    '\r', '\u0000' -> Unit
                    else -> marked.append(c)
                }
                marks.reversed().forEach { marked.append("</").append(it).append('>') }
                at = next
            }
            return marked.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        }

        private fun marksOf(text: Spanned, from: Int, to: Int): String {
            val styles = text.getSpans(from, to, StyleSpan::class.java).fold(0) { all, span -> all or span.style }
            return buildString {
                if (styles and Typeface.BOLD != 0) append('b')
                if (styles and Typeface.ITALIC != 0) append('i')
                if (text.getSpans(from, to, UnderlineSpan::class.java).isNotEmpty()) append('u')
            }
        }

        private fun clock(millis: Long, comma: Char): String =
            String.format(Locale.US, "%02d:%02d:%02d%c%03d", millis / 3_600_000, millis / 60_000 % 60, millis / 1_000 % 60, comma, millis % 1_000)

        /** For how long a line stays that doesn't say so. */
        private const val UNTIL_SAID_MILLIS = 5_000L
    }
}
