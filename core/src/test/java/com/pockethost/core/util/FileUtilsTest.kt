package com.pockethost.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FileUtilsTest {

    @Test
    fun deletesNestedTree() {
        val root = Files.createTempDirectory("fu-tree").toFile()
        File(root, "a/b/c").mkdirs()
        File(root, "a/b/c/file.txt").writeText("x")
        File(root, "top.txt").writeText("y")

        assertTrue(FileUtils.deleteRecursivelyNoFollow(root))
        assertFalse(root.exists())
    }

    @Test
    fun missingPathCountsAsDeleted() {
        val gone = File(Files.createTempDirectory("fu-missing").toFile(), "nope")
        assertTrue(FileUtils.deleteRecursivelyNoFollow(gone))
    }

    @Test
    fun doesNotDeleteThroughSymlinkedDirectory() {
        val outside = Files.createTempDirectory("fu-outside").toFile()
        val precious = File(outside, "precious.txt").apply { writeText("keep me") }
        val server = Files.createTempDirectory("fu-server").toFile()
        File(server, "world.dat").writeText("w")
        val link = File(server, "sd")
        val created = try {
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            true
        } catch (_: Exception) {
            false // Windows without Developer Mode cannot create symlinks.
        }
        assumeTrue("symlinks unsupported here", created)
        try {
            assertTrue(FileUtils.deleteRecursivelyNoFollow(server))
            assertFalse(server.exists())
            assertTrue("link target must survive", precious.isFile)
            assertEquals("keep me", precious.readText())
        } finally {
            outside.deleteRecursively()
        }
    }

    @Test
    fun deleteDirectoryUsesSafeDelete() {
        val root = Files.createTempDirectory("fu-dd").toFile()
        File(root, "x/y").mkdirs()
        assertTrue(FileUtils.deleteDirectory(root.absolutePath))
        assertFalse(root.exists())
    }
}
