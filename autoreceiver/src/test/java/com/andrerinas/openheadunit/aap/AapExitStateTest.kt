package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AapExitStateTest {
    @Test fun aNewServiceStartsWithNeitherTransportBlocked() {
        val session = AapExitState()
        assertFalse(session.userExitedAA)
        assertEquals(0L, session.cooldownUntil)
    }

    @Test fun usbReenumerationDoesNotDefeatTheWirelessCooldown() {
        val session = AapExitState()
        session.exit(14_500L, 5_000L)
        assertTrue(session.userExitedAA)
        assertEquals(19_500L, session.cooldownUntil)
        session.onPhysicalLinkChanged()
        assertFalse(session.userExitedAA)
        assertEquals(19_500L, session.cooldownUntil)
        session.holdUntilAttach()
        assertTrue(session.userExitedAA)
        assertEquals(19_500L, session.cooldownUntil)
    }

    @Test fun manualRestartClearsBothGuardsAndANewExitUsesTheNewClock() {
        val session = AapExitState()
        session.exit(1_000L, 5_000L)
        session.reset()
        assertFalse(session.userExitedAA)
        assertEquals(0L, session.cooldownUntil)
        session.exit(8_000L, 5_000L)
        assertTrue(session.userExitedAA)
        assertEquals(13_000L, session.cooldownUntil)
    }
}
