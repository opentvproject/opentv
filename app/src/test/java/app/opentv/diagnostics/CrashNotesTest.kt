/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
import android.app.Application
import android.app.ApplicationExitInfo
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class CrashNotesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val notes = CrashNotes.of(app)
    private val before = Thread.getDefaultUncaughtExceptionHandler()
    private val seenByAndroid = mutableListOf<Throwable>()

    @Before
    fun setUp() {
        Thread.setDefaultUncaughtExceptionHandler { _, error -> seenByAndroid += error }
    }

    @After
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(before)
        CrashNotes.page = null
        CrashNotes.refreshing = false
    }

    private fun crash(error: Throwable) =
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), error)

    @Test
    fun `a crash is written down, and goes on to Android`() {
        notes.watch(app)
        CrashNotes.page = "player/{channelId}"
        val error = IOException("Failed to connect to tvserver/192.168.1.5:9981")
        crash(error)

        assertThat(seenByAndroid).containsExactly(error)
        val note = notes.latest()!!.lines()
        assertThat(note[0]).startsWith("IOException at CrashNotesTest.")
        assertThat(note[1]).startsWith("OpenTV ")
        assertThat(note[2]).startsWith("Android 13 (33), ")
        assertThat(note[3]).isEqualTo("PHONE layout, in en-US")
        assertThat(note[4]).contains(" s after the start, on the page player/{channelId}, thread ")
        assertThat(note[5]).isEmpty()
        assertThat(note[6]).isEqualTo("java.io.IOException: Failed to connect to ${CrashWords.HIDDEN}")
        assertThat(note[7]).startsWith("    at app.opentv.diagnostics.CrashNotesTest.")
    }

    @Test
    fun `if it can't be written down, Android still hears of it`() {
        // A file where the folder should be.
        app.noBackupFilesDir.resolve("crashes").writeText("")
        notes.watch(app)
        val error = IllegalStateException()
        crash(error)
        assertThat(seenByAndroid).containsExactly(error)
        assertThat(notes.latest()).isNull()
        assertThat(notes.shouldTell(NOON)).isFalse()
    }

    @Test
    fun `the viewer is told once, and once a day at most`() {
        assertThat(notes.shouldTell(NOON)).isFalse()
        notes.add("one", seen = true)
        assertThat(notes.shouldTell(NOON + 1)).isTrue()
        assertThat(notes.shouldTell(NOON + 2)).isFalse()
        assertThat(notes.latest()).isEqualTo("one")

        notes.add("two", seen = true)
        assertThat(notes.shouldTell(NOON + 2 * HOUR)).isFalse()
        assertThat(notes.latest()).isEqualTo("two")
        // It isn't brought up a day later either. That would be about something long past.
        assertThat(notes.shouldTell(NOON + 30 * HOUR)).isFalse()

        notes.add("three", seen = true)
        assertThat(notes.shouldTell(NOON + 31 * HOUR)).isTrue()
        // Many boxes think it is 1970 until they have asked the network.
        notes.add("four", seen = true)
        assertThat(notes.shouldTell(10)).isTrue()
        assertThat(notes.latest()).isEqualTo("four")
    }

    @Test
    fun `what ends unseen is written down, but not brought up`() {
        notes.add("in the background", seen = false)
        assertThat(notes.shouldTell(NOON)).isFalse()
        assertThat(notes.latest()).isEqualTo("in the background")
    }

    @Test
    fun `the last three are kept until they are deleted`() {
        for (number in 1..12) notes.add("$number", seen = number % 2 == 0)
        assertThat(notes.latest()).isEqualTo("12")
        assertThat(app.noBackupFilesDir.resolve("crashes").list()).hasLength(3)
        assertThat(notes.shouldTell(NOON)).isTrue()
        notes.clear()
        assertThat(notes.latest()).isNull()
        assertThat(notes.shouldTell(NOON + 90 * HOUR)).isFalse()
    }

    private fun ended(
        reason: Int, status: Int = 0, importance: Int = IMPORTANCE_FOREGROUND, trace: ByteArray? = null,
        process: String = app.packageName, inMillis: Long = 1_000,
    ) {
        shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder().setProcessName(process).setPid(1).setReason(reason).setStatus(status)
                .setImportance(importance).setTimestamp(System.currentTimeMillis() + inMillis)
                .setDescription("user request after error: Input dispatching timed out")
                .also { builder -> trace?.let { builder.setTraceInputStream(it.inputStream()) } }.build(),
        )
    }

    @Test
    fun `what Android knows about an end that the app couldn't write down`() {
        ended(ApplicationExitInfo.REASON_CRASH_NATIVE, inMillis = -1_000)
        notes.askAndroid(app)
        // That was before the app began to ask.
        assertThat(notes.latest()).isNull()

        ended(ApplicationExitInfo.REASON_ANR, trace = HANGS.toByteArray())
        notes.askAndroid(app)
        val note = notes.latest()!!
        assertThat(note).startsWith("OpenTV stopped answering\nOpenTV ")
        assertThat(note).contains("\n\nuser request after error: Input dispatching timed out\n\n\"main\":\n    at android.database.sqlite.")
        assertThat(note).contains("\"DefaultDispatcher-worker-3\":\n    at app.opentv.data.db.Slow.write(Slow.kt:7)")
        assertThat(note).doesNotContain("Signal Catcher")
        assertThat(note).doesNotContain("Another.thing")
        assertThat(notes.shouldTell(NOON)).isTrue()
    }

    @Test
    fun `where it was when it crashed outside of the Kotlin code`() {
        notes.askAndroid(app)
        ended(ApplicationExitInfo.REASON_CRASH_NATIVE, trace = TombstoneTest.DECODER)
        notes.askAndroid(app)
        val note = notes.latest()!!
        assertThat(note).startsWith("OpenTV crashed outside of its Kotlin code\nOpenTV ")
        assertThat(note).contains("SIGSEGV, thread CodecLooper\n    native: libcodec2_client.so android::Codec2Client::Component::queue")
        assertThat(CrashReport.shortLink(note)).contains("native%3A+libcodec2_client.so+android%3A%3ACodec2Client")

        // Something else than expected, as from a version of Android to come.
        ended(ApplicationExitInfo.REASON_CRASH_NATIVE, trace = "text".toByteArray(), inMillis = 60_000)
        notes.askAndroid(app)
        assertThat(notes.latest()).startsWith("OpenTV crashed outside of its Kotlin code\n")
        assertThat(notes.latest()).doesNotContain("native:")
    }

    @Test
    fun `only ends that are not as they should be count`() {
        notes.askAndroid(app)
        ended(ApplicationExitInfo.REASON_USER_REQUESTED)
        ended(ApplicationExitInfo.REASON_CRASH)
        ended(ApplicationExitInfo.REASON_EXIT_SELF)
        ended(ApplicationExitInfo.REASON_LOW_MEMORY, importance = IMPORTANCE_CACHED)
        ended(ApplicationExitInfo.REASON_SIGNALED, status = 9, importance = IMPORTANCE_CACHED)
        ended(ApplicationExitInfo.REASON_SIGNALED, status = 15)
        ended(ApplicationExitInfo.REASON_ANR, process = "app.opentv.debug:somebody_else")
        notes.askAndroid(app)
        assertThat(notes.latest()).isNull()
    }

    @Test
    fun `being ended for its memory counts while the app is in use`() {
        notes.askAndroid(app)
        ended(ApplicationExitInfo.REASON_LOW_MEMORY)
        notes.askAndroid(app)
        assertThat(notes.latest()).startsWith("Android ended OpenTV while it was in use, for want of memory\n")
    }

    @Test
    fun `what the app was at comes back with it, and how much memory it had`() {
        val page = "on the page player/{channelId}, during a refresh"
        recordLowMemoryExit(page, 312_000L)
        assertThat(notes.latest()!!.lines()).contains("$page, with 304 MB of memory at Android's last look")
    }

    @Test
    fun `the page is reported without a memory figure when Android supplied none`() {
        recordLowMemoryExit("on the page ?", 0L)
        assertThat(notes.latest()!!.lines()).contains("on the page ?")
    }

    private fun recordLowMemoryExit(page: String, pss: Long) {
        notes.askAndroid(app)
        shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder().setProcessName(app.packageName).setPid(1).setReason(ApplicationExitInfo.REASON_LOW_MEMORY)
                .setImportance(IMPORTANCE_FOREGROUND).setTimestamp(System.currentTimeMillis() + 1_000).setPss(pss)
                .setProcessStateSummary(page.toByteArray()).build(),
        )
        notes.askAndroid(app)
    }

    @Test
    fun `it leaves word of the page and of a refresh`() {
        CrashNotes.page = "player/{channelId}"
        CrashNotes.refreshing = true
        notes.watch(app)
        crash(IllegalStateException())
        assertThat(notes.latest()).contains(" s after the start, on the page player/{channelId}, during a refresh, thread ")

        // Android takes 128 letters. More would end the app, of all things.
        CrashNotes.page = "p".repeat(500)
        CrashNotes.leaveWord(app)
    }

    @Test
    @Config(sdk = [28])
    fun `an older Android can't be asked`() {
        notes.askAndroid(app)
        notes.askAndroid(app)
        assertThat(notes.latest()).isNull()
    }

    @Test
    fun `a device goes by its maker once`() {
        assertThat(CrashNotes.device("Google", "Chromecast")).isEqualTo("Google Chromecast")
        assertThat(CrashNotes.device("samsung", "Samsung Tab")).isEqualTo("Samsung Tab")
    }

    private companion object {
        const val HOUR = 60 * 60_000L
        const val NOON = 1_800_000_000_000L

        /** What Android writes down of a program that hangs, cut short. */
        val HANGS = """
            |----- pid 4711 at 2026-12-29 10:00:00.000000000+0000 -----
            |Cmd line: app.opentv
            |
            |DALVIK THREADS (31):
            |"Signal Catcher" daemon prio=10 tid=6 Runnable
            |  | group="system" sCount=0
            |  at Another.thing(Native method)
            |
            |"main" prio=5 tid=1 Blocked
            |  | group="main" sCount=1
            |  | state=S schedstat=( 1 2 3 ) utm=1 stm=1 core=1 HZ=100
            |  at android.database.sqlite.SQLiteConnectionPool.waitForConnection(SQLiteConnectionPool.java:726)
            |  - waiting to lock <0x0e57c91f> (a java.lang.Object) held by thread 23
            |  at app.opentv.ui.MainScreenKt.Rail(MainScreen.kt:120)
            |
            |"OkHttp Dispatcher" prio=5 tid=2 Waiting
            |  at Another.thing(Native method)
            |
            |"DefaultDispatcher-worker-3" daemon prio=5 tid=23 Runnable
            |  | group="main"
            |  at app.opentv.data.db.Slow.write(Slow.kt:7)
            |  - locked <0x0e57c91f> (a java.lang.Object)
            |
            |"Last" prio=5 tid=24 Waiting
            |  at Another.thing(Native method)
            |
        """.trimMargin()
    }
}
