package com.pockethost.app.util

import com.pockethost.app.embedded.EmbeddedProcessManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

/**
 * Player list and moderation for a running Minecraft server, through its
 * console: sends `list` / `op` / `kick` ... to stdin and reads the answer
 * from server.log. Works the same for in-process and exec servers.
 */
object PlayerManager {

    /** Java edition names are 3-16 of [A-Za-z0-9_]; Bedrock (Geyser) adds a prefix like '.'. */
    private val NAME = Regex("^[.*]?[A-Za-z0-9_]{1,16}$")

    fun isValidName(name: String): Boolean = NAME.matches(name)

    data class OnlineList(val online: Int, val max: Int, val names: List<String>)

    /**
     * Parses the `list` answer from console text, newest answer wins.
     * Modern: "There are 2 of a max of 20 players online: Steve, Alex"
     * 1.12 and older: "There are 2/20 players online:" + names on the next line.
     */
    fun parseList(text: String): OnlineList? {
        val modern = Regex("There are (\\d+) of a max(?: of)? (\\d+) players online:([^\\r\\n]*)")
        val legacy = Regex("There are (\\d+)/(\\d+) players online:[^\\r\\n]*\\r?\\n([^\\r\\n]*)")
        val m = modern.findAll(text).lastOrNull()
        if (m != null) {
            return OnlineList(m.groupValues[1].toInt(), m.groupValues[2].toInt(), splitNames(m.groupValues[3]))
        }
        val l = legacy.findAll(text).lastOrNull() ?: return null
        val count = l.groupValues[1].toInt()
        // The names line is itself a log line: drop its "[time INFO]: " prefix.
        val namesLine = if (count == 0) "" else l.groupValues[3].substringAfterLast("]: ")
        return OnlineList(count, l.groupValues[2].toInt(), splitNames(namesLine))
    }

    private fun splitNames(raw: String): List<String> =
        raw.split(',').map { it.trim() }.filter { it.isNotEmpty() && isValidName(it) }

    /** Sends `list` and waits up to [timeoutMs] for the answer. Null = no answer. */
    suspend fun queryOnline(serverId: String, workDir: File, timeoutMs: Long = 4000): OnlineList? =
        withContext(Dispatchers.IO) {
            val log = File(workDir, "server.log")
            val start = if (log.isFile) log.length() else 0L
            if (!EmbeddedProcessManager.sendInput(serverId, "list")) return@withContext null
            var waited = 0L
            while (waited < timeoutMs) {
                delay(250)
                waited += 250
                parseList(readFrom(log, start))?.let { return@withContext it }
            }
            null
        }

    /** Runs one moderation command for [name]. False when the name is unsafe or the server is down. */
    fun command(serverId: String, action: String, name: String): Boolean {
        if (!isValidName(name)) return false
        val cmd = when (action) {
            "op", "deop", "kick", "ban", "pardon" -> "$action $name"
            "whitelist add", "whitelist remove" -> "$action $name"
            else -> return false
        }
        return EmbeddedProcessManager.sendInput(serverId, cmd)
    }

    private fun readFrom(file: File, offset: Long, max: Int = 64 * 1024): String = try {
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            if (len <= offset) return ""
            val from = maxOf(offset, len - max)
            raf.seek(from)
            val buf = ByteArray((len - from).toInt())
            raf.readFully(buf)
            String(buf, Charsets.UTF_8)
        }
    } catch (_: Exception) {
        ""
    }
}
