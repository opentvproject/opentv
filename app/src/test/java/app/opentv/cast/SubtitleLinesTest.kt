/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.app.Application
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Subtitle files of every kind, as televisions want to have them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SubtitleLinesTest {
    private fun read(text: String, type: String = "application/x-subrip") = SubtitleLines.read(text.toByteArray(), type)

    @Test
    fun `an SRT file becomes WebVTT`() {
        val lines = read("1\r\n00:00:01,500 --> 00:00:03,250\r\nHello,\r\nyou two.\r\n\r\n2\r\n01:02:03,004 --> 01:02:04,000\r\n<i>From far away</i>\r\n\r\n")
        assertThat(lines.webVtt()).isEqualTo(
            "WEBVTT\n\n00:00:01.500 --> 00:00:03.250\nHello,\nyou two.\n\n01:02:03.004 --> 01:02:04.000\n<i>From far away</i>\n\n",
        )
    }

    @Test
    fun `it goes back to SRT as it was`() {
        val lines = read("1\n00:00:01,500 --> 00:00:03,250\nTom & Ann\n\n2\n00:00:04,000 --> 00:00:05,000\n<b>Now</b>\n\n")
        assertThat(lines.srt()).isEqualTo(
            "\uFEFF1\r\n00:00:01,500 --> 00:00:03,250\r\nTom & Ann\r\n\r\n2\r\n00:00:04,000 --> 00:00:05,000\r\n<b>Now</b>\r\n\r\n",
        )
        assertThat(lines.webVtt()).contains("Tom &amp; Ann")
        // A browser would take that for the beginning of a mark, and a television not know what is meant by it.
        val love = read("WEBVTT\n\n00:01.000 --> 00:02.000\nI &lt;3 you\n\n", "text/vtt")
        assertThat(love.webVtt()).contains("\nI &lt;3 you\n")
        assertThat(love.srt()).contains("\nI <3 you\r\n")
    }

    @Test
    fun `later and sooner, and nothing before the beginning`() {
        val lines = read("1\n00:00:01,000 --> 00:00:02,000\nFirst\n\n2\n00:00:03,000 --> 00:00:05,000\nSecond\n\n")
        assertThat(lines.webVtt(1_500)).contains("00:00:02.500 --> 00:00:03.500\nFirst")
        val sooner = lines.webVtt(-4_000)
        assertThat(sooner).doesNotContain("First")
        assertThat(sooner).contains("00:00:00.000 --> 00:00:01.000\nSecond")
        assertThat(lines.srt(-4_000)).startsWith("\uFEFF1\r\n00:00:00,000 --> 00:00:01,000\r\nSecond")
    }

    @Test
    fun `what is at the top stays there`() {
        val vtt = read("WEBVTT\n\n00:01.000 --> 00:02.000 line:0\nA sign\n\n00:03.000 --> 00:04.000\nSaid\n\n", "text/vtt").webVtt()
        assertThat(vtt).contains("00:00:01.000 --> 00:00:02.000 line:5%\nA sign")
        assertThat(vtt).contains("00:00:03.000 --> 00:00:04.000\nSaid")
        val srt = read("1\n00:00:01,000 --> 00:00:02,000\n{\\an8}A sign\n\n").webVtt()
        assertThat(srt).contains("00:00:02.000 line:5%\nA sign")
    }

    @Test
    fun `two lines at the same time are told apart`() {
        val vtt = read(
            "[Script Info]\nPlayResY: 288\nPlayResX: 384\n\n[V4+ Styles]\n" +
                "Format: Name, Fontname, Fontsize, PrimaryColour, Bold, Italic, Alignment\nStyle: Default,Arial,16,&H00FFFFFF,0,0,2\nStyle: Sign,Arial,16,&H00FFFFFF,0,0,8\n\n[Events]\n" +
                "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
                "Dialogue: 0,0:00:01.00,0:00:04.00,Default,,0,0,0,,Said\\Nover two lines\nDialogue: 0,0:00:02.00,0:00:03.00,Sign,,0,0,0,,A sign\n",
            "text/x-ssa",
        ).webVtt()
        assertThat(vtt).contains("Said\nover two lines")
        assertThat(vtt).contains("00:00:02.000 --> 00:00:03.000 line:5%\nA sign")
        assertThat(vtt).contains("00:00:03.000 --> 00:00:04.000\nSaid")
    }

    @Test
    fun `TTML is read too`() {
        val vtt = read(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div>" +
                "<p begin=\"00:00:01.000\" end=\"00:00:02.500\">One<br/>two</p></div></body></tt>",
            "application/ttml+xml",
        ).webVtt()
        assertThat(vtt).contains("00:00:01.000 --> 00:00:02.500\nOne\ntwo")
    }

    @Test
    fun `nothing in a line can end it, or begin another`() {
        // An empty line is where the next one begins in both kinds.
        val lines = SubtitleLines(listOf(SubtitleLines.Line(1_000, 2_000, "a")))
        assertThat(lines.webVtt()).isEqualTo("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\na\n\n")
        val odd = read("1\n00:00:01,000 --> 00:00:02,000\n10 --> 12\n\n").webVtt()
        assertThat(odd).contains("\n10 --&gt; 12\n")
    }

    @Test
    fun `what isn't subtitles is said to be none`() {
        assertThrows(IOException::class.java) { read("<html>Not found</html>") }
        assertThrows(IOException::class.java) { read("", "text/vtt") }
        assertThrows(IOException::class.java) { read("<tt", "application/ttml+xml") }
        assertThrows(IOException::class.java) { read("Hello", "text/plain") }
        assertThrows(IOException::class.java) { read("nonsense", "text/vtt") }
    }
}
