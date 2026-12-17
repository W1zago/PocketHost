package com.pockethost.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerManagerTest {

    @Test
    fun paperListLine() {
        val r = PlayerManager.parseList("[12:00:01 INFO]: There are 2 of a max of 20 players online: Steve, Alex_99\n")
        assertEquals(PlayerManager.OnlineList(2, 20, listOf("Steve", "Alex_99")), r)
    }

    @Test
    fun vanillaEmptyList() {
        val r = PlayerManager.parseList("[12:00:01] [Server thread/INFO]: There are 0 of a max of 20 players online: \n")
        assertEquals(PlayerManager.OnlineList(0, 20, emptyList()), r)
    }

    @Test
    fun legacyTwoLineList() {
        val text = "[12:00:01] [Server thread/INFO]: There are 1/20 players online:\n[12:00:01] [Server thread/INFO]: Notch\n"
        assertEquals(PlayerManager.OnlineList(1, 20, listOf("Notch")), PlayerManager.parseList(text))
    }

    @Test
    fun newestAnswerWins() {
        val text = "There are 1 of a max of 20 players online: A\nThere are 2 of a max of 20 players online: A, B\n"
        assertEquals(listOf("A", "B"), PlayerManager.parseList(text)?.names)
    }

    @Test
    fun noAnswer() {
        assertNull(PlayerManager.parseList("[12:00] Done (3.2s)! For help, type \"help\"\n"))
    }

    @Test
    fun namesCannotInjectCommands() {
        assertTrue(PlayerManager.isValidName("Steve"))
        assertTrue(PlayerManager.isValidName(".BedrockGuy"))
        assertFalse(PlayerManager.isValidName("Steve\nstop"))
        assertFalse(PlayerManager.isValidName("a b"))
        assertFalse(PlayerManager.isValidName("this_name_is_way_too_long"))
        assertFalse(PlayerManager.command("x", "op", "Steve; stop"))
        assertFalse(PlayerManager.command("x", "rm -rf", "Steve"))
    }
}
