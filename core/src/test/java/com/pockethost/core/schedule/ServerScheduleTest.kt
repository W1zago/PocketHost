package com.pockethost.core.schedule

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerScheduleTest {

    private val h = ServerSchedule.HOUR_MS

    @Test
    fun offNeverDue() {
        assertFalse(ServerSchedule.isDue(0, null, 100 * h))
        assertFalse(ServerSchedule.isDue(0, 0, 100 * h))
    }

    @Test
    fun dueAfterInterval() {
        assertFalse(ServerSchedule.isDue(0, 3, 3 * h - 1))
        assertTrue(ServerSchedule.isDue(0, 3, 3 * h))
    }

    @Test
    fun limiterAllowsThreeThenBlocksUntilWindowPasses() {
        val l = ServerSchedule.CrashRestartLimiter(max = 3, windowMs = 600_000)
        assertTrue(l.tryAcquire(0))
        assertTrue(l.tryAcquire(1_000))
        assertTrue(l.tryAcquire(2_000))
        assertFalse(l.tryAcquire(3_000))
        assertTrue("window slid past the first crash", l.tryAcquire(601_000))
    }
}
