package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Test

class HardwareInfoReportTest {
    @Test fun lowTierOnSmallMemoryOrFewCores() {
        assertEquals("low", HardwareInfoReport.tierFor(ramTotalMb = 512, cpuCores = 8, cpuMaxMhz = 2000))
        assertEquals("low", HardwareInfoReport.tierFor(ramTotalMb = 1024, cpuCores = 2, cpuMaxMhz = 2000))
        assertEquals("low", HardwareInfoReport.tierFor(ramTotalMb = 256, cpuCores = 1, cpuMaxMhz = null))
    }

    @Test fun ntda3ReferenceUnitIsMedium() {
        // The IKT54J reporter's own worked example: NTDA3, 1 GB RAM,
        // quad-core i.MX6 at 996 MHz -> medium / balanced.
        assertEquals("medium", HardwareInfoReport.tierFor(ramTotalMb = 1024, cpuCores = 4, cpuMaxMhz = 996))
        assertEquals("balanced", HardwareInfoReport.recommendFor("medium"))
    }

    @Test fun highTierNeedsMemoryCoresAndClock() {
        assertEquals("high", HardwareInfoReport.tierFor(ramTotalMb = 2048, cpuCores = 4, cpuMaxMhz = 1500))
        assertEquals("high", HardwareInfoReport.tierFor(ramTotalMb = 4096, cpuCores = 8, cpuMaxMhz = null))
        assertEquals("medium", HardwareInfoReport.tierFor(ramTotalMb = 2048, cpuCores = 4, cpuMaxMhz = 1200))
        assertEquals("medium", HardwareInfoReport.tierFor(ramTotalMb = 1024, cpuCores = 4, cpuMaxMhz = null))
    }

    @Test fun recommendationsFollowTheTier() {
        assertEquals("legacy-rescue", HardwareInfoReport.recommendFor("low"))
        assertEquals("quality", HardwareInfoReport.recommendFor("high"))
        assertEquals("balanced", HardwareInfoReport.recommendFor("anything-else"))
    }
}
