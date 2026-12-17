package com.pockethost.core.schedule

/** Pure timing rules for scheduled backups/restarts and crash restarts. */
object ServerSchedule {

    const val HOUR_MS = 60L * 60 * 1000

    /** Choices offered in the UI (hours; 0 = off). */
    val BACKUP_CHOICES = listOf(0, 1, 3, 6, 12, 24)
    val RESTART_CHOICES = listOf(0, 6, 12, 24)

    /** True when [hours] > 0 and at least that long passed since [sinceMs]. */
    fun isDue(sinceMs: Long, hours: Int?, nowMs: Long): Boolean {
        val h = hours ?: 0
        if (h <= 0) return false
        return nowMs - sinceMs >= h * HOUR_MS
    }

    /**
     * Allows at most [max] crash restarts per [windowMs] so a server that
     * dies on boot (broken world, bad plugin) does not loop forever.
     */
    class CrashRestartLimiter(
        private val max: Int = 3,
        private val windowMs: Long = 10 * 60 * 1000L
    ) {
        private val times = ArrayDeque<Long>()

        @Synchronized
        fun tryAcquire(nowMs: Long): Boolean {
            while (times.isNotEmpty() && nowMs - times.first() > windowMs) times.removeFirst()
            if (times.size >= max) return false
            times.addLast(nowMs)
            return true
        }
    }
}
