/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import app.opentv.diagnostics.CrashWords.clean
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import org.junit.Test

/** What a crash says about the code has to come through, and what it says about the viewer must not. */
class CrashWordsTest {

    @Test
    fun `addresses, logins and names of servers are taken out`() {
        val told = listOf(
            "Unable to parse http://tv.example.com:8080/live/ada/s3cret/12.ts",
            "Failed to connect to tv.example.com/203.0.113.7:8080",
            "Failed to connect to tvserver/192.168.1.5:9981",
            "Unable to resolve host \"tvserver\": No address associated with hostname",
            "Hostname tvserver not verified",
            "Invalid URL host: \"tvserver\"",
            "unexpected end of stream on com.android.okhttp.Address@1, http://tvserver/...",
            "GET /live/ada/s3cret/12.ts refused",
            "username=ada&password=s3cret",
            "{\"username\":\"ada\",\"password\": \"s3cret\"}",
            "Token: s3cret",
            "portal wants mac=00:1A:79:12:34:56 of ada@example.com",
            "no route to 00:1A:79:12:34:56 or fe80::1a2b:3c4d:5e6f:7a8b",
            "Unexpected JSON token at offset 7: at path: $\nJSON input: {\"user_info\":{\"username\":\"ada\"}}",
            "/storage/emulated/0/Movies/tvserver of ada (2020).mkv: open failed: ENOENT (No such file or directory)",
            "/data/user/0/app.opentv/files/recordings/tvserver of ada.ts: open failed: ENOSPC (No space left on device)",
            "smb://tvserver/recordings/ada.ts",
            "content://com.example.files/document/ada",
        )
        for (words in told) {
            val left = clean(words)
            for (own in listOf("example", "tvserver", "ada", "s3cret", "192.168", "203.0", "00:1A", "3c4d")) {
                assertWithMessage("«$words» became «$left»").that(left).doesNotContain(own)
            }
            assertWithMessage(words).that(left).contains(CrashWords.HIDDEN)
        }
        assertThat(clean(told[14])).endsWith(": open failed: ENOENT (No such file or directory)")
        assertThat(clean(told[1])).startsWith("Failed to connect to ")
    }

    @Test
    fun `what the fault can be found by stays`() {
        for (words in listOf(
            "Index 5 out of bounds for length 5",
            "Attempt to invoke virtual method 'java.lang.String app.opentv.data.model.Channel.getName()' on a null object reference",
            "Key \"movie:12\" was already used. If you are using LazyColumn/Row please make sure you provide a unique key for each item.",
            "Unable to start receiver app.opentv.recording.RecordingReceiver: java.lang.SecurityException",
            "Context.startForegroundService() did not then call Service.startForeground()",
            "dlopen failed: library \"libffmpegJNI.so\" not found",
            "unable to open database file (code 14 SQLITE_CANTOPEN): /data/user/0/app.opentv/databases/opentv.db",
            "Didn't find class \"app.opentv.Missing\" on path: DexPathList[[zip file \"/data/app/app.opentv-1/base.apk\"]]",
            "UNIQUE constraint failed: channels.sourceId, channels.providerStreamId (code 2067)",
            "Process app.opentv ended at 21:05:33",
            "Permission Denial: starting Intent { act=android.intent.action.VIEW cmp=com.android.tv/.Main }",
        )) {
            assertThat(clean(words)).isEqualTo(words)
        }
    }

    @Test
    fun `every cause is told, with the places it doesn't share`() {
        val cause = IOException("Failed to connect to tvserver/192.168.1.5:9981")
        val error = IllegalStateException("The guide couldn't be read", cause)
        val words = CrashWords.of(error).lines()
        assertThat(words.first()).isEqualTo("java.lang.IllegalStateException: The guide couldn't be read")
        assertThat(words[1]).startsWith("    at app.opentv.diagnostics.CrashWordsTest.")
        val second = words.indexOf("Caused by: java.io.IOException: Failed to connect to ${CrashWords.HIDDEN}")
        assertThat(second).isGreaterThan(1)
        assertThat(words[second + 1]).startsWith("    at app.opentv.diagnostics.CrashWordsTest.")
        assertThat(words[second + 2]).matches("    \\.\\.\\. \\d+ more")
    }

    @Test
    fun `one that has itself as its cause, and one that goes on for ever, come to an end`() {
        val one = IOException("one")
        val other = IOException("other", one)
        one.initCause(other)
        assertThat(CrashWords.of(one).lines().count { it.startsWith("Caused by") }).isEqualTo(1)
        assertThat(CrashWords.headline(one)).startsWith("IOException at ")

        fun round(times: Int): Unit = if (times == 0) throw StackOverflowError() else round(times - 1)
        val deep = runCatching { round(500) }.exceptionOrNull()!!
        assertThat(CrashWords.of(deep).lines().size).isLessThan(50)
        assertThat(CrashWords.of(deep)).contains(" more")
    }

    @Test
    fun `the headline is the fault itself and the first place in the app`() {
        val error = RuntimeException("Unable to create application", NullPointerException())
        assertThat(CrashWords.headline(error))
            .isEqualTo("NullPointerException at CrashWordsTest.the headline is the fault itself and the first place in the app")
        val elsewhere = IllegalStateException().apply { stackTrace = arrayOf(StackTraceElement("android.os.Looper", "loop", "Looper.java", 1)) }
        assertThat(CrashWords.headline(elsewhere)).isEqualTo("IllegalStateException")
    }

    @Test
    fun `the viewer's own words are taken out of what an error says, and not out of the code`() {
        val note = """
            |IllegalStateException at PlayerController.media
            |OpenTV 0.18.0 (55, github)
            |Android 11 (30), Media Box, 980 MB
            |
            |java.lang.IllegalStateException: Ada's Telly said no to MEDIA
            |    at androidx.media3.exoplayer.ExoPlayerImpl.media(ExoPlayerImpl.java:12)
            |Caused by: app.opentv.media.MediaException: media
            |    ... 12 more
        """.trimMargin()
        val left = CrashWords.withoutSecrets(note, listOf("media", "Ada's Telly", "no", ""))
        assertThat(left.lines()).containsExactlyElementsIn(
            note.replace("Ada's Telly said no to MEDIA", "[hidden] said no to [hidden]").replace("MediaException: media", "MediaException: [hidden]").lines(),
        ).inOrder()
        assertThat(CrashWords.withoutSecrets("no head", listOf("head"))).isEqualTo("no [hidden]")
    }
}
