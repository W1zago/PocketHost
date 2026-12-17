package com.pockethost.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChecksumsTest {

    @Test
    fun knownDigests() {
        val f = File.createTempFile("sum", ".txt").apply { writeText("abc") }
        try {
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Checksums.hex(f, "SHA-256"))
            assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Checksums.hex(f, "SHA-1"))
            assertTrue(Checksums.matches(f, "MD5", "900150983CD24FB0D6963F7D28E17F72"))
            assertFalse(Checksums.matches(f, "MD5", "00000000000000000000000000000000"))
        } finally {
            f.delete()
        }
    }

    @Test
    fun parsesSumsFile() {
        val sums = """
            1111111111111111111111111111111111111111111111111111111111111111 *ubuntu-base-22.04.5-base-amd64.tar.gz
            2222222222222222222222222222222222222222222222222222222222222222 *ubuntu-base-22.04.5-base-arm64.tar.gz
            3333  plain-name.tar.gz
        """.trimIndent()
        assertEquals(
            "2222222222222222222222222222222222222222222222222222222222222222",
            Checksums.findInSumsFile(sums, "ubuntu-base-22.04.5-base-arm64.tar.gz")
        )
        assertEquals("3333", Checksums.findInSumsFile(sums, "plain-name.tar.gz"))
        assertNull(Checksums.findInSumsFile(sums, "missing.tar.gz"))
    }
}
