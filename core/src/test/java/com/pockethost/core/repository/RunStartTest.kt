package com.pockethost.core.repository

import com.pockethost.core.model.ServerStatus.ERROR
import com.pockethost.core.model.ServerStatus.RUNNING
import com.pockethost.core.model.ServerStatus.STARTING
import com.pockethost.core.model.ServerStatus.STOPPED
import com.pockethost.core.model.ServerStatus.STOPPING
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunStartTest {
    @Test
    fun newRunOnlyWhenLeavingStopped() {
        assertTrue(ServerRepository.startsNewRun(STOPPED, STARTING))
        assertTrue(ServerRepository.startsNewRun(ERROR, STARTING))
        assertTrue(ServerRepository.startsNewRun(STOPPED, RUNNING))
        assertFalse(ServerRepository.startsNewRun(STARTING, RUNNING))
        assertFalse(ServerRepository.startsNewRun(RUNNING, RUNNING))
        assertFalse(ServerRepository.startsNewRun(RUNNING, STOPPING))
        assertFalse(ServerRepository.startsNewRun(STOPPING, STOPPED))
    }
}
