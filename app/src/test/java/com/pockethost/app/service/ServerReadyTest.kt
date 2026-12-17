package com.pockethost.app.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerReadyTest {
    @Test
    fun doneLineMeansReady() {
        assertTrue(ServerReady.isDone("[20:32:59 INFO]: Done (27.588s)! For help, type \"help\"\n"))
        assertTrue(ServerReady.isDone("[12:00:00] [Server thread/INFO]: Done (3.2s)! For help, type \"help\""))
    }

    @Test
    fun stillLoadingIsNotReady() {
        assertFalse(ServerReady.isDone("[20:32:50 INFO]: Starting minecraft server version 1.21.4\n"))
        assertFalse(ServerReady.isDone("[20:32:55 INFO]: Done preparing level \"world\" (6.025s)\n"))
        assertFalse(ServerReady.isDone(""))
    }
}
