package com.pockethost.app.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterVersionTest {

    @Test
    fun newerPatchMinorMajor() {
        assertTrue(AppUpdater.isNewer("1.0.2", "1.0.1"))
        assertTrue(AppUpdater.isNewer("1.1.0", "1.0.9"))
        assertTrue(AppUpdater.isNewer("2.0.0", "1.9.9"))
        assertTrue(AppUpdater.isNewer("1.0.10", "1.0.9"))
    }

    @Test
    fun sameOrOlderIsNotNewer() {
        assertFalse(AppUpdater.isNewer("1.0.1", "1.0.1"))
        assertFalse(AppUpdater.isNewer("1.0.0", "1.0.1"))
        assertFalse(AppUpdater.isNewer("1.0", "1.0.0"))
    }

    @Test
    fun missingPartsCountAsZero() {
        assertTrue(AppUpdater.isNewer("1.0.1", "1.0"))
        assertFalse(AppUpdater.isNewer("1", "1.0.0"))
    }
}
