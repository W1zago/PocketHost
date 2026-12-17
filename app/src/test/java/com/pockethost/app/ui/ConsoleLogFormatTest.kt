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
}
