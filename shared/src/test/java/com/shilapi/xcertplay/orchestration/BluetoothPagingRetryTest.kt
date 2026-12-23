package com.shilapi.xcertplay.orchestration

import org.junit.Assert.assertEquals
import org.junit.Test

class BluetoothPagingRetryTest {
    @Test
    fun pageTimeoutReliesOnTheAdapterCooldownWithoutAddingASecondBackoff() {
        val message = "ACL connection failed to 00:11:22:33:44:55 status=0x4"
        assertEquals(0L, BluetoothPagingRetry.initialDelayMillis(message))
        assertEquals(0L, BluetoothPagingRetry.lateDelayMillis(message))
    }

    @Test
    fun pageTimeoutMarkerWinsWhenBusyIsAlsoPresent() {
        val message = "ACL connection failed: busy status=0x4"
        assertEquals(0L, BluetoothPagingRetry.initialDelayMillis(message))
        assertEquals(0L, BluetoothPagingRetry.lateDelayMillis(message))
    }

    @Test
    fun otherFailuresKeepTheirExistingBackoff() {
        assertEquals(3_000L, BluetoothPagingRetry.initialDelayMillis("adapter busy"))
        assertEquals(5_000L, BluetoothPagingRetry.lateDelayMillis("adapter busy"))
        assertEquals(1_500L, BluetoothPagingRetry.initialDelayMillis("ACL connection failed status=0xd"))
        assertEquals(3_500L, BluetoothPagingRetry.lateDelayMillis("SDP query timeout"))
        assertEquals(1_500L, BluetoothPagingRetry.initialDelayMillis(null))
        assertEquals(3_500L, BluetoothPagingRetry.lateDelayMillis(null))
    }
}
