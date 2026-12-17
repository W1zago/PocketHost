package com.pockethost.core.backup

import com.pockethost.core.util.FileUtils
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Zip backups of a server folder, kept in `<server>/backups/`.
 *
 * Pure JVM (no Android APIs) so it is unit-tested on the desktop.
 * - Symlinks are skipped, never followed (a link to shared storage must not
 *   pull the user's whole SD card into the zip).
 * - Logs, caches, older backups, launcher-downloaded libraries/versions and
 *   top-level server jars are left out (re-downloaded on start).
 * - Restore rejects entries escaping the server folder (zip-slip) and swaps
 *   whole top-level items (world/, plugins/, ...) so deleted chunks do not
 *   survive as a mix of old and new files.
 */
object ServerBackup {

    const val DIR_NAME = "backups"
    const val DEFAULT_KEEP = 5
    private const val PREFIX = "backup-"

    /**
     * Top-level names never put into a backup: logs, caches and what the
     * server launcher rebuilds or downloads on start (Paperclip/Fabric put
     * ~100 MB into libraries/ and versions/). A backup is the world and the
     * settings; restore leaves anything not in the zip untouched.
     */
    private val EXCLUDED_TOP = setOf(
        DIR_NAME, "logs", "cache", "crash-reports", "server.log", "serve.pid",
        "libraries", "versions", ".fabric", "tmp"
    )

    /** Deeper paths that are caches too (Paper's remapped plugin jars, ~30 MB). */
    private val EXCLUDED_PATHS = setOf("plugins/.paper-remapped")

    /**
     * Server jars in the top folder (paper.jar, server.jar, ...) are left out:
     * they are re-downloaded for the saved version and restore keeps the
     * current one.
     */
    private fun isExcluded(rel: Path, isDir: Boolean): Boolean {
        val name = entryName(rel)
        if (rel.nameCount == 1) {
            if (name in EXCLUDED_TOP) return true
            if (!isDir && name.endsWith(".jar", ignoreCase = true)) return true
        }
        return name in EXCLUDED_PATHS
    }

    fun backupsDir(serverDir: File): File = File(serverDir, DIR_NAME)

    /** Backups of [serverDir], newest first. */
    fun list(serverDir: File): List<File> =
        backupsDir(serverDir).listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(".zip") }
            ?.sortedByDescending { it.name }
            ?: emptyList()

    /**
     * Zips [serverDir] into `backups/backup-<time>.zip`, then keeps only the
     * newest [keep] backups. Written to a `.part` file first, so a crash never
     * leaves a half zip that looks valid.
     */
    @Throws(IOException::class)
    fun create(serverDir: File, keep: Int = DEFAULT_KEEP, now: Date = Date()): File {
        require(serverDir.isDirectory) { "not a directory: $serverDir" }
        val dir = backupsDir(serverDir).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now)
        var target = File(dir, "$PREFIX$stamp.zip")
        var n = 1
        while (target.exists()) target = File(dir, "$PREFIX$stamp-${n++}.zip")
        val part = File(dir, target.name + ".part")
        val root = serverDir.toPath()
        try {
            ZipOutputStream(FileOutputStream(part).buffered()).use { zos ->
                Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(d: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (d == root) return FileVisitResult.CONTINUE
                        val rel = root.relativize(d)
                        if (isExcluded(rel, isDir = true)) return FileVisitResult.SKIP_SUBTREE
                        zos.putNextEntry(ZipEntry(entryName(rel) + "/"))
                        zos.closeEntry()
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(f: Path, attrs: BasicFileAttributes): FileVisitResult {
                        // Symlinks and special files arrive here (links are not followed).
                        if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                        val rel = root.relativize(f)
                        if (isExcluded(rel, isDir = false)) return FileVisitResult.CONTINUE
                        try {
                            Files.newInputStream(f).use { input ->
                                zos.putNextEntry(ZipEntry(entryName(rel)).apply { time = attrs.lastModifiedTime().toMillis() })
                                input.copyTo(zos)
                                zos.closeEntry()
                            }
                        } catch (_: IOException) {
                            // A file locked or vanished mid-walk (session.lock): skip it.
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(f: Path, exc: IOException): FileVisitResult =
                        FileVisitResult.CONTINUE
                })
            }
            if (!part.renameTo(target)) throw IOException("cannot finalize ${target.name}")
        } finally {
            if (part.exists()) part.delete()
        }
        prune(serverDir, keep)
        return target
    }

    /** Deletes all but the newest [keep] backups. Returns how many were removed. */
    fun prune(serverDir: File, keep: Int = DEFAULT_KEEP): Int {
        val old = list(serverDir).drop(keep.coerceAtLeast(1))
        return old.count { it.delete() }
    }

    /**
     * Restores [backup] into [serverDir]. The server must be stopped.
     * Every top-level item present in the backup replaces the current one;
     * items absent from the backup (jars, backups/) stay untouched.
     */
    @Throws(IOException::class)
    fun restore(serverDir: File, backup: File) {
        val destCanon = serverDir.canonicalPath
        ZipFile(backup).use { zip ->
            val entries = zip.entries().toList()
            // Validate everything before touching the server folder.
            val targets = entries.map { e ->
                val name = e.name.replace('\\', '/').trimStart('/')
                if (name.isEmpty() || name.split('/').any { it == ".." }) throw IOException("unsafe entry: ${e.name}")
                val out = File(serverDir, name)
                val canon = out.canonicalPath
                if (canon != destCanon && !canon.startsWith(destCanon + File.separator)) {
                    throw IOException("entry escapes the server folder: ${e.name}")
                }
                e to out
            }
            val tops = entries.map { it.name.replace('\\', '/').trimStart('/').substringBefore('/') }
                .filter { it.isNotEmpty() && it !in EXCLUDED_TOP }
                .toSet()
            for (top in tops) FileUtils.deleteRecursivelyNoFollow(File(serverDir, top))
            for ((entry, out) in targets) {
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input -> out.outputStream().use { input.copyTo(it) } }
                    if (entry.time > 0) out.setLastModified(entry.time)
                }
            }
        }
    }

    private fun entryName(rel: Path): String = rel.joinToString("/") { it.toString() }
}
