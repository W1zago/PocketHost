package com.pockethost.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ConsoleLogFormatTest {

    @Test
    fun paperLevelHasNoDanglingBracket() {
        assertEquals(
            "15:31" to "INFO: Done (26.120s)!",
            ConsoleLogFormat.splitTime("[15:31:49 INFO]: Done (26.120s)!")
        )
        assertEquals(
            "15:31" to "WARN: [spark] Unable",
            ConsoleLogFormat.splitTime("[15:31:49 WARN]: [spark] Unable")
        )
    }

    @Test
    fun appLineUnchanged() {
        assertEquals(
            "19:04" to "ERROR: port 25565 is busy",
            ConsoleLogFormat.splitTime("[19:04:00] ERROR: port 25565 is busy")
        )
    }

    @Test
    fun vanillaThreadTagUnchanged() {
        assertEquals(
            "12:00" to "[Server thread/INFO]: Done",
            ConsoleLogFormat.splitTime("[12:00:00] [Server thread/INFO]: Done")
        )
    }

    @Test
    fun noTimeKeepsLine() {
        assertEquals("" to "at net.minecraft.Foo", ConsoleLogFormat.splitTime("at net.minecraft.Foo"))
    }

    @Test
    fun writtenLevelWinsOverWords() {
        assertEquals("WARN", ConsoleLogFormat.levelOf("[20:32:59 WARN]: [spark] A runtime error occurred whilst loading"))
        assertEquals("WARN", ConsoleLogFormat.levelOf("[20:37:08 WARN]: Failed retrieving info for group memory"))
        assertEquals("INFO", ConsoleLogFormat.levelOf("[20:37:08 INFO]: Loaded 0 errors"))
        assertEquals("ERROR", ConsoleLogFormat.levelOf("[20:37:08 ERROR]: [oshi.software.os.linux.LinuxOperatingSystem] Did not JNA classes"))
        assertEquals("WARN", ConsoleLogFormat.levelOf("[12:00:00] [Server thread/WARN]: Can't keep up!"))
        assertEquals("ERROR", ConsoleLogFormat.levelOf("[19:04:00] ERROR: port 25565 is busy"))
    }

    @Test
    fun linesWithoutLevelAreGuessed() {
        assertEquals("ERROR", ConsoleLogFormat.levelOf("Caused by: java.io.IOException: broken"))
        assertEquals("INFO", ConsoleLogFormat.levelOf("\tat oshi.util.Memoizer.get(Memoizer.java:61)"))
    }

    @Test
    fun oshiErrorIsNoise() {
        assertEquals(true, ConsoleLogFormat.isKnownNoise("[oshi.software.os.linux.LinuxOperatingSystem] Did not JNA classes."))
        assertEquals(false, ConsoleLogFormat.isKnownNoise("Failed to bind to port"))
    }
}
