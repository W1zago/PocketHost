package com.pockethost.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ServerBackupTest {

    private fun server(): File = Files.createTempDirectory("srv").toFile().apply {
        File(this, "world/region").mkdirs()
        File(this, "world/level.dat").writeText("level-v1")
        File(this, "world/region/r.0.0.mca").writeText("chunks-v1")
        File(this, "server.properties").writeText("server-port=25565")
        File(this, "paper.jar").writeText("jar")
        File(this, "logs").mkdirs()
        File(this, "logs/latest.log").writeText("log")
        File(this, "server.log").writeText("console")
    }

    @Test
    fun backupContainsWorldButNotLogsOrOldBackups() {
        val dir = server()
        try {
            val first = ServerBackup.create(dir, now = Date(1_000))
            val second = ServerBackup.create(dir, now = Date(2_000))
            val names = ZipFile(second).use { z -> z.entries().toList().map { it.name } }
            assertTrue(names.contains("world/level.dat"))
            assertTrue(names.contains("world/region/r.0.0.mca"))
            assertTrue(names.contains("server.properties"))
            assertFalse(names.any { it.startsWith("logs") })
            assertFalse(names.contains("server.log"))
            assertFalse("no backup inside a backup", names.any { it.startsWith("backups") })
            assertEquals(listOf(second, first), ServerBackup.list(dir))
            assertFalse(File(ServerBackup.backupsDir(dir), second.name + ".part").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun launcherDownloadsAndServerJarLeftOut() {
        val dir = server()
        try {
            File(dir, "libraries/org/x").mkdirs()
            File(dir, "libraries/org/x/lib.jar").writeText("lib")
            File(dir, "versions/1.21.4").mkdirs()
            File(dir, "versions/1.21.4/paper.jar").writeText("v")
            File(dir, "plugins/.paper-remapped").mkdirs()
            File(dir, "plugins/.paper-remapped/p.jar").writeText("cache")
            File(dir, "plugins/MyPlugin.jar").writeText("plugin")
            File(dir, "mods").mkdirs()
            File(dir, "mods/mod.jar").writeText("mod")
            val names = ZipFile(ServerBackup.create(dir)).use { z -> z.entries().toList().map { it.name } }
            assertFalse(names.any { it.startsWith("libraries") })
            assertFalse(names.any { it.startsWith("versions") })
            assertFalse(names.any { it.startsWith("plugins/.paper-remapped") })
            assertFalse("server jar is re-downloaded", names.contains("paper.jar"))
            assertTrue("plugins are kept", names.contains("plugins/MyPlugin.jar"))
            assertTrue("mods are kept", names.contains("mods/mod.jar"))
            assertTrue(names.contains("world/level.dat"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pruneKeepsNewest() {
        val dir = server()
        try {
            repeat(4) { ServerBackup.create(dir, keep = 10, now = Date(it * 1_000L)) }
            assertEquals(4, ServerBackup.list(dir).size)
            assertEquals(2, ServerBackup.prune(dir, keep = 2))
            assertEquals(2, ServerBackup.list(dir).size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun restoreReplacesWorldAndKeepsOtherFiles() {
        val dir = server()
        try {
            val backup = ServerBackup.create(dir)
            File(dir, "world/level.dat").writeText("level-v2")
            File(dir, "world/region/r.9.9.mca").writeText("new chunk")

            ServerBackup.restore(dir, backup)

            assertEquals("level-v1", File(dir, "world/level.dat").readText())
            assertFalse("chunks made after the backup are gone", File(dir, "world/region/r.9.9.mca").exists())
            assertTrue("backups survive a restore", backup.isFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun restoreRejectsZipSlip() {
        val dir = server()
        val evil = File.createTempFile("evil", ".zip")
        try {
            ZipOutputStream(evil.outputStream()).use { z ->
                z.putNextEntry(ZipEntry("world/ok.txt")); z.write(1); z.closeEntry()
                z.putNextEntry(ZipEntry("../escape.txt")); z.write(1); z.closeEntry()
            }
            try {
                ServerBackup.restore(dir, evil)
                fail("zip-slip entry must be rejected")
            } catch (_: IOException) {
            }
            assertFalse(File(dir.parentFile, "escape.txt").exists())
            assertEquals("level-v1", File(dir, "world/level.dat").readText())
        } finally {
            evil.delete()
            dir.deleteRecursively()
        }
    }
}
