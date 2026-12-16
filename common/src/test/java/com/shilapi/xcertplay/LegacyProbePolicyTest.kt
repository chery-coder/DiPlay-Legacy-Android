package com.shilapi.xcertplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyProbePolicyTest {
    @Test fun skipParallelClassResolutionOnDalvikAndRetainAutomaticChecksOnArt() {
        for (api in 17..20) assertFalse("API $api", LegacyProbePolicy.runAtStartup(api))
        for (api in listOf(21, 24, 34, 37)) assertTrue("API $api", LegacyProbePolicy.runAtStartup(api))
    }
}
