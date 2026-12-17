package com.pockethost.app.util

import com.pockethost.plugins.minecraft.MinecraftServerManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class EulaFileTest {

    private fun dirWith(eula: String?): File {
        val dir = Files.createTempDirectory("eula").toFile()
        if (eula != null) File(dir, "eula.txt").writeText(eula)
        return dir
    }

    @Test
    fun defaultTextIsNotAccepted() {
        val dir = dirWith(MinecraftServerManager.eulaText(accepted = false))
        try {
            assertFalse(MinecraftServerManager.isEulaAcceptedOnDisk(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun acceptedTextIsAccepted() {
        val dir = dirWith(MinecraftServerManager.eulaText(accepted = true))
        try {
            assertTrue(MinecraftServerManager.isEulaAcceptedOnDisk(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun missingFileIsNotAccepted() {
        val dir = dirWith(null)
        try {
            assertFalse(MinecraftServerManager.isEulaAcceptedOnDisk(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun handEditedVariants() {
        for ((text, expected) in listOf(
            "eula=TRUE" to true,
            "  eula = true  \r\n" to true,
            "#eula=true\neula=false" to false,
            "# comment eula=true" to false,
            "noteula=true" to false
        )) {
            val dir = dirWith(text)
            try {
                assertTrue("'$text'", MinecraftServerManager.isEulaAcceptedOnDisk(dir) == expected)
            } finally {
                dir.deleteRecursively()
            }
        }
    }
}
