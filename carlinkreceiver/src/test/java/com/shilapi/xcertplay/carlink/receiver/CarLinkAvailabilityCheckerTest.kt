package com.shilapi.xcertplay.carlink.receiver

import com.shilapi.xcertplay.carlink.contract.CarLinkUnavailableReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLinkAvailabilityCheckerTest {

    @Test
    fun returns32BitUnavailableWhenNoArm64Abi() {
        val checker = CarLinkAvailabilityChecker(
            abiProvider = { emptyArray() },
            sdkClassProbe = { true },
        )
        val result = checker.check()
        assertFalse(result.isAvailable)
        assertFalse(result.hasArm64Abi)
        assertEquals(CarLinkUnavailableReason.UNSUPPORTED_ABI_32BIT, result.unavailableReason)
        assertTrue(result.detail.contains("arm64-v8a"))
    }

    @Test
    fun returns32BitUnavailableWhenOnlyX86_64Present() {
        val checker = CarLinkAvailabilityChecker(
            abiProvider = { arrayOf("x86_64") },
            sdkClassProbe = { true },
        )
        val result = checker.check()
        assertFalse(result.isAvailable)
        assertEquals(CarLinkUnavailableReason.UNSUPPORTED_ABI_32BIT, result.unavailableReason)
    }

    @Test
    fun returnsSdkNotInjectedOnArm64WithoutSdkClasses() {
        val checker = CarLinkAvailabilityChecker(
            abiProvider = { arrayOf("arm64-v8a") },
            sdkClassProbe = { false },
        )
        val result = checker.check()
        assertFalse(result.isAvailable)
        assertTrue(result.hasArm64Abi)
        assertFalse(result.sdkPresent)
        assertNull(result.sdkEntryClass)
        assertEquals(CarLinkUnavailableReason.SDK_NOT_INJECTED, result.unavailableReason)
        assertTrue(result.detail.contains("iccoa.sdk.dir"))
    }

    @Test
    fun returnsAvailableWhenArm64AndSdkClassPresent() {
        val checker = CarLinkAvailabilityChecker(
            abiProvider = { arrayOf("arm64-v8a", "x86_64") },
            sdkClassProbe = { it == "com.iccoa.icar.ICarManager" },
        )
        val result = checker.check()
        assertTrue(result.isAvailable)
        assertTrue(result.hasArm64Abi)
        assertTrue(result.sdkPresent)
        assertEquals("com.iccoa.icar.ICarManager", result.sdkEntryClass)
        assertEquals(CarLinkUnavailableReason.NONE, result.unavailableReason)
    }

    @Test
    fun returnsAvailableWhenArm64AndUCarAdapterPresent() {
        val checker = CarLinkAvailabilityChecker(
            abiProvider = { arrayOf("arm64-v8a") },
            sdkClassProbe = { it == "com.ucar.vehiclesdk.UCarAdapter" },
        )
        val result = checker.check()
        assertTrue(result.isAvailable)
        assertTrue(result.hasArm64Abi)
        assertTrue(result.sdkPresent)
        assertEquals("com.ucar.vehiclesdk.UCarAdapter", result.sdkEntryClass)
        assertEquals(CarLinkUnavailableReason.NONE, result.unavailableReason)
    }
}
