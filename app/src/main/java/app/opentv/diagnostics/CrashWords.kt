/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import java.util.Collections
import java.util.IdentityHashMap

/**
 * Puts a crash into words, without what is nobody else's business.
 *
 * Where in the code it happened says nothing about the viewer. What the error says can: an address holds
 * the provider's name, and mostly the user's name and password too. So whatever looks like an address,
 * a login or a file of the viewer's is taken out before anything is written down.
 */
object CrashWords {

    /** The error and what caused it, each with where it happened. */
    fun of(error: Throwable): String = buildString {
        val told = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var next: Throwable? = error
        var before = emptyList<StackTraceElement>()
        while (next != null && told.size < MOST_CAUSES && told.add(next)) {
            if (told.size > 1) append("Caused by: ")
            append(next.javaClass.name)
            next.message?.let { append(": ").append(clean(it).take(MOST_OF_A_MESSAGE)) }
            appendLine()
            val places = next.stackTrace.asList()
            // As Java does it: the end that a cause shares with what it caused is only counted.
            val shared = places.asReversed().zip(before.asReversed()).takeWhile { (one, other) -> one == other }.size
            val own = places.dropLast(shared)
            own.take(MOST_PLACES).forEach { appendLine("    at $it") }
            val more = places.size - minOf(own.size, MOST_PLACES)
            if (more > 0) appendLine("    ... $more more")
            before = places
            next = next.cause
        }
    }

    /** "IllegalStateException at HomeScreenKt.GuideGrid": the first place in the app itself, if there is one. */
    fun headline(error: Throwable): String {
        // What ended the app is often only the wrapping. The innermost cause is the fault.
        val told = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var fault = error
        while (told.add(fault)) fault = fault.cause ?: break
        val place = generateSequence(error) { it.cause }.take(MOST_CAUSES)
            .flatMap { it.stackTrace.asSequence() }.firstOrNull { it.className.startsWith("app.opentv.") }
        val at = place?.let { " at ${it.className.substringAfterLast('.')}.${it.methodName}" }.orEmpty()
        return fault.javaClass.simpleName.ifEmpty { fault.javaClass.name } + at
    }

    /**
     * [note] once more without the viewer's own [secrets], whatever they look like. Only what an error says
     * is gone through. The rest of a note is the names of things in the code, and somebody whose user name
     * is "media" would end up with a report that nobody can read.
     */
    fun withoutSecrets(note: String, secrets: Collection<String>): String {
        val hidden = secrets.filter { it.length >= SHORTEST_SECRET }.sortedByDescending { it.length }
        val head = note.substringBefore("\n\n", "")
        return head + note.removePrefix(head).lines().joinToString("\n") { line ->
            if (CODE.containsMatchIn(line)) return@joinToString line
            val name = NAMED.find(line)?.value.orEmpty()
            name + hidden.fold(line.removePrefix(name)) { left, secret -> left.replace(secret, HIDDEN, ignoreCase = true) }
        }
    }

    /** [text] without addresses, logins and the viewer's own files. */
    fun clean(text: String): String {
        var left = ANSWER.replace(text) { "${it.groupValues[1]}$HIDDEN" }
        left = ADDRESS.replace(left, HIDDEN)
        left = MAIL.replace(left, HIDDEN)
        left = LOOKED_UP.replace(left) { "${it.groupValues[1]}$HIDDEN" }
        left = LOGIN.replace(left) { "${it.groupValues[1]}$HIDDEN" }
        left = VIEWERS_FILE.replace(left, HIDDEN)
        left = PATH.replace(left) { if (SYSTEM_FILE.containsMatchIn(it.value)) it.value else HIDDEN }
        left = NUMBERS.replace(left, HIDDEN)
        return NAMES.replace(left) { if (HARMLESS.matches(it.value)) it.value else HIDDEN }
    }

    /** What stands where something has been taken out. */
    const val HIDDEN = "[hidden]"

    /** A place in the code, or what a thread that hangs is waiting for. */
    private val CODE = Regex("""^\s+(?:at |- |native: |\.\.\. )""")

    /** The kind of error, which is what the line of one begins with. */
    private val NAMED = Regex("""^(?:Caused by: )?[\w.$]+(?=: |$)""")

    /** What a provider answered, of which the error shows a part. */
    private val ANSWER = Regex("""(JSON input: ).*""", RegexOption.DOT_MATCHES_ALL)
    private val ADDRESS = Regex("""[A-Za-z][A-Za-z0-9+.-]*://[^\s"'<>]+""")
    private val MAIL = Regex("""[^\s"'<>=]+@[^\s"'<>]+""")

    /** A server's name on its own needs no dot in it: "Unable to resolve host "tvserver"", "Failed to connect to tvserver/192.168.1.5:9981". */
    private val LOOKED_UP = Regex("""((?:host(?:name)?|connect to|connection to):?\s+"?)(?!\[hidden])[^\s",;]+""", RegexOption.IGNORE_CASE)
    private val LOGIN = Regex(
        """((?:user(?:name)?|pass(?:word)?|token|api_?key|key|auth\w*|secret|mac|sn|pin)"?\s*[=:]\s*"?)(?!\[hidden])[^\s&,;)"}]+""",
        RegexOption.IGNORE_CASE,
    )

    /** A film or a recording, whose name may have spaces in it. Android's errors go on with a colon after one. */
    private val VIEWERS_FILE = Regex(
        """/(?:storage|sdcard|mnt|data/media|data/(?:data|user/\d+)/app\.opentv[^/]*/(?!databases/|shared_prefs/))[^"\n]*?(?=: |"|$)""",
        RegexOption.MULTILINE,
    )
    private val PATH = Regex("""/[^\s"',;:()/]+(?:/[^\s"',;:()]*)+""")
    private val SYSTEM_FILE = Regex("""^/(?:data/app|system|system_ext|product|apex|vendor)/|/app\.opentv[^/]*/(?:databases|shared_prefs)/""")

    /** 192.168.1.5, and what has at least three colons in it: a MAC address or the longer kind of IP address. */
    private val NUMBERS = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b|(?<![\w:])[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){3,}(?![\w:])""")

    /**
     * "line.example.com". The name of a class has dots as well, but its last part starts with a capital
     * letter, which the last part of a server's name, as the app writes it, never does.
     */
    private val NAMES = Regex("""(?<![\w.$/])(?:[A-Za-z0-9_-]+\.)+[a-z]{2,}(?![\w.$(])""")
    private val HARMLESS = Regex(
        """app\.opentv(?:\.debug)?|lib[\w-]+\.so|[\w-]+\.(?:db|apk|dex)|(?:com\.(?:android|google|amazon)|androidx?|javax?|kotlinx?|coil3|okhttp3|okio)(?:\.\w+)+""",
    )

    private const val SHORTEST_SECRET = 3
    private const val MOST_CAUSES = 6
    private const val MOST_PLACES = 45
    private const val MOST_OF_A_MESSAGE = 600
}
