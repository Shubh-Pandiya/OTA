package com.example.otaapplication.cloud

import com.example.otaapplication.data.SyncTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PullWatermarkTest {
    @Test
    fun theOldestCursorLessTheOverlapIsWhatThisDeviceHasRead() {
        val old = "2026-11-10T10:00:00+00:00"
        val new = "2026-11-12T10:00:00+00:00"
        assertEquals(SyncTime.minusSeconds(old, DeltaPull.OVERLAP_SECONDS), PullWatermark.through(listOf(new, old, new)))
    }

    @Test
    fun aTableNeverReadReportsNothing() {
        assertNull(PullWatermark.through(listOf("2026-11-10T10:00:00+00:00", null)))
        assertNull(PullWatermark.through(emptyList()))
    }

    @Test
    fun reportsAreSpacedOutButAClockSetBackStillReports() {
        val now = 1_000_000_000_000L
        assertTrue(PullWatermark.due(null, now))
        assertFalse(PullWatermark.due(now - 60_000, now))
        assertTrue(PullWatermark.due(now - PullWatermark.EVERY_MS, now))
        assertTrue(PullWatermark.due(now + 60_000, now))
    }
}
