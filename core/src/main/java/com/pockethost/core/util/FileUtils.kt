package com.pockethost.core.util

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object FileUtils {

    fun createDirectory(path: String): Boolean {
        return try {
            File(path).mkdirs()
        } catch (e: Exception) {
            false
        }
    }

    fun deleteDirectory(path: String): Boolean {
        return try {
            deleteRecursivelyNoFollow(File(path))
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Recursive delete that never descends into symbolic links.
     *
     * Kotlin's [File.deleteRecursively] walks with `isDirectory`, which follows
     * symlinks: deleting a folder that holds `sd -> /storage/emulated/0` (easy
     * to make from the built-in shell) would wipe the link TARGET's contents,
     * e.g. the user's shared storage or another server. Here a link is removed
     * as a link and its target is left alone.
     *
     * @return true when [root] no longer exists afterwards.
     */
    fun deleteRecursivelyNoFollow(root: File): Boolean {
        val path = root.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return true
        var ok = true
        try {
            Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    // Symlinks (to files or dirs) arrive here: walkFileTree does
                    // not follow links unless FOLLOW_LINKS is passed.
                    try { Files.delete(file) } catch (_: Exception) { ok = false }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult {
                    try { Files.deleteIfExists(file) } catch (_: Exception) { ok = false }
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
                    try { Files.delete(dir) } catch (_: Exception) { ok = false }
                    return FileVisitResult.CONTINUE
                }
            })
        } catch (_: Exception) {
            ok = false
        }
        return ok && !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
    }

    fun copyFile(source: String, destination: String): Boolean {
        return try {
            File(source).copyTo(File(destination), overwrite = true)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun readFile(path: String): String? {
        return try {
            File(path).readText()
        } catch (e: Exception) {
            null
        }
    }

    fun writeFile(path: String, content: String): Boolean {
        return try {
            val file = File(path)
            file.parentFile?.mkdirs()
            file.writeText(content)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun zipDirectory(sourceDir: String, outputZip: String): Boolean {
        return try {
            ZipOutputStream(FileOutputStream(outputZip)).use { zos ->
                File(sourceDir).walkTopDown().forEach { file ->
                    if (file.isFile) {
                        val zipEntry = ZipEntry(file.relativeTo(File(sourceDir)).path)
                        zos.putNextEntry(zipEntry)
                        FileInputStream(file).use { fis ->
                            fis.copyTo(zos)
                        }
                        zos.closeEntry()
                    }
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun getFileSize(path: String): Long {
        return try {
            File(path).length()
        } catch (e: Exception) {
            0L
        }
    }

    fun listFiles(path: String): List<File> {
        return try {
            File(path).listFiles()?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun formatFileSize(bytes: Long): String {
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0

        return when {
            gb >= 1 -> String.format("%.2f GB", gb)
            mb >= 1 -> String.format("%.2f MB", mb)
            kb >= 1 -> String.format("%.2f KB", kb)
            else -> "$bytes B"
        }
    }
}
