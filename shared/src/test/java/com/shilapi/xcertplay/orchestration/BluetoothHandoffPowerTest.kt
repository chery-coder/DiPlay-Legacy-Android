package com.shilapi.xcertplay.orchestration

import org.junit.Assert.*
import org.junit.Test

class BluetoothHandoffPowerTest {
    @Test fun exitRestoresAnInvalidatedGenerationOnlyOnce() {
        val power = BluetoothHandoffPower()
        var enabled = 0
        assertTrue(power.disable(3, { true }, { enabled++; true }))
        assertNull(power.restore(2))
        assertTrue(power.restore() == true)
        assertNull(power.restore(3))
        assertNull(power.restore())
        assertEquals(1, enabled)
    }

    @Test fun rejectedDisableOrMissingPermissionDoesNotTurnBluetoothOn() {
        val power = BluetoothHandoffPower()
        var enabled = 0
        assertFalse(power.disable(3, { false }, { enabled++; true }))
        assertFalse(power.disable(4, { throw SecurityException() }, { enabled++; true }))
        assertNull(power.restore())
        assertEquals(0, enabled)
    }

    @Test fun rejectedRestoreCanRetryOnCleanupAndDoesNotOverwriteOwnership() {
        val power = BluetoothHandoffPower()
        var attempts = 0
        assertTrue(power.disable(3, { true }, { ++attempts > 1 }))
        assertFalse(power.disable(4, { true }, { false }))
        assertNull(power.restore(4))
        assertEquals(false, power.restore(3))
        assertEquals(true, power.restore())
        assertNull(power.restore())
        assertEquals(2, attempts)
    }
}
