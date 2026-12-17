package com.pockethost.app.util

import android.content.Context
import com.pockethost.app.embedded.EmbeddedPaths
import com.pockethost.app.embedded.EmbeddedProcessManager
import com.pockethost.core.backup.ServerBackup
import com.pockethost.core.model.Server
import com.pockethost.core.model.ServerType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * World backups for the UI and the scheduler.
 *
 * A running Minecraft server keeps writing region files; zipping them
 * mid-write gives a corrupt world. So, while it runs: `save-off` (stop
 * autosave) + `save-all flush` (write everything now), zip, `save-on`.
 */
object BackupRunner {

    private val lock = Mutex()

    fun workDir(context: Context, server: Server): File =
        EmbeddedPaths.resolveWorkDir(
            context, server.id,
            server.effectiveWorkDirUri.ifEmpty { server.workingDirectory }
        )

    /** Creates a backup; returns the zip. Throws on failure. One at a time. */
    suspend fun backupNow(
        context: Context,
        server: Server,
        keep: Int = ServerBackup.DEFAULT_KEEP
    ): File = lock.withLock {
        withContext(Dispatchers.IO) {
            val dir = workDir(context, server)
            val running = try { EmbeddedProcessManager.isRunning(server.id) } catch (_: Exception) { false }
            val pauseSaves = running && server.type == ServerType.MINECRAFT
            fun note(msg: String) {
                try { EmbeddedProcessManager.appendLogToDir(dir, "[PocketHost] $msg\n") } catch (_: Exception) {}
            }
            if (pauseSaves) {
                EmbeddedProcessManager.sendInput(server.id, "save-off")
                EmbeddedProcessManager.sendInput(server.id, "save-all flush")
                // No reliable "saved" signal through stdin: give the flush time.
                delay(5_000)
            }
            try {
                note("Backup started...")
                val zip = ServerBackup.create(dir, keep)
                note("Backup saved: ${ServerBackup.DIR_NAME}/${zip.name} (${zip.length() / 1024 / 1024} MB)")
                zip
            } catch (e: Exception) {
                note("Backup FAILED: ${e.message}")
                throw e
            } finally {
                if (pauseSaves) EmbeddedProcessManager.sendInput(server.id, "save-on")
            }
        }
    }

    fun list(context: Context, server: Server): List<File> =
        try { ServerBackup.list(workDir(context, server)) } catch (_: Exception) { emptyList() }

    /** Restores [zip]; the caller makes sure the server is stopped. */
    suspend fun restore(context: Context, server: Server, zip: File) = lock.withLock {
        withContext(Dispatchers.IO) {
            ServerBackup.restore(workDir(context, server), zip)
        }
    }
}
