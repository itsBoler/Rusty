package org.rusty.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

class ResourceStatsTest {

    @Test
    fun cpuPercentIsCpuTimeOverWallTime() {
        // 500 ms of CPU over 1000 ms of wall = 50%.
        assertEquals(50.0, ResourceStats.cpuPercent(1000, 1000, 1500, 2000), 0.001)
        // Multithreaded: 2000 ms of CPU over 1000 ms of wall = 200% (two cores).
        assertEquals(200.0, ResourceStats.cpuPercent(0, 0, 2000, 1000), 0.001)
        // Zero wall is guarded.
        assertEquals(0.0, ResourceStats.cpuPercent(100, 100, 100, 100), 0.001)
        // A counter going backwards is clamped to 0.
        assertEquals(0.0, ResourceStats.cpuPercent(100, 100, 50, 200), 0.001)
    }
}