package com.pockethost.app.ui

import java.io.ByteArrayOutputStream

/**
 * Turns raw server.log chunks into whole lines for the console.
 *
 * Polling a growing file splits data at arbitrary byte positions: in the
 * middle of a UTF-8 character (shows as "�") or in the middle of a line
 * (shows as two lines). This keeps the unfinished tail until the rest
 * arrives. A line without a newline (a shell prompt like "$ ") is let
 * out by [flushPartial] once the file has stayed quiet for a poll.
 */
class LogTailDecoder {

    private val pending = ByteArrayOutputStream()

    /** Adds bytes; returns the lines completed by them (without '\n'). */
    fun feed(bytes: ByteArray, len: Int = bytes.size): List<String> {
        pending.write(bytes, 0, len)
        val buf = pending.toByteArray()
        val lastNl = buf.lastIndexOf('\n'.code.toByte())
        if (lastNl < 0) return emptyList()
        val text = String(buf, 0, lastNl, Charsets.UTF_8)
        pending.reset()
        pending.write(buf, lastNl + 1, buf.size - lastNl - 1)
        return text.split('\n').map { it.removeSuffix("\r") }
    }

    /** True when bytes of an unfinished line are waiting. */
    val hasPartial: Boolean get() = pending.size() > 0

    /**
     * Releases the unfinished line. Bytes of a UTF-8 character cut at the
     * end stay back for the next chunk.
     */
    fun flushPartial(): String? {
        if (pending.size() == 0) return null
        val buf = pending.toByteArray()
        val cut = completeUtf8Length(buf)
        if (cut == 0) return null
        pending.reset()
        pending.write(buf, cut, buf.size - cut)
        return String(buf, 0, cut, Charsets.UTF_8).removeSuffix("\r")
    }

    fun reset() = pending.reset()

    companion object {
        /** Length of [buf] without a trailing, incomplete UTF-8 sequence. */
        internal fun completeUtf8Length(buf: ByteArray): Int {
            var i = buf.size - 1
            var back = 0
            // Up to 3 continuation bytes (10xxxxxx) can precede the lead byte.
            while (i >= 0 && back < 3 && (buf[i].toInt() and 0xC0) == 0x80) { i--; back++ }
            if (i < 0) return buf.size
            val lead = buf[i].toInt() and 0xFF
            val need = when {
                lead and 0x80 == 0 -> 1
                lead and 0xE0 == 0xC0 -> 2
                lead and 0xF0 == 0xE0 -> 3
                lead and 0xF8 == 0xF0 -> 4
                else -> 1 // invalid byte: let the decoder replace it
            }
            return if (back + 1 >= need) buf.size else i
        }

        /** Byte index just after the first '\n' at or after [from], or -1. */
        fun firstLineStart(buf: ByteArray, len: Int): Int {
            for (k in 0 until len) if (buf[k] == '\n'.code.toByte()) return k + 1
            return -1
        }
    }
}
