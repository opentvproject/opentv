/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

/**
 * What Android writes down when an app crashes outside of its Kotlin code, in a video decoder for one. From
 * version 12 on the app gets to see it: a message in the short form of protocol buffers, which Android's own
 * code describes in tombstone.proto. Only the few things that lead to the place are read out of it here.
 */
internal object Tombstone {

    /** The signal, the thread, and the first places it was at, a line each. Empty where there is no making it out. */
    fun tell(record: ByteArray): String = runCatching {
        val crashed = fields(record).first { it.number == TID }.value
        val signal = fields(record).firstOrNull { it.number == SIGNAL }
            ?.let { signal -> fields(signal.bytes).firstOrNull { it.number == SIGNAL_NAME }?.text }
        val message = fields(record).firstOrNull { it.number == ABORT_MESSAGE }?.text
        val thread = fields(record).filter { it.number == THREADS }.map { fields(it.bytes).toList() }
            .firstOrNull { entry -> entry.any { it.number == KEY && it.value == crashed } }
            ?.firstOrNull { it.number == VALUE }?.let { fields(it.bytes).toList() }.orEmpty()
        val name = thread.firstOrNull { it.number == THREAD_NAME }?.text
        buildString {
            appendLine(listOfNotNull(signal, name?.let { "thread ${CrashWords.clean(it)}" }).joinToString())
            if (!message.isNullOrBlank()) appendLine(CrashWords.clean(message).take(MOST_OF_A_MESSAGE))
            thread.filter { it.number == PLACE }.take(PLACES).forEach { appendLine("    native: ${place(it.bytes)}") }
        }.trim()
    }.getOrDefault("")

    /** "libcodec2_client.so android::Codec2Client::Component::queue": the file without its folder, the function without its brackets. */
    private fun place(frame: ByteArray): String {
        val parts = fields(frame).toList()
        val file = parts.firstOrNull { it.number == FILE_NAME }?.text.orEmpty().substringAfterLast('/').ifEmpty { "?" }
        val function = parts.firstOrNull { it.number == FUNCTION_NAME }?.text.orEmpty().substringBefore('(').take(MOST_OF_A_NAME)
        val at = parts.firstOrNull { it.number == PLACE_IN_FILE }?.value ?: 0
        return "$file ${function.ifEmpty { "0x${at.toString(16)}" }}"
    }

    private class Field(val number: Int, val value: Long, val bytes: ByteArray) {
        val text get() = bytes.decodeToString()
    }

    private val NOTHING = ByteArray(0)

    /** One after the other: a number that says which it is and of what kind, then the thing itself. */
    private fun fields(message: ByteArray): Sequence<Field> = sequence {
        var at = 0
        fun number(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val next = message[at++].toLong()
                result = result or ((next and 0x7f) shl shift)
                if (next >= 0) return result
                shift += 7
            }
        }
        while (at < message.size) {
            val what = number().toInt()
            when (what and 7) {
                0 -> yield(Field(what ushr 3, number(), NOTHING))
                1 -> at += 8
                2 -> {
                    val end = number().toInt() + at
                    yield(Field(what ushr 3, 0, message.copyOfRange(at, end)))
                    at = end
                }
                5 -> at += 4
                else -> return@sequence
            }
        }
    }

    // Tombstone
    private const val TID = 6
    private const val SIGNAL = 10
    private const val ABORT_MESSAGE = 14
    private const val THREADS = 16

    // Signal
    private const val SIGNAL_NAME = 2

    // An entry of the threads
    private const val KEY = 1
    private const val VALUE = 2

    // Thread
    private const val THREAD_NAME = 2
    private const val PLACE = 4

    // BacktraceFrame
    private const val PLACE_IN_FILE = 1
    private const val FUNCTION_NAME = 4
    private const val FILE_NAME = 6

    private const val PLACES = 12
    private const val MOST_OF_A_MESSAGE = 300
    private const val MOST_OF_A_NAME = 120
}
