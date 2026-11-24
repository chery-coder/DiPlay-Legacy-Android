/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.shilapi.xcertplay.carlink

import com.shilapi.xcertplay.DiPlaySessionService
import com.shilapi.xcertplay.MirroringSessionCoordinator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class CarLinkSessionBridgeTest {

    @After
    fun tearDown() {
        CarLinkSessionBridge.releaseRadio()
    }

    @Test
    fun modeConstantMatchesDiPlaySessionService() {
        assertEquals(DiPlaySessionService.MODE_CARLINK, CarLinkSessionBridge.MODE_CARLINK)
    }

    @Test
    fun acquireRadioPreemptsOtherProtocolsAndRegistersCarLink() {
        val carlinkStopped = AtomicBoolean(false)
        CarLinkSessionBridge.acquireRadio {
            carlinkStopped.set(true)
        }

        assertEquals(
            MirroringSessionCoordinator.Protocol.CARLINK,
            MirroringSessionCoordinator.activeProtocol,
        )

        // Acquiring another protocol (e.g. HICAR) should invoke CarLink's stopHandler
        MirroringSessionCoordinator.acquire(MirroringSessionCoordinator.Protocol.HICAR) {}
        assertTrue("Acquiring another protocol must trigger CarLink stopHandler", carlinkStopped.get())
        assertEquals(
            MirroringSessionCoordinator.Protocol.HICAR,
            MirroringSessionCoordinator.activeProtocol,
        )
    }

    @Test
    fun releaseRadioFreesCarLinkOwnership() {
        CarLinkSessionBridge.acquireRadio {}
        assertEquals(
            MirroringSessionCoordinator.Protocol.CARLINK,
            MirroringSessionCoordinator.activeProtocol,
        )

        CarLinkSessionBridge.releaseRadio()
        assertNull(MirroringSessionCoordinator.activeProtocol)
    }
}
