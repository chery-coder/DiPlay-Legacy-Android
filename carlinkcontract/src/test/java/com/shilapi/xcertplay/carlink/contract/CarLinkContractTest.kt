package com.shilapi.xcertplay.carlink.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLinkContractTest {

    @Test(expected = IllegalArgumentException::class)
    fun configRejectsCarHotspotAdvertisement() {
        CarLinkConfig(advertiseCarHotspot = true)
    }

    @Test
    fun stateClassificationMatchesSessionSemantics() {
        assertFalse(CarLinkState.IDLE.isActiveSession)
        assertFalse(CarLinkState.ADVERTISING.isActiveSession)
        assertFalse(CarLinkState.PAIRING.isActiveSession)
        assertTrue(CarLinkState.CONNECTING.isActiveSession)
        assertTrue(CarLinkState.PROJECTING.isActiveSession)
        assertFalse(CarLinkState.ERROR.isActiveSession)

        assertTrue(CarLinkState.ADVERTISING.isAwaitingConnection)
        assertTrue(CarLinkState.PAIRING.isAwaitingConnection)
        assertFalse(CarLinkState.CONNECTING.isAwaitingConnection)
        assertFalse(CarLinkState.PROJECTING.isAwaitingConnection)
    }

    @Test
    fun availabilityRequiresArm64AndSdk() {
        val ok = CarLinkAvailability(
            supported64BitAbis = listOf("arm64-v8a"),
            sdkPresent = true,
            sdkEntryClass = "com.iccoa.carlink.CarLinkManager",
        )
        assertTrue(ok.hasArm64Abi)
        assertTrue(ok.isAvailable)

        val noArm64 = CarLinkAvailability(
            supported64BitAbis = listOf("x86_64"),
            sdkPresent = true,
            unavailableReason = CarLinkUnavailableReason.UNSUPPORTED_ABI_32BIT,
        )
        assertFalse(noArm64.hasArm64Abi)
        assertFalse(noArm64.isAvailable)
    }

    @Test
    fun touchEventValidatesPointersAndActionIndex() {
        val event = CarLinkTouchEvent(
            action = CarLinkTouchAction.POINTER_DOWN,
            actionIndex = 1,
            pointers = listOf(
                CarLinkTouchPointer(id = 0, x = 100, y = 200),
                CarLinkTouchPointer(id = 1, x = 300, y = 400),
            ),
            eventTimeMs = 12345L,
        )
        assertEquals(2, event.pointers.size)
        assertEquals(CarLinkTouchAction.POINTER_DOWN, CarLinkTouchAction.fromWireCode(5))
    }
}
