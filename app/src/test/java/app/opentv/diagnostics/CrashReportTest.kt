/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import app.opentv.pairing.QrCodes
import java.net.URI
import java.net.URLDecoder
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What opens on GitHub when somebody passes a note on. The boxes are those of .github/ISSUE_TEMPLATE/bug_report.yml. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class CrashReportTest {
    private val places = (1..200).joinToString("\n") { "    at app.opentv.ui.channels.HomeScreenKt\$HomeScreen\$1.invoke(HomeScreen.kt:$it)" }
    private val note = """
        |NullPointerException at HomeScreenKt.HomeScreen
        |OpenTV 0.18.0 (55, github)
        |Android 11 (30), Google Chromecast & Co, 1980 MB
        |TV layout, Lite mode, in en-GB
        |2026-12-29 10:00, 12 s after the start, on the page home, thread main
        |
        |java.lang.NullPointerException: a "name" + 100%
        |$places
    """.trimMargin()

    private val deepInAndroid = """
        |IllegalArgumentException at GuideKt.Guide
        |OpenTV 0.18.0 (55, github)
        |Android 9 (28), Box, 980 MB
        |TV layout, in de-DE
        |2026-12-29 10:00, 3 s after the start, on the page guide, thread main
        |
        |java.lang.IllegalArgumentException: Key [hidden] was already used
        |    at androidx.compose.ui.layout.Subcompose.subcompose(SubcomposeLayout.kt:447)
        |    at androidx.compose.ui.layout.Subcompose.a(Unknown Source)
        |    at androidx.compose.ui.layout.Subcompose.b(SubcomposeLayout.kt:448)
        |    at androidx.compose.ui.layout.Subcompose.c(SubcomposeLayout.kt:449)
        |    at app.opentv.ui.guide.GuideKt.Guide(Guide.kt:12)
        |    ... 40 more
        |Caused by: java.lang.IllegalStateException
        |    at java.util.HashMap.put(HashMap.java:1)
        |    ... 44 more
    """.trimMargin()

    private fun boxes(link: String): Map<String, String> {
        assertThat(link).startsWith("https://github.com/opentvproject/opentv/issues/new?")
        return URI(link).rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    }

    @Test
    fun `the form is filled in as far as the address can hold it`() {
        val link = CrashReport.link(note)
        assertThat(link.length).isIn(6_500..7_000)
        val boxes = boxes(link)
        assertThat(boxes.keys).containsExactly("template", "title", "version", "device", "logs")
        assertThat(boxes["title"]).isEqualTo("Crash: NullPointerException at HomeScreenKt.HomeScreen")
        assertThat(boxes["version"]).isEqualTo("0.18.0 (55, github)")
        assertThat(boxes["device"]).isEqualTo("Android 11 (30), Google Chromecast & Co, 1980 MB")
        val logs = boxes.getValue("logs")
        assertThat(note).contains(logs)
        assertThat(logs).startsWith("OpenTV 0.18.0")
        assertThat(logs).contains("a \"name\" + 100%")
        // Only whole lines.
        assertThat(note.lines()).containsAtLeastElementsIn(logs.trimEnd().lines())
    }

    @Test
    fun `a camera can read the one on a television`() {
        val link = CrashReport.shortLink(note)
        assertThat(link.length).isIn(600..700)
        // 320 dp on a television with 1,080 lines, and on one with 720.
        for (side in listOf(640, 426)) {
            val code = QrCodes.render(link, side)!!
            assertThat(code.width).isEqualTo(side)
            val pixels = IntArray(side * side).also { code.getPixels(it, 0, side, 0, 0, side, side) }
            val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels))))
            assertThat(read.text).isEqualTo(link)
        }
    }

    @Test
    fun `the one on a television says what matters first`() {
        val logs = boxes(CrashReport.shortLink(deepInAndroid)).getValue("logs")
        assertThat(logs.lines()).containsExactly(
            "TV layout, in de-DE",
            "2026-12-29 10:00, 3 s after the start, on the page guide, thread main",
            "java.lang.IllegalArgumentException: Key [hidden] was already used",
            "androidx.compose.ui.layout.Subcompose.subcompose:447",
            "androidx.compose.ui.layout.Subcompose.a",
            "androidx.compose.ui.layout.Subcompose.c:449",
            "app.opentv.ui.guide.GuideKt.Guide:12",
            "Caused by: java.lang.IllegalStateException",
            "java.util.HashMap.put:1",
            "",
        ).inOrder()
    }

    @Test
    fun `a note that isn't what it should be does no harm`() {
        assertThat(boxes(CrashReport.link("")).getValue("title")).isEqualTo("Crash: ")
        assertThat(boxes(CrashReport.shortLink("One line")).getValue("title")).isEqualTo("Crash: One line")
    }
}
