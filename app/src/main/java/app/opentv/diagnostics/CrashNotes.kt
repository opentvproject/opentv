/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import app.opentv.BuildConfig
import app.opentv.core.AppSettings
import app.opentv.core.DeviceMemory
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the app writes down when it ends without being asked to, so that whoever it happened to can tell
 * the project. Up to 0.17.5 a crash left nothing behind.
 *
 * Nothing is sent from here. The notes lie in a folder that no backup reads, until the viewer passes one
 * on or deletes them. [CrashWords] keeps addresses and logins out of them.
 */
class CrashNotes(private val folder: File) {

    /** The last one written down, if there is any. */
    @Synchronized
    fun latest(): String? = runCatching { files().firstOrNull()?.readText() }.getOrNull()

    /** @param seen whether the viewer has noticed. What ends in the background is written down, but not brought up. */
    @Synchronized
    fun add(text: String, seen: Boolean) {
        folder.mkdirs()
        // Not by the clock. Many boxes think it is 1970 until they have asked the network.
        val number = (files().firstOrNull()?.let(::numberOf) ?: 0) + 1
        File(folder, "$number${if (seen) NEW else KNOWN}").writeText(text.take(MOST_OF_A_NOTE))
        files().drop(KEPT).forEach(File::delete)
    }

    /**
     * Whether to tell the viewer that there is a new one, which is then no longer new. Once a day will do.
     * Where the app fails again and again, a window about it every time is only one thing more in the way.
     */
    @Synchronized
    fun shouldTell(nowMillis: Long): Boolean = runCatching {
        val new = files().filter { it.name.endsWith(NEW) }.ifEmpty { return false }
        new.forEach { it.renameTo(File(folder, it.name.removeSuffix(NEW) + KNOWN)) }
        if (nowMillis - mark(TOLD) in 0 until DAY_MILLIS) return false
        setMark(TOLD, nowMillis)
        true
    }.getOrDefault(false)

    @Synchronized
    fun clear() = files().forEach(File::delete)

    /** The newest first. */
    private fun files(): List<File> = folder.listFiles().orEmpty()
        .filter { it.name.endsWith(KNOWN) }.sortedByDescending(::numberOf)

    private fun numberOf(file: File) = file.name.substringBefore('.').toIntOrNull() ?: 0

    private fun mark(name: String): Long = runCatching { File(folder, name).readText().toLong() }.getOrDefault(0)

    private fun setMark(name: String, millis: Long) {
        folder.mkdirs()
        File(folder, name).writeText("$millis")
    }

    /** From now on, whatever crashes the app is written down first. Android does its part as before. */
    fun watch(context: Context) {
        val app = context.applicationContext ?: context
        // Android always has one, which shows its message and ends the app.
        val android = Thread.getDefaultUncaughtExceptionHandler() ?: return
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Nothing that goes wrong in here may keep it from that.
            try {
                val at = System.currentTimeMillis()
                val note = head(app, CrashWords.headline(error), at, thread.name) + "\n" + CrashWords.of(error)
                val now = RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
                add(note, seen = now.importance <= IMPORTANCE_VISIBLE)
            } catch (_: Throwable) {
            }
            android.uncaughtException(thread, error)
        }
    }

    /**
     * Writes down how the app ended if it couldn't do so itself, because it had stopped answering, because
     * it crashed outside of the Kotlin code, or because Android needed its memory while it was in use.
     * Android remembers that since version 11. What was before the first time this runs is left alone.
     */
    fun askAndroid(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val manager = context.getSystemService(ActivityManager::class.java) ?: return
        val asked = mark(ASKED)
        setMark(ASKED, System.currentTimeMillis())
        if (asked == 0L) return
        val ends = manager.getHistoricalProcessExitReasons(null, 0, ENDS_LOOKED_AT)
        for (end in ends.filter { it.timestamp > asked && it.processName == context.packageName }.sortedBy { it.timestamp }) {
            val what = whatHappened(end) ?: continue
            val where = when (end.reason) {
                ApplicationExitInfo.REASON_ANR -> whereItHung(end)
                ApplicationExitInfo.REASON_CRASH_NATIVE -> whereItCrashed(end)
                else -> ""
            }
            val details = listOf(CrashWords.clean(end.description.orEmpty()), circumstances(end), where)
            val note = head(context, what, end.timestamp) + "\n" + details.filter(String::isNotBlank).joinToString("\n\n")
            add(note, seen = end.importance <= IMPORTANCE_VISIBLE)
        }
    }

    /** Null for an end that is as it should be, and for a crash, which the app has written down itself. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun whatHappened(end: ApplicationExitInfo): String? {
        val inUse = end.importance <= IMPORTANCE_VISIBLE
        return when (end.reason) {
            ApplicationExitInfo.REASON_ANR -> "OpenTV stopped answering"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "OpenTV crashed outside of its Kotlin code"
            ApplicationExitInfo.REASON_LOW_MEMORY -> OUT_OF_MEMORY.takeIf { inUse }
            // Not every device can say that it was for the memory. Killed is killed.
            ApplicationExitInfo.REASON_SIGNALED ->
                OUT_OF_MEMORY.takeIf { inUse && end.status == SIGKILL && !ActivityManager.isLowMemoryKillReportSupported() }
            else -> null
        }
    }

    /** What the app was at, see [leaveWord], and how much memory it had the last time that Android looked. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun circumstances(end: ApplicationExitInfo): String = buildList {
        end.processStateSummary?.let { add(CrashWords.clean(it.decodeToString())) }
        if (end.pss > 0) add("with ${end.pss / 1024} MB of memory at Android's last look")
    }.joinToString(", ")

    @RequiresApi(Build.VERSION_CODES.R)
    private fun whereItHung(end: ApplicationExitInfo): String = runCatching {
        end.traceInputStream?.bufferedReader()?.useLines(::mainThread)
    }.getOrNull().orEmpty()

    /** Android 11 keeps this to itself. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun whereItCrashed(end: ApplicationExitInfo): String =
        runCatching { end.traceInputStream?.use { Tombstone.tell(it.readBytes()) } }.getOrNull().orEmpty()

    /** What a report of this device has to say before anything else, in the language of the project. */
    private fun head(context: Context, what: String, atMillis: Long, thread: String? = null): String = buildString {
        appendLine(what)
        appendLine("OpenTV ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.FLAVOR})")
        appendLine("Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${device()}, ${DeviceMemory.totalMb(context)} MB")
        val settings = runCatching { AppSettings.get(context) }.getOrNull()
        if (settings != null) append("${settings.appMode.value} layout, ")
        if (settings?.liteMode?.value == true) append("Lite mode, ")
        appendLine("in ${Locale.getDefault().toLanguageTag()}")
        append(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(atMillis)))
        if (thread != null) {
            append(", ${(SystemClock.elapsedRealtime() - startedAt) / 1000} s after the start, ${doing()}")
            append(", thread ${CrashWords.clean(thread)}")
        }
        appendLine()
    }

    companion object {
        /** Which page of the app is open: the pattern of its route, so without what it is about. */
        @Volatile var page: String? = null

        /** Whether channels, films and the guide are being fetched again. */
        @Volatile var refreshing = false
        private val startedAt = SystemClock.elapsedRealtime()

        private fun doing() = "on the page ${page ?: "?"}" + if (refreshing) ", during a refresh" else ""

        /**
         * Tells Android what the app is at. If Android ends it for its memory, there is no time left to write
         * that down. Android gives it back with the reason for the end, see [askAndroid].
         */
        fun leaveWord(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
            val word = doing().encodeToByteArray()
            runCatching {
                context.getSystemService(ActivityManager::class.java)?.setProcessStateSummary(word.copyOf(minOf(word.size, LONGEST_WORD)))
            }
        }

        fun of(context: Context) = CrashNotes(File(context.noBackupFilesDir, "crashes"))

        /** "Google Chromecast", and not "google google TV" where the model has the maker's name in it already. */
        fun device(maker: String = Build.MANUFACTURER, model: String = Build.MODEL): String =
            if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model"

        /**
         * What the main thread was at when the app stopped answering, out of everything that Android wrote
         * down about all of its threads. If it was waiting for another one, that one too.
         */
        internal fun mainThread(lines: Sequence<String>): String {
            val told = StringBuilder()
            var telling = false
            var other: String? = null
            for (line in lines) {
                if (line.startsWith('"')) {
                    telling = if (told.isEmpty()) line.startsWith("\"main\"") else other != null && " tid=$other " in "$line "
                    if (telling) told.appendLine("\"${CrashWords.clean(line.drop(1).substringBefore('"'))}\":")
                    continue
                }
                if (!telling) continue
                val text = line.trim()
                if (text.isEmpty()) {
                    telling = false
                    // A second one has been told, or there is none to tell.
                    if (other == null || told.lineSequence().count { it.startsWith('"') } > 1) break
                    continue
                }
                if (text.startsWith("at ") || text.startsWith("- ") || text.startsWith("native: ")) told.appendLine("    $text")
                HELD_BY.find(text)?.let { if (other == null) other = it.groupValues[1] }
            }
            return told.toString().trimEnd()
        }

        private val HELD_BY = Regex("""held by thread (\d+)""")
        private const val OUT_OF_MEMORY = "Android ended OpenTV while it was in use, for want of memory"
        private const val SIGKILL = 9
        private const val ENDS_LOOKED_AT = 10
        private const val ASKED = "asked"
        private const val TOLD = "told"
        private const val DAY_MILLIS = 24 * 60 * 60_000L

        /** How the name of a note ends that the viewer has yet to hear of, and how all of them do. */
        private const val NEW = ".new.txt"
        private const val KNOWN = ".txt"
        private const val KEPT = 3
        private const val MOST_OF_A_NOTE = 24_000

        /** Android doesn't take more. */
        private const val LONGEST_WORD = 128
    }
}
