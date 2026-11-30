package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.BindException

class AirPlayAddressUnavailableTest {

    @Test
    fun detectsEaddrNotAvailAndNestedCause() {
        assertTrue(isAddressNotAvailable(BindException("bind failed: EADDRNOTAVAIL (Cannot assign requested address)")))
        assertTrue(isAddressNotAvailable(IOException("AirPlay control bind failed", BindException("Cannot assign requested address"))))
        assertFalse(isAddressNotAvailable(BindException("bind failed: EADDRINUSE (Address already in use)")))
        assertFalse(isAddressNotAvailable(IOException("Connection reset by peer")))
    }
}
